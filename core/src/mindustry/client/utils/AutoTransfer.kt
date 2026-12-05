package mindustry.client.utils

import arc.*
import arc.math.*
import arc.struct.*
import arc.util.*
import mindustry.Vars.*
import mindustry.client.ClientVars.*
import mindustry.client.navigation.*
import mindustry.content.*
import mindustry.entities.bullet.*
import mindustry.gen.*
import mindustry.graphics.*
import mindustry.type.*
import mindustry.world.blocks.defense.turrets.*
import mindustry.world.blocks.power.*
import mindustry.world.blocks.power.NuclearReactor.*
import mindustry.world.blocks.production.*
import mindustry.world.blocks.production.Drill.*
import mindustry.world.blocks.production.GenericCrafter.*
import mindustry.world.blocks.storage.*
import mindustry.world.blocks.storage.Unloader.*
import mindustry.world.consumers.*
import kotlin.math.*

/**
 * An auto transfer setup based on Ferlern/extended-ui. [actor] is whose unit does the transfers: the main player by default,
 * or a helper bot, which runs its own copy with its own unit, connection and rate limit.
 *
 * Every copy plans whole trips: which item to take, and which buildings it goes to, taking exactly what those buildings
 * can use so nothing has to be carried back. The trips are shared through [TransferPlanner], so the main player and the
 * bots split the work instead of racing for the same building. Deposits are paced by a model of the server's deposit
 * limit ([DepositLimiter]), and the next action is sent without waiting for the server to answer the last one: the server
 * handles them in order, and the expected inventory is used meanwhile.
 */
class AutoTransfer(private val actor: Actor = Actor.Local) {
    /** Who transfers: their unit, and how their actions reach the server. */
    interface Actor {
        /** The unit doing the transfers, or null when there is none. */
        fun unit(): mindustry.gen.Unit?
        /** The id of the server's copy of [unit], whose inventory updates the server sends. */
        fun unitId(): Int = unit()?.id ?: -1
        fun transferInventory(build: Building)
        fun requestItem(build: Building, item: Item, amount: Int)
        /** Whether an action can be sent without hitting the server's rate limit. */
        fun canAct(): Boolean
        /** This player's deposit limit. */
        val deposits: DepositLimiter
        /** Whether this is the main player, whose own navigation (e.g. [MinePath]) affects transfers. */
        val local: Boolean get() = false

        object Local : Actor {
            override fun unit(): mindustry.gen.Unit? = player.unit()
            override fun transferInventory(build: Building) {
                noteEcho(build, true)
                Call.transferInventory(player, build)
            }
            override fun requestItem(build: Building, item: Item, amount: Int) {
                noteEcho(build, false)
                Call.requestItem(player, build, item, amount)
            }
            override fun canAct() = ratelimitRemaining > 1 // Leave one config for other stuff
            override val deposits get() = localDeposits
            override val local get() = true
        }
    }

    /** The acting unit; only used while it exists (checked at the start of [update]). */
    private val me: mindustry.gen.Unit get() = actor.unit()!!

    companion object Settings {
        // All of these settings (aside from debug) are overwritten on init()
        @JvmField var enabled = false
        var fromCores = false
        var fromContainers = false
        var minCoreItems = -1
        var delay = -1F
        var debug = false
        var minTransferTotal = -1
        var minTransfer = -1
        var drain = false
        var drainToContainers = false
        /** Buildings filled at least this much (0-1) that won't run out soon are considered sufficiently supplied */
        var satisfiedFill = -1F

        /** The main player's deposit limit, shared with their manual deposits and other client features that deposit. */
        @JvmField val localDeposits = DepositLimiter()

        /** Urgency of a building that can't run its next cycle */
        private const val CRITICAL = 4F
        /** Urgency multiplier for buildings that can't consume right now (disabled, output blocked) */
        private const val IDLE_WEIGHT = 0.25F
        /** Turret ammo demand is weighted down relative to factory demand */
        private const val AMMO_WEIGHT = 0.5F
        /** Minimum seconds of stock a building should have before it counts as sufficiently supplied */
        private const val MIN_HORIZON = 5F
        /** Number of transfer cycles a building's stock should last */
        private const val HORIZON_CYCLES = 3F
        private const val RATE_SMOOTHING = 0.3F
        private const val MIN_SAMPLES: Byte = 3
        /** Minimum ticks between consumption samples, scans are more frequent than this */
        private const val MIN_SAMPLE_TICKS = 60F
        /** Ticks before consumption data of buildings that haven't been seen is dropped */
        private const val TRACKER_TTL = 60F * 60F
        /** Give up waiting for the server to answer an action after this long (lost packet, refused request) */
        private const val RESPONSE_TIMEOUT_MS = 1000L
        /** Most actions sent ahead of the server's answers */
        private const val MAX_PENDING = 2
        /** Most buildings one trip serves: each costs a deposit, and the stock seen when planning gets old */
        private const val MAX_STOPS = 4
        /** Ticks between taking items and depositing them while draining */
        private const val DRAIN_DEPOSIT_DELAY = 30F
        private const val ECHO_MS = 3000L

        /** How many inventory updates the server has sent for each unit (see [serverStackChanged]). */
        private val responses = IntIntMap()
        /** Recent actions of the main player's auto transfer, as building positions, true for deposits. */
        private val echoes = Seq<Echo>()
        private class Echo(val pos: Int, val deposit: Boolean, val time: Long)

        fun init() {
            // Main settings
            enabled = Core.settings.getBool("autotransfer", false)
            fromCores = Core.settings.getBool("autotransfer-fromcores", true)
            fromContainers = Core.settings.getBool("autotransfer-fromcontainers", true)
            minCoreItems = Core.settings.getInt("autotransfer-mincoreitems", 100)
            delay = Core.settings.getFloat("autotransfer-transferdelay", 10F) // Ticks between scans, actions are paced by the server's deposit limit
            minTransferTotal = Core.settings.getInt("autotransfer-mintransfertotal", 10)
            minTransfer = Core.settings.getInt("autotransfer-mintransfer", 2)
            satisfiedFill = Core.settings.getInt("autotransfer-satisfiedpercent", 60).coerceIn(0, 100) / 100F
            // Drain settings, undocumented for now as drain is still experimental
            drain = Core.settings.getBool("autotransfer-drain", false)
            drainToContainers = Core.settings.getBool("autotransfer-draintocontainers", false)
        }

        /** Called when the server changes [unit]'s inventory in answer to a deposit or withdrawal (takeItems, transferItemTo). */
        @JvmStatic
        fun serverStackChanged(unit: mindustry.gen.Unit?) {
            if (unit == null) return
            if (responses.size > 512) responses.clear() // Ids of long dead units
            responses.increment(unit.id)
        }

        private fun noteEcho(build: Building, deposit: Boolean) {
            val now = Time.millis()
            echoes.removeAll { now - it.time > ECHO_MS }
            echoes.add(Echo(build.pos(), deposit, now))
        }

        /**
         * Whether a deposit or withdrawal of the main player that the server reports back was made by their auto transfer,
         * rather than by hand. Helper bots copy only the manual ones; they run their own auto transfer.
         */
        @JvmStatic
        fun isOwnEcho(build: Building, deposit: Boolean): Boolean {
            val now = Time.millis()
            val i = echoes.indexOf { it.pos == build.pos() && it.deposit == deposit && now - it.time <= ECHO_MS }
            if (i == -1) return false
            echoes.remove(i)
            return true
        }
    }

    val builds = Seq<Building>(false) // Not ordered as we sort *after* mutation is finished.
    val containers = Seq<Building>()
    var item: Item? = null
    var timer = 0F
    /** Raw amount of each item wanted by buildings that actually need it */
    val counts = IntArray(content.items().size)
    val ammoCounts = IntArray(content.items().size)
    var core: Building? = null
    var justTransferred = false
    /** Highest damage of the ammo turrets in range want, to judge each ammo against */
    private var maxAmmoDps = 0F

    /** What we will hold once the server has handled everything we sent: [pending] predictions, else the real inventory. */
    private var stackItem: Item? = null
    private var stackAmount = 0
    /** Predicted inventory after each action the server hasn't answered yet, oldest first */
    private val pendingItems = arrayOfNulls<Item>(MAX_PENDING)
    private val pendingAmounts = IntArray(MAX_PENDING)
    private var pending = 0
    /** Server answers counted for our unit when the oldest pending action was sent */
    private var answeredBase = 0
    private var pendingUnit = -1
    private var pendingDeadline = 0L
    /** A deposit chosen while the deposit limit was closed, sent as soon as it opens without another scan */
    private var queued: Building? = null

    /** A single (building, item) need found during the last scan. Pooled to avoid creating garbage every scan. */
    private class Demand {
        lateinit var build: Building
        lateinit var item: Item
        /** How much it accepts, not counting what others already bring */
        var accepted = 0
        var urgency = 0F
        var ammo = false
        var dps = 0F
        var requestable = false
        /** Scratch space for trip planning */
        var alloc = 0
    }
    private val demands = Seq<Demand>()
    private var demandCount = 0
    private val candidates = Seq<Demand>()
    private var trip = Seq<Demand>()
    private var bestTrip = Seq<Demand>()

    /** Observed item levels of a building over time, used to estimate how fast it consumes each item. */
    private class Tracker(val build: Building, slots: Int) {
        val last = IntArray(slots) { -1 }
        val lastTime = FloatArray(slots)
        /** Smoothed net consumption in items per tick, negative when something else (e.g. conveyors) is feeding it faster than it consumes */
        val rate = FloatArray(slots)
        val samples = ByteArray(slots)
        var seen = 0F
    }
    private val trackers = IntMap<Tracker>()
    private val staleTrackers = IntSeq()
    private var lastPrune = 0F
    /** Extra tracker slot for whole-building stock (turret ammo, total fuel of filter consumers) */
    private val aggregateSlot get() = content.items().size

    fun draw() {
        val held = stackItem
        if (!debug || held == null || actor.unit() == null) return
        for (i in 0 until demandCount) {
            val d = demands[i]
            if (d.item != held || !d.build.isValid) continue
            val color = when {
                bestTrip.contains(d, true) -> Pal.accent // Planned stop of the current trip
                d.urgency >= CRITICAL -> Pal.remove // Starving
                d.urgency > 0F -> Pal.place // Needs items
                else -> Pal.gray // Sufficiently supplied, skipped
            }
            Drawf.select(d.build.x, d.build.y, d.build.block.size * tilesize / 2f + 2f, color)
        }
    }

    fun update() {
        if (!enabled) return
        if (state.rules.onlyDepositCore) return
        val unit = actor.unit()?.takeIf { !it.dead }
        if (unit == null) {
            pending = 0
            queued = null
            TransferPlanner.releaseAll(this)
            return
        }
        TransferPlanner.prune()
        syncStack()
        if (stackAmount <= 0) TransferPlanner.releaseAll(this) else TransferPlanner.renew(this)
        if (!actor.canAct()) return
        if (pending >= MAX_PENDING) return // Far enough ahead of the server
        if (sendQueued()) return
        timer += Time.delta
        if (timer < delay) return
        timer = 0F // Not -= delay, a lag spike shouldn't cause a burst of actions
        counts.fill(0) // reset needed item counters
        ammoCounts.fill(0)
        maxAmmoDps = 0F
        demandCount = 0
        queued = null
        pruneTrackers()
        if (!justTransferred && drain && pending == 0 && drain()) return
        justTransferred = false
        transfer()
    }

    /** Works out [stackItem] and [stackAmount]: the real inventory, adjusted for what the server hasn't answered yet. */
    private fun syncStack() {
        val real = me.stack
        if (pending > 0) {
            val answered = responses.get(actor.unitId(), 0) - answeredBase
            when {
                actor.unitId() != pendingUnit || Time.millis() >= pendingDeadline || answered >= pending -> pending = 0
                answered > 0 -> { // Drop the answered ones
                    for (i in 0 until pending - answered) {
                        pendingItems[i] = pendingItems[i + answered]
                        pendingAmounts[i] = pendingAmounts[i + answered]
                    }
                    pending -= answered
                    answeredBase += answered
                    pendingDeadline = Time.millis() + RESPONSE_TIMEOUT_MS
                }
            }
        }
        if (pending > 0) {
            stackItem = pendingItems[pending - 1]
            stackAmount = pendingAmounts[pending - 1]
        } else {
            stackAmount = real.amount
            stackItem = if (real.amount > 0) real.item else null
        }
        if (stackAmount <= 0) stackItem = null
    }

    /** Records an action just sent, and the inventory it should leave us with. */
    private fun expect(item: Item?, amount: Int) {
        if (!net.client()) { // Singleplayer or hosting: the action has already been carried out
            timer = delay
            return
        }
        if (pending == 0) {
            answeredBase = responses.get(actor.unitId(), 0)
            pendingUnit = actor.unitId()
        }
        pendingDeadline = Time.millis() + RESPONSE_TIMEOUT_MS
        val a = max(amount, 0)
        pendingItems[pending] = if (a > 0) item else null
        pendingAmounts[pending] = a
        pending++
        stackItem = pendingItems[pending - 1]
        stackAmount = a
        timer = delay // Plan the next action right away, on the expected inventory
    }

    /** How much [build] will take out of what we hold, from the server's point of view: deposits in flight count, plans don't. */
    private fun depositAmount(build: Building, item: Item, held: Int): Int {
        val inflight = TransferPlanner.incoming(build, item, this, build is ItemTurret.ItemTurretBuild, false)
        return (build.acceptStack(item, held, me) - inflight).coerceIn(0, held)
    }

    private fun deposit(build: Building) {
        val item = stackItem ?: return
        val amount = depositAmount(build, item, stackAmount)
        actor.transferInventory(build)
        actor.deposits.record()
        markDeposited(build, item)
        TransferPlanner.deposited(this, build, item, amount)
        expect(item, stackAmount - amount)
    }

    /** Sends the [queued] deposit once the deposit limit allows. @return whether it was sent */
    private fun sendQueued(): Boolean {
        val build = queued ?: return false
        val item = stackItem
        if (item == null || !build.isValid || !me.within(build, itemTransferRange)) {
            queued = null
            return false
        }
        if (!actor.deposits.ready()) return false
        queued = null
        if (depositAmount(build, item, stackAmount) <= 0) return false
        deposit(build)
        return true
    }

    /** Deposit into [build] now, or as soon as the deposit limit allows. */
    private fun depositOrQueue(build: Building) {
        if (actor.deposits.ready()) deposit(build) else queued = build
    }

    /**
     * Performs at most one action per call, the most useful one: deposit into the neediest building, return an unneeded
     * item, or take the item for the most useful trip.
     */
    private fun transfer() {
        core = if (fromCores) me.closestCore() else null
        if (actor.local && Navigation.currentlyFollowing is MinePath) { // Only allow autotransfer + minepath when within mineTransferRange
            if (core != null && (Navigation.currentlyFollowing as MinePath).tile?.within(core, mineTransferRange - tilesize * 10) != true) return
        } // Ngl this looks spaghetti

        val buildTree = me.team.data().buildingTree ?: return
        val unit = me
        val heldItem = stackItem
        val held = stackAmount

        buildTree.intersect(me.x - itemTransferRange, me.y - itemTransferRange, itemTransferRange * 2, itemTransferRange * 2, builds.clear()) // grab all buildings in range

        if (fromContainers && (core == null || !me.within(core, itemTransferRange))) core = containers.selectFrom(builds) { it.block is StorageBlock && (item == null || it.items.has(item)) }.min { it -> it.dst(me) }

        // Gather what every nearby building needs and how badly it needs it
        val minItems = if (core == null) 0 else if (core is CoreBlock.CoreBuild) minCoreItems else 1 // FINISHME: Is this else 1 right? It seems odd...
        builds.retainAll { it.block.findConsumer<Consume?> { it is ConsumeItems || it is ConsumeItemFilter || it is ConsumeItemDynamic } != null && it !is NuclearReactorBuild && me.within(it, itemTransferRange) }
            .each { processTransferTarget(it, minItems) }

        // 1. Deposit what we're holding where it does the most good per deposit
        if (heldItem != null && held > 0) {
            var best: Building? = null
            var bestValue = 0F
            for (i in 0 until demandCount) {
                val d = demands[i]
                if (d.item != heldItem || d.urgency <= 0F || !canDepositInto(d.build, heldItem)) continue
                // Others' plans count here too: leave their buildings to them
                val planned = TransferPlanner.incoming(d.build, heldItem, this, d.ammo, true)
                val amount = min(d.build.acceptStack(heldItem, held, unit) - planned, held)
                if (amount < min(minTransfer, held)) continue // Not worth a deposit
                val value = d.urgency * amount * weight(d)
                if (value > bestValue) { bestValue = value; best = d.build }
            }
            if (best != null) return depositOrQueue(best)
        }

        // 2. Plan the trip that does the most good per deposit
        val source = core ?: return
        if (!me.within(source, itemTransferRange)) return
        val returning = heldItem != null && held > 0
        var bestValue = 0F
        var target: Item? = null
        bestTrip.clear()
        for (id in counts.indices) {
            if (counts[id] + ammoCounts[id] < minTransferTotal) continue
            val i = content.item(id)
            val same = i == heldItem
            var available = source.items[i] - TransferPlanner.outgoing(source, i) - (if (source is CoreBlock.CoreBuild) minCoreItems else 0)
            if (same) available += held
            val cap = min(if (same) held + unit.maxAccepted(i) else unit.itemCapacity(), available)
            if (cap < minTransfer) continue
            var value = planTrip(i, cap)
            // Carrying something else back first costs a deposit too
            if (returning && !same) value = value * trip.size / (trip.size + 1)
            if (value > bestValue) {
                bestValue = value
                target = i
                val t = bestTrip; bestTrip = trip; trip = t
            }
        }
        item = target
        if (target == null) return

        // 3. Holding something nobody nearby needs: put it back first
        if (returning && heldItem != target) {
            if (source.acceptStack(heldItem, held, unit) > 0) depositOrQueue(source)
            justTransferred = true
            return
        }

        // 4. Take exactly what the trip delivers, and tell the others where it goes
        var total = 0
        for (d in bestTrip) total += d.alloc
        val amount = total - (if (heldItem == target) held else 0)
        if (amount < minTransfer) return
        actor.requestItem(source, target, amount)
        TransferPlanner.withdrew(this, source, target, amount)
        TransferPlanner.releaseAll(this)
        for (d in bestTrip) TransferPlanner.plan(this, d.build, target, d.alloc)
        expect(target, (if (heldItem == target) held else 0) + amount)
        justTransferred = true
    }

    /** Ammo counts for less than factory input, and weaker ammo for less than the strongest that is wanted. */
    private fun weight(d: Demand) = if (!d.ammo) 1F else AMMO_WEIGHT * if (maxAmmoDps > 0F) 0.5F + 0.5F * d.dps / maxAmmoDps else 1F

    /**
     * Plans a trip carrying up to [cap] of [item] into [trip]: the neediest buildings first, each getting what it takes, so
     * all but the last are filled by one deposit each. @return the urgency-weighted items delivered per deposit
     */
    private fun planTrip(item: Item, cap: Int): Float {
        candidates.clear()
        trip.clear()
        for (i in 0 until demandCount) {
            val d = demands[i]
            if (d.item != item || d.urgency <= 0F || !d.requestable || d.accepted < minTransfer || !canDepositInto(d.build, item)) continue
            candidates.add(d)
        }
        if (candidates.isEmpty) return 0F
        candidates.sort { d -> -d.urgency * weight(d) }
        var left = cap
        var value = 0F
        for (d in candidates) {
            if (left < minTransfer || trip.size >= MAX_STOPS) break
            val alloc = min(d.accepted, left)
            d.alloc = alloc
            trip.add(d)
            value += alloc * d.urgency * weight(d)
            left -= alloc
        }
        return if (trip.isEmpty) 0F else value / trip.size
    }

    /** Things we never want to put into [build]. */
    private fun canDepositInto(build: Building, item: Item) =
        !(item == Items.blastCompound && build.block.findConsumer<ConsumeItems> { it is ConsumeItemExplode } != null) && // Don't explode things
        build.block.findConsumer<ConsumeItems> { it.booster && it is ConsumeItems && it.items.any { it.item == item } } == null // Don't provide boosters

    /** A deposit made outside of the normal flow (draining), counted against the deposit limit. */
    private fun depositRaw(build: Building) {
        actor.transferInventory(build)
        actor.deposits.record()
    }

    /** Transfers outputs from blocks into core/containers */
    private fun drain(): Boolean { // FINISHME: Until this class is refactored to have a more generic input output system I'm just gonna copy a lot of code into this function
        core = me.closestCore() ?: return false
        val nearCore = me.within(core, itemTransferRange)
        if (!nearCore) core = null

        val buildTree = me.team.data().buildingTree ?: return false
        buildTree.intersect(me.x - itemTransferRange, me.y - itemTransferRange, itemTransferRange * 2, itemTransferRange * 2, builds.clear()) // grab all buildings in range

        val bestContainers = if (!nearCore && drainToContainers) findDrainDestinations() else emptyArray() // This uses the nearby builds so we do this after the intersect

        val nonContainerBuilds = builds.select { it.block.findConsumer<Consume?> { it is ConsumeItems || it is ConsumeItemFilter || it is ConsumeItemDynamic } != null && it !is NuclearReactorBuild && me.within(it, itemTransferRange) }
            .sort { b -> -b.acceptStack(me.item(), me.stack.amount, me).toFloat() }

        nonContainerBuilds.each { processTransferTarget(it, 0) }

        val nonContainerDrainCounts = counts.copyOf() // Direct to factory drain targets. This is scuffed but oh well
        for ((index, i) in ammoCounts.withIndex()) nonContainerDrainCounts[index] += i // Include turret ammo counts as they're separate FINISHME: hack

        // Find the drainable items
        counts.fill(0)
        processDrainSources()

        var maxID = -1
        var maxCount = 0
        if (nearCore) { // Draining to core: Drain as much as possible always (without overfilling cores)
            val playerCap = me.itemCapacity()
            val reasonableCoreLimit = (core!! as CoreBlock.CoreBuild).storageCapacity - 300 - playerCap * 3 // Why is this reasonable? Because it feels right. There is no other reason.
            for (i in counts.indices) {
                val count = counts[i]
                if (count > maxCount && core!!.items.get(i) < reasonableCoreLimit) {
                    maxID = i
                    maxCount = count
                }
            }
        } else { // Draining to multiple inventories: Drain the thing that is most needed FINISHME: We should make the whole autotransfer/drain system smart enough to select the highest average items per transfer instead of just moving the most items. Moving 10 items to 3 inventories is less worth it than moving 9 items to 2 inventories as it will exhaust more ratelimit.
            for (i in nonContainerDrainCounts.indices) {
                val count = nonContainerDrainCounts[i]
                if (count > maxCount && counts[i] > minTransferTotal) {
                    maxID = i
                    maxCount = count
                }
            }
            // Nothing to drain to factories: Drain to a single container with a configured unloader
            if (maxID == -1 && drainToContainers) {
                for (i in counts.indices) {
                    val count = counts[i]
                    if (count > maxCount && bestContainers[i] != null) {
                        maxID = i
                        maxCount = count
                    }
                }
                if (maxID != -1) core = bestContainers[maxID]
            }
        }
        if (maxID == -1) return false // No core/container/factory was found, perform a normal transfer round instead

        item = if (counts[maxID] >= minTransferTotal) content.item(maxID) else null
        val drainItem = item ?: return false

        maxCount = maxCount.coerceAtMost(me.maxAccepted(drainItem))
        builds.sort { b -> b.items[maxID].toFloat() - b.getMaximumAccepted(item) }.forEach {
            if (!actor.canAct() || it.items[maxID] < minTransfer || maxCount < minTransfer) return@forEach // No ratelimit left or this building doesn't have enough of the item or the player unit is full

            actor.requestItem(it, drainItem, maxCount)
            maxCount -= it.items[maxID]
        }

        Time.run(DRAIN_DEPOSIT_DELAY) {
            if (actor.unit() == null) return@run // FINISHME: Should we reset the delay?
            if (core != null) { // Standard single target drain
                if (actor.canAct() && (maxCount != me.maxAccepted(item) || maxCount == 0)) { // If theres ratelimit remaining and the player has grabbed anything or if the player is holding something else
                    if (maxCount == 0) { // We're holding something else and we need to dispose of it somehow
                        justTransferred = true // Force an autotransfer next time, draining probably won't fix much
                        timer = delay // Immediately pick up items on the next frame
                    }
                    val destination = core
                    if (destination != null && destination.getMaximumAccepted(drainItem) > 0) depositRaw(destination) // Drain to the block
                }
            } else { // Drain into (possibly) multiple buildings
                var held = counts[maxID] // FINISHME: This number will probably be wrong, we should somehow fix this to save ratelimit
                nonContainerBuilds.forEach {
                    if (!actor.canAct()) return@forEach
                    held = depositIntoBuilding(it, held)
                }
            }
        }

        return true
    }

    /** Gathers the counts for all drainable buildings. */
    private fun processDrainSources() {
        for (i in builds.size - 1 downTo 0) {
            when (val build = builds[i]) {
                is GenericCrafterBuild -> { // Crafters that are near full
                    if (!build.block.outputsItems()) builds.remove(i)
                    else if ((build.block as GenericCrafter).outputItems.any { (build.items[it.item] + it.amount) >= build.block.itemCapacity }) (build.block as GenericCrafter).outputItems.forEach { counts[it.item.id.toInt()] += build.items[it.item.id.toInt()] } // FINISHME: Use the item cap instead of shouldConsume as shouldConsume is false for disabled blocks which will cause transfer attempts not to mention that shouldConsume does more work than needed.

                }
                is DrillBuild -> { // Drills that are full
                    if (build.dominantItem == null || build.items.total() < build.block.itemCapacity) builds.remove(i)
                    else counts[build.dominantItem.id.toInt()] += build.items.total() // FINISHME: This can likely be wrong but it shouldn't matter, right?
                }
                else -> builds.remove(i)
            }
        }
    }

    /** Finds the best StorageBlock to drain to for each building. */
    private fun findDrainDestinations(): Array<Building?> {
        val has = BooleanArray(content.items().size) // We don't really care about these allocations, honestly
        val loadables = arrayOfNulls<Building>(content.items().size) // Array of the most empty container for each item type
        builds.each {
            if (it.block !is StorageBlock || it.block is CoreBlock || !me.within(it, itemTransferRange)) return@each
            has.fill(false)
            for (i in 0 ..< it.proximity.size) { // Returning from a Seq loop creates garbage, using a for i loop solves this
                val prox = it.proximity[i]
                if (prox !is UnloaderBuild) continue
                if (prox.sortItem == null) return@each // Nulloaders will cause issues, ignore containers with them FINISHME: Instead of fully ignoring them, we should just insert items that are already in the container
                has[prox.sortItem.id.toInt()] = true
            }

            val cap = it.block.itemCapacity
            for (i in has.indices) { // Iterate all containers for this item
                if (has[i]) {
                    if (loadables[i] == null) { // First container for this item, set it up
                        loadables[i] = it
                        continue
                    }
                    val container = loadables[i]!!
                    if (cap - it.items[i] > container.block.itemCapacity - container.items[i]) loadables[i] = it
                }
            }
        }
        return loadables
    }

    /** Attempts to make a deposit. Returns the remaining [held] value. */
    private fun depositIntoBuilding(build: Building, held: Int): Int {
        if (held <= 0 || !canDepositInto(build, me.item())) return held
        val accepted = build.acceptStack(me.item(), me.stack.amount, me)

        if (accepted <= 0) return held // FINISHME: Shouldn't we be enforcing minTransfer here too?
        depositRaw(build)
        return held - accepted
    }

    /** Records the needs of [build] as [Demand]s and adds the ones worth fulfilling to [counts] and [ammoCounts]. */
    private fun processTransferTarget(build: Building, minItems: Int) {
        fun hasMinItems(item: Item, min: Int = minItems) = minItems == 0 || core!!.items.has(item, min)
        val active = build.shouldConsume()

        when (val cons = build.block.findConsumer<Consume> { (it is ConsumeItems || it is ConsumeItemFilter || it is ConsumeItemDynamic) && it !is ConsumeItemExplode } ?: build.block.findConsumer { it is ConsumeItems || it is ConsumeItemFilter || it is ConsumeItemDynamic }) { // Cursed af
            is ConsumeItems -> {
                if (cons.booster) return // Don't boost menders, projectors or overdrives
                cons.items.forEach { i ->
                    val id = i.item.id.toInt()
                    val current = build.items[id]
                    val rate = consumptionRate(build, id, current, staticRate(build, i.amount.toFloat()))
                    val acceptedC = build.acceptStack(i.item, build.getMaximumAccepted(i.item), me)
                    if (acceptedC < minTransfer) return@forEach
                    addDemand(build, i.item, acceptedC, urgency(current, build.getMaximumAccepted(i.item), i.amount, rate, active), hasMinItems(i.item, max(i.amount, minItems)))
                }
            }
            is ConsumeItemFilter -> {
                val turret = build as? ItemTurret.ItemTurretBuild
                // Filter consumers burn any of several items, so judge them by their total stock rather than per item
                val urgency = if (turret != null) {
                    val block = turret.block as ItemTurret
                    val rate = consumptionRate(build, aggregateSlot, turret.totalAmmo, Float.NaN)
                    urgency(turret.totalAmmo, block.maxAmmo, block.ammoPerShot, rate, true)
                } else {
                    val total = build.items.total()
                    val rate = consumptionRate(build, aggregateSlot, total, staticRate(build, 1F))
                    urgency(total, build.block.itemCapacity, 1, rate, active)
                }
                content.items().each { i ->
                    val acceptedC = if (i == Items.blastCompound && build.block.findConsumer<Consume> { it is ConsumeItemExplode } != null) 0 else build.acceptStack(i, Int.MAX_VALUE, me)
                    if (acceptedC < minTransfer || !build.block.consumesItem(i)) return@each
                    if (turret != null) addDemand(build, i, acceptedC, urgency, hasMinItems(i), true, getAmmoScore((build.block as ItemTurret).ammoTypes.get(i)))
                    else addDemand(build, i, acceptedC, urgency, hasMinItems(i))
                }
            }
            is ConsumeItemDynamic -> {
                cons.items.get(build).forEach { i -> // Get the current requirements
                    val id = i.item.id.toInt()
                    val current = build.items[id]
                    val rate = consumptionRate(build, id, current, Float.NaN)
                    val acceptedC = build.getMaximumAccepted(i.item) - current
                    if (acceptedC < minTransfer) return@forEach
                    addDemand(build, i.item, acceptedC, urgency(current, build.getMaximumAccepted(i.item), i.amount, rate, active), hasMinItems(i.item, max(i.amount, minItems)))
                }
            }
            else -> throw IllegalStateException("This should never happen. Report this.")
        }
    }

    private fun addDemand(build: Building, item: Item, accepted: Int, urgency: Float, requestable: Boolean, ammo: Boolean = false, dps: Float = 0F) {
        val d = if (demandCount < demands.size) demands[demandCount] else Demand().also { demands.add(it) }
        demandCount++
        d.build = build
        d.item = item
        // What others are already bringing (and deposits in flight) won't be needed from us. Turret ammo is shared by every ammo type
        d.accepted = max(accepted - TransferPlanner.incoming(build, item, this, ammo, true), 0)
        d.urgency = urgency
        d.ammo = ammo
        d.dps = dps
        d.requestable = requestable
        d.alloc = 0
        if (urgency <= 0F || !requestable || d.accepted < minTransfer) return // Sufficiently supplied, already served, or the source can't spare this item

        val id = item.id.toInt()
        if (ammo) {
            ammoCounts[id] += d.accepted
            maxAmmoDps = max(maxAmmoDps, dps)
        } else {
            counts[id] += d.accepted
        }
    }

    /**
     * How badly a building needs more of an item, 0 meaning it is sufficiently supplied and should be skipped.
     * Critically low buildings score at least [CRITICAL], otherwise the score grows as stock runs low and as the time until it runs out shrinks.
     * @param current the stock it has
     * @param capacity the most it can hold
     * @param perUse how much it consumes at once
     * @param rate estimated net consumption in items per tick
     * @param active whether it is currently able to consume (not disabled or blocked on output)
     */
    private fun urgency(current: Int, capacity: Int, perUse: Int, rate: Float, active: Boolean): Float {
        if (capacity <= 0) return 0F
        val fill = (current.toFloat() / capacity).coerceIn(0F, 1F)
        if (!active) return if (fill < satisfiedFill) (1F - fill) * IDLE_WEIGHT else 0F // Idle buildings get topped up only when nothing else needs it
        if (current < perUse) return CRITICAL + (1F - fill) // Can't even run its next cycle

        val secondsLeft = if (rate > 0F) current / rate / 60F else Float.POSITIVE_INFINITY
        val horizon = max(MIN_HORIZON, delay / 60F * HORIZON_CYCLES) // Stock needs to last a few transfer cycles
        if (fill >= satisfiedFill && secondsLeft > horizon) return 0F
        val timePressure = if (secondsLeft.isFinite()) min(horizon / max(secondsLeft, 0.25F), CRITICAL) else 0F
        return (1F - fill) + timePressure
    }

    /** The consumption rate a building should have going by its stats, NaN if unknown. */
    private fun staticRate(build: Building, amount: Float): Float {
        if (!build.shouldConsume()) return 0F
        val period = when (val block = build.block) {
            is GenericCrafter -> block.craftTime
            is ConsumeGenerator -> block.itemDuration
            else -> return Float.NaN
        }
        return if (period > 0F) amount / period * build.timeScale() else Float.NaN
    }

    /**
     * Samples the [current] stock of [slot] in [build] and returns its estimated net consumption in items per tick.
     * Observed consumption is preferred as it accounts for other inputs like conveyors, until enough samples exist the [fallback] estimate is used.
     */
    private fun consumptionRate(build: Building, slot: Int, current: Int, fallback: Float): Float {
        var t = trackers.get(build.pos())
        if (t == null || t.build !== build) { // New building or a different one was built here
            t = Tracker(build, aggregateSlot + 1)
            trackers.put(build.pos(), t)
        }
        t.seen = Time.time
        val last = t.last[slot]
        if (last >= 0 && Time.time - t.lastTime[slot] in 0F..<MIN_SAMPLE_TICKS) { // Too soon for a meaningful sample, keep the current estimate
            val rate = if (t.samples[slot] >= MIN_SAMPLES) t.rate[slot] else fallback
            return if (rate.isNaN()) 0F else max(rate, 0F)
        }
        if (last >= 0) {
            val dt = Time.time - t.lastTime[slot]
            if (dt > 0F) {
                val observed = (last - current) / dt
                t.rate[slot] = if (t.samples[slot] == 0.toByte()) observed else Mathf.lerp(t.rate[slot], observed, RATE_SMOOTHING)
                if (t.samples[slot] < Byte.MAX_VALUE) t.samples[slot]++
            }
        }
        t.last[slot] = current
        t.lastTime[slot] = Time.time

        val rate = if (t.samples[slot] >= MIN_SAMPLES) t.rate[slot] else fallback
        return if (rate.isNaN()) 0F else max(rate, 0F)
    }

    /** Our own deposits would look like negative consumption, so restart the baseline for the next sample. */
    private fun markDeposited(build: Building, item: Item) {
        val t = trackers.get(build.pos()) ?: return
        if (t.build !== build) return
        t.last[item.id.toInt()] = -1
        t.last[aggregateSlot] = -1
    }

    private fun pruneTrackers() {
        if (Time.time - lastPrune < TRACKER_TTL || Time.time < lastPrune) {
            if (Time.time < lastPrune) lastPrune = Time.time // Time was reset
            return
        }
        lastPrune = Time.time
        staleTrackers.clear()
        for (e in trackers) {
            if (Time.time - e.value.seen > TRACKER_TTL || !e.value.build.isValid) staleTrackers.add(e.key)
        }
        for (i in 0 until staleTrackers.size) trackers.remove(staleTrackers[i])
    }

    private fun getAmmoScore(ammo: BulletType?): Float {
        return ammo?.estimateDPS() ?: 0f
        /* Commented out for future reference in case I do need my own dps estimation function
//        return (((ammo.damage * if (ammo.pierceBuilding || ammo.pierce) ammo.pierceCap else 1) +
//                    ammo.splashDamage +
//                    ammo.fragBullets * getAmmoScore(ammo.fragBullet)
//                ) * ammo.ammoMultiplier * ammo.reloadMultiplier).toInt()
         */
    }
}
