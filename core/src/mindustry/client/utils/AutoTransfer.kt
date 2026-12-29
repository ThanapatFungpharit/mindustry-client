package mindustry.client.utils

import arc.*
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
    /** How important a need is, most important first. A lower level never beats a higher one, whatever the amounts. */
    private enum class Level {
        /** A turret low on ammo with an enemy near */
        FIGHT,
        /** A building that can't run its next cycle without the item */
        EMPTY,
        TOP_UP
    }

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
        /** Turrets with less ammo than this (0-1) are low */
        private const val LOW_AMMO = 0.25F
        /** Enemies this far outside a turret's range count as near, so that ammo arrives before the fight does */
        private const val FIGHT_MARGIN = 8F * tilesize
        /** Minimum seconds of stock a building should have before it counts as sufficiently supplied */
        private const val MIN_HORIZON = 5F
        /** Number of transfer cycles a building's stock should last */
        private const val HORIZON_CYCLES = 3F
        /** Give up waiting for the server to answer an action after this long (lost packet, refused request) */
        private const val RESPONSE_TIMEOUT_MS = 1000L
        /** Most actions sent ahead of the server's answers */
        private const val MAX_PENDING = 2
        /** Most buildings one trip serves: each costs a deposit, and the stock seen when planning gets old */
        private const val MAX_STOPS = 4
        private const val ECHO_MS = 3000L

        /** How many inventory updates the server has sent for each unit (see [serverStackChanged]). */
        private val responses = IntIntMap()
        /** Recent actions of the main player's auto transfer, as building positions, true for deposits. */
        private val echoes = Seq<Echo>()
        private class Echo(val pos: Int, val deposit: Boolean, val time: Long)

        fun init() {
            enabled = Core.settings.getBool("autotransfer")
            loadSettings()
        }

        /** Reads every setting except [enabled], which servers can override. Called again when one is changed in the settings menu. */
        @JvmStatic
        fun loadSettings() {
            // Main settings
            fromCores = Core.settings.getBool("autotransfer-fromcores")
            fromContainers = Core.settings.getBool("autotransfer-fromcontainers")
            minCoreItems = Core.settings.getInt("autotransfer-mincoreitems")
            (Core.settings.get("autotransfer-transferdelay", null) as? Float)?.let { Core.settings.put("autotransfer-transferdelay", it.toInt()) } // Was a float before it had a slider
            delay = Core.settings.getInt("autotransfer-transferdelay").toFloat() // Ticks between scans, actions are paced by the server's deposit limit
            minTransferTotal = Core.settings.getInt("autotransfer-mintransfertotal")
            minTransfer = Core.settings.getInt("autotransfer-mintransfer")
            satisfiedFill = Core.settings.getInt("autotransfer-satisfiedpercent").coerceIn(0, 100) / 100F
            // Drain settings
            drain = Core.settings.getBool("autotransfer-drain")
            drainToContainers = Core.settings.getBool("autotransfer-draintocontainers")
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
    /** Items wanted by a building above [Level.TOP_UP], which are worth a trip however few it takes */
    private val important = BooleanArray(content.items().size)
    var core: Building? = null
    /** Set when the next scan should be a normal transfer, so that draining and supplying take turns */
    var justTransferred = false
    /** The item picked up by [drain] that still has to be dropped off, null when not draining */
    private var draining: Item? = null
    /** Highest damage of the ammo turrets in range want, to judge each ammo against */
    private var maxAmmoDps = 0F
    /** Raw amount of each item waiting in full buildings, for [drain] */
    private val drainCounts = IntArray(content.items().size)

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
        var level = Level.TOP_UP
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
    /** Level of [bestTrip], null without a trip */
    private var bestLevel: Level? = null
    private val byNeed = Comparator<Demand> { a, b ->
        if (a.level != b.level) a.level.compareTo(b.level) else (b.urgency * weight(b)).compareTo(a.urgency * weight(a))
    }

    private val consumption = ConsumptionTracker()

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
        if (actor.local && Navigation.currentlyFollowing is RefillPath) return // It does its own transfers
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
        important.fill(false)
        maxAmmoDps = 0F
        demandCount = 0
        queued = null
        consumption.prune()
        val gathered = gather()
        val fight = gathered && bestLevel == Level.FIGHT
        if (!fight && !justTransferred && drain && drain()) return
        justTransferred = false
        if (gathered) transfer()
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
        consumption.forget(build, item.id.toInt())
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
     * Collects what the buildings in range need, and plans the [bestTrip], for [item], with it.
     * @return false if transfers aren't possible right now
     */
    private fun gather(): Boolean {
        item = null
        bestTrip.clear()
        bestLevel = null
        core = if (fromCores) me.closestCore() else null
        containers.clear()
        if (actor.local && Navigation.currentlyFollowing is MinePath) { // Only allow autotransfer + minepath when within mineTransferRange
            if (core != null && (Navigation.currentlyFollowing as MinePath).tile?.within(core, mineTransferRange - tilesize * 10) != true) return false
        } // Ngl this looks spaghetti

        val buildTree = me.team.data().buildingTree ?: return false

        buildTree.intersect(me.x - itemTransferRange, me.y - itemTransferRange, itemTransferRange * 2, itemTransferRange * 2, builds.clear()) // grab all buildings in range

        // No core to take from: use a container instead, picked below once it's known what is needed
        if (fromContainers && (core == null || !me.within(core, itemTransferRange))) {
            core = null
            containers.selectFrom(builds) { it.block is StorageBlock && it.block !is CoreBlock && me.within(it, itemTransferRange) }
        }

        // Gather what every nearby building needs and how badly it needs it
        val minItems = if (core == null) 0 else minCoreItems // Containers have no reserve; planTrip is capped by what they hold
        builds.retainAll { it.block.findConsumer<Consume?> { it is ConsumeItems || it is ConsumeItemFilter || it is ConsumeItemDynamic } != null && it !is NuclearReactorBuild && me.within(it, itemTransferRange) }
            .each { processTransferTarget(it, minItems) }
        if (core == null) core = bestContainer()
        planBestTrip()
        return true
    }

    /** Finds the trip that does the most good per deposit: sets [bestTrip], [bestLevel] and [item]. */
    private fun planBestTrip() {
        val source = core ?: return
        if (!me.within(source, itemTransferRange)) return
        val heldItem = stackItem
        val held = stackAmount
        val returning = heldItem != null && held > 0
        val reserve = if (source is CoreBlock.CoreBuild) minCoreItems else 0
        var bestValue = 0F
        for (id in counts.indices) {
            if (!important[id] && counts[id] + ammoCounts[id] < minTransferTotal) continue
            val i = content.item(id)
            val carried = if (i == heldItem) held else 0
            val available = source.items[i] - TransferPlanner.outgoing(source, i) + carried
            val cap = min(if (i == heldItem) held + me.maxAccepted(i) else me.itemCapacity(), available)
            if (cap < minTransfer) continue
            var value = planTrip(i, cap, available - reserve)
            if (value <= 0F) continue
            val level = trip.first().level
            // Carrying something else back first costs a deposit too
            if (returning && i != heldItem) {
                val stops = trip.count { it.level == level }
                value = value * stops / (stops + 1)
            }
            if (beats(level, value, bestLevel, bestValue)) {
                bestLevel = level
                bestValue = value
                item = i
                val t = bestTrip; bestTrip = trip; trip = t
            }
        }
    }

    /**
     * Performs at most one action per call, the most useful one: deposit into the neediest building, return an unneeded
     * item, or take the item for the most useful trip.
     */
    private fun transfer() {
        val heldItem = stackItem
        val held = stackAmount
        val target = item
        val source = core

        // 1. Deposit what we're holding where it does the most good per deposit
        if (heldItem != null && held > 0) {
            var best: Building? = null
            var level: Level? = null
            var bestValue = 0F
            var whole: Building? = null // The best one that takes everything
            var wholeLevel: Level? = null
            var wholeValue = 0F
            for (i in 0 until demandCount) {
                val d = demands[i]
                if (d.item != heldItem || d.urgency <= 0F || !canDepositInto(d.build, heldItem)) continue
                // Others' plans count here too: leave their buildings to them
                val planned = TransferPlanner.incoming(d.build, heldItem, this, d.ammo, true)
                val amount = min(d.build.acceptStack(heldItem, held, me) - planned, held)
                if (amount < min(minTransfer, held)) continue // Not worth a deposit
                val value = d.urgency * amount * weight(d)
                if (beats(d.level, value, level, bestValue)) { level = d.level; bestValue = value; best = d.build }
                if (amount >= held && beats(d.level, value, wholeLevel, wholeValue)) { wholeLevel = d.level; wholeValue = value; whole = d.build }
            }
            if (best != null) {
                val tripLevel = bestLevel
                // Something more important needs another item: put this one away with a single deposit
                if (tripLevel != null && tripLevel < level!! && target != heldItem) {
                    val place = whole ?: source?.takeIf { it.acceptStack(heldItem, held, me) > 0 }
                    if (place != null) {
                        justTransferred = true
                        return depositOrQueue(place)
                    }
                }
                return depositOrQueue(best)
            }
        }

        if (target == null || source == null) return

        // 2. Holding something nobody nearby needs: put it back first
        if (heldItem != null && held > 0 && heldItem != target) {
            if (source.acceptStack(heldItem, held, me) > 0) depositOrQueue(source)
            justTransferred = true
            return
        }

        // 3. Take exactly what the trip delivers, and tell the others where it goes
        var total = 0
        for (d in bestTrip) total += d.alloc
        val amount = total - (if (heldItem == target) held else 0)
        if (amount < minTransfer) return
        draining = null // A fight can come between picking up a drained item and dropping it off
        actor.requestItem(source, target, amount)
        TransferPlanner.withdrew(this, source, target, amount)
        TransferPlanner.releaseAll(this)
        for (d in bestTrip) TransferPlanner.plan(this, d.build, target, d.alloc)
        expect(target, (if (heldItem == target) held else 0) + amount)
        justTransferred = true
    }

    /** Whether a need of [level] worth [value] comes before the best one so far, if any. */
    private fun beats(level: Level, value: Float, bestLevel: Level?, bestValue: Float) =
        value > 0F && (bestLevel == null || level < bestLevel || (level == bestLevel && value > bestValue))

    /** The container in range whose items can do the most good, the closest one if none has anything that is needed. */
    private fun bestContainer(): Building? {
        var best: Building? = null
        var bestLevel: Level? = null
        var bestValue = 0F
        var bestDst = 0F
        for (c in containers) {
            var level: Level? = null
            var value = 0F
            for (i in 0 until demandCount) {
                val d = demands[i]
                val amount = min(d.accepted, c.items[d.item] - TransferPlanner.outgoing(c, d.item))
                if (d.urgency <= 0F || amount < minTransfer || !canDepositInto(d.build, d.item)) continue
                if (level == null || d.level < level) { // Only the most important needs count
                    level = d.level
                    value = 0F
                }
                if (d.level == level) value += amount * d.urgency * weight(d)
            }
            val dst = c.dst2(me)
            if (best == null || (level != null && beats(level, value, bestLevel, bestValue)) || (level == bestLevel && value == bestValue && dst < bestDst)) {
                best = c
                bestLevel = level
                bestValue = value
                bestDst = dst
            }
        }
        return best
    }

    /** Ammo counts for less than factory input, and weaker ammo for less than the strongest that is wanted. */
    private fun weight(d: Demand) = if (!d.ammo) 1F else AMMO_WEIGHT * if (maxAmmoDps > 0F) 0.5F + 0.5F * d.dps / maxAmmoDps else 1F

    /**
     * Plans a trip carrying up to [cap] of [item] into [trip], of which only a [Level.FIGHT] may use more than [spare]: the
     * most important and neediest buildings first, each getting what it takes, so all but the last are filled by one deposit each.
     * @return the urgency-weighted items delivered per deposit, counting only the stops of the first one's [Level]
     */
    private fun planTrip(item: Item, cap: Int, spare: Int): Float {
        candidates.clear()
        trip.clear()
        for (i in 0 until demandCount) {
            val d = demands[i]
            if (d.item != item || d.urgency <= 0F || !d.requestable || d.accepted < minTransfer || !canDepositInto(d.build, item)) continue
            candidates.add(d)
        }
        if (candidates.isEmpty) return 0F
        candidates.sort(byNeed)
        var left = cap
        var value = 0F
        var stops = 0
        for (d in candidates) {
            if (left < minTransfer || trip.size >= MAX_STOPS) break
            val allowed = if (d.level == Level.FIGHT) left else min(left, spare - (cap - left))
            if (allowed < minTransfer) continue
            val alloc = min(d.accepted, allowed)
            d.alloc = alloc
            trip.add(d)
            if (d.level == trip.first().level) {
                value += alloc * d.urgency * weight(d)
                stops++
            }
            left -= alloc
        }
        return if (stops == 0) 0F else value / stops
    }

    /** Things we never want to put into [build]. */
    private fun canDepositInto(build: Building, item: Item) =
        !(item == Items.blastCompound && build.block.findConsumer<ConsumeItems> { it is ConsumeItemExplode } != null) && // Don't explode things
        build.block.findConsumer<ConsumeItems> { it.booster && it is ConsumeItems && it.items.any { it.item == item } } == null // Don't provide boosters

    /**
     * Takes the output of full crafters and drills to a core, a factory that uses it, or a container with an unloader for it.
     * Like [transfer], it performs at most one action per call and goes through the same deposit limit and predicted inventory.
     * @return whether it is busy; false leaves this scan to [transfer]
     */
    private fun drain(): Boolean {
        val held = stackItem
        if (held == null || held != draining) draining = null
        if (held != null && draining == null) return false // Carrying something for a normal transfer
        val buildTree = me.team.data().buildingTree ?: return false
        buildTree.intersect(me.x - itemTransferRange, me.y - itemTransferRange, itemTransferRange * 2, itemTransferRange * 2, builds.clear())
        builds.retainAll { me.within(it, itemTransferRange) }
        val bestContainers = if (drainToContainers) findDrainDestinations() else null

        if (held != null) {
            // Fill up from other full buildings first, so that each deposit carries as much as possible
            if (me.itemCapacity() - stackAmount >= minTransfer && pickUp(held, me.itemCapacity() - stackAmount)) return true
            val destination = drainDestination(held, stackAmount, bestContainers)
            if (destination == null) { // It filled up meanwhile
                draining = null
                return false
            }
            if (actor.deposits.ready()) justTransferred = true
            depositOrQueue(destination)
            return true
        }

        drainCounts.fill(0)
        for (b in builds) {
            val i = drainable(b) ?: continue
            drainCounts[i.id.toInt()] += b.items[i] - TransferPlanner.outgoing(b, i)
        }
        var best: Item? = null
        var bestAmount = max(minTransferTotal, minTransfer) - 1
        for (id in drainCounts.indices) {
            val i = content.item(id)
            val amount = min(drainCounts[id], me.itemCapacity())
            if (amount > bestAmount && drainDestination(i, amount, bestContainers) != null) {
                best = i
                bestAmount = amount
            }
        }
        if (best == null || !pickUp(best, me.itemCapacity())) return false
        draining = best
        return true
    }

    /** Takes up to [room] of [item] from the full building that has the most of it. @return whether there was one */
    private fun pickUp(item: Item, room: Int): Boolean {
        var source: Building? = null
        var most = minTransfer - 1
        for (b in builds) {
            if (drainable(b) != item) continue
            val amount = b.items[item] - TransferPlanner.outgoing(b, item)
            if (amount > most) { most = amount; source = b }
        }
        val from = source ?: return false
        val amount = min(most, room)
        val total = stackAmount + amount
        actor.requestItem(from, item, amount)
        TransferPlanner.withdrew(this, from, item, amount)
        expect(item, total)
        return true
    }

    /** The output that is blocking [build] because it's full, if any. */
    private fun drainable(build: Building): Item? = when (build) {
        is GenericCrafterBuild -> (build.block as GenericCrafter).outputItems?.find { build.items[it.item] + it.amount >= build.block.itemCapacity }?.item
        is DrillBuild -> build.dominantItem?.takeIf { build.items.total() >= build.block.itemCapacity }
        else -> null
    }

    /** Where to take [amount] drained [item]: the core in range, else the factory that takes the most, else a container that gets unloaded. */
    private fun drainDestination(item: Item, amount: Int, bestContainers: Array<Building?>?): Building? {
        fun accepts(b: Building) = depositAmount(b, item, amount) >= min(minTransfer, amount)
        me.closestCore()?.let { if (me.within(it, itemTransferRange) && accepts(it)) return it }
        val factory = builds.select { it.block !is StorageBlock && it !is NuclearReactorBuild && it.block.consumesItem(item) && canDepositInto(it, item) && accepts(it) }
            .max { b -> depositAmount(b, item, amount).toFloat() }
        return factory ?: bestContainers?.get(item.id.toInt())?.takeIf { accepts(it) }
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
                    val rate = consumption.rate(build, id, current, staticRate(build, i.amount.toFloat()))
                    val acceptedC = build.acceptStack(i.item, build.getMaximumAccepted(i.item), me)
                    if (acceptedC < minTransfer) return@forEach
                    addDemand(build, i.item, acceptedC, urgency(current, build.getMaximumAccepted(i.item), i.amount, rate, active), level(current, i.amount, active), hasMinItems(i.item, max(i.amount, minItems)))
                }
            }
            is ConsumeItemFilter -> {
                val turret = build as? ItemTurret.ItemTurretBuild
                val level: Level
                // Filter consumers burn any of several items, so judge them by their total stock rather than per item
                val urgency = if (turret != null) {
                    val block = turret.block as ItemTurret
                    val rate = consumption.rate(build, consumption.wholeStock, turret.totalAmmo, Float.NaN)
                    level = turretLevel(turret)
                    val urgency = urgency(turret.totalAmmo, block.maxAmmo, block.ammoPerShot, rate, true)
                    if (level == Level.FIGHT) max(urgency, 1F - TurretFeeder.fill(turret)) else urgency // Whatever the fill target is
                } else {
                    val total = build.items.total()
                    level = level(total, 1, active)
                    val rate = consumption.rate(build, consumption.wholeStock, total, staticRate(build, 1F))
                    urgency(total, build.block.itemCapacity, 1, rate, active)
                }
                content.items().each { i ->
                    val acceptedC = if (i == Items.blastCompound && build.block.findConsumer<Consume> { it is ConsumeItemExplode } != null) 0 else build.acceptStack(i, Int.MAX_VALUE, me)
                    if (acceptedC < minTransfer || !build.block.consumesItem(i)) return@each
                    if (turret != null) addDemand(build, i, acceptedC, urgency, level, hasMinItems(i, if (level == Level.FIGHT) minTransfer else minItems), true, getAmmoScore((build.block as ItemTurret).ammoTypes.get(i)))
                    else addDemand(build, i, acceptedC, urgency, level, hasMinItems(i))
                }
            }
            is ConsumeItemDynamic -> {
                cons.items.get(build).forEach { i -> // Get the current requirements
                    val id = i.item.id.toInt()
                    val current = build.items[id]
                    val rate = consumption.rate(build, id, current, Float.NaN)
                    val acceptedC = build.getMaximumAccepted(i.item) - current
                    if (acceptedC < minTransfer) return@forEach
                    addDemand(build, i.item, acceptedC, urgency(current, build.getMaximumAccepted(i.item), i.amount, rate, active), level(current, i.amount, active), hasMinItems(i.item, max(i.amount, minItems)))
                }
            }
            else -> throw IllegalStateException("This should never happen. Report this.")
        }
    }

    private fun addDemand(build: Building, item: Item, accepted: Int, urgency: Float, level: Level, requestable: Boolean, ammo: Boolean = false, dps: Float = 0F) {
        val d = if (demandCount < demands.size) demands[demandCount] else Demand().also { demands.add(it) }
        demandCount++
        d.build = build
        d.item = item
        // What others are already bringing (and deposits in flight) won't be needed from us. Turret ammo is shared by every ammo type
        d.accepted = max(accepted - TransferPlanner.incoming(build, item, this, ammo, true), 0)
        d.urgency = urgency
        d.level = level
        d.ammo = ammo
        d.dps = dps
        d.requestable = requestable
        d.alloc = 0
        if (urgency <= 0F || !requestable || d.accepted < minTransfer) return // Sufficiently supplied, already served, or the source can't spare this item

        val id = item.id.toInt()
        if (level < Level.TOP_UP) important[id] = true
        if (ammo) {
            ammoCounts[id] += d.accepted
            maxAmmoDps = max(maxAmmoDps, dps)
        } else {
            counts[id] += d.accepted
        }
    }

    /** The [Level] of a building with [current] of what it uses [perUse] of at once. [active]: see [urgency]. */
    private fun level(current: Int, perUse: Int, active: Boolean) = if (active && current < perUse) Level.EMPTY else Level.TOP_UP

    private fun turretLevel(turret: ItemTurret.ItemTurretBuild): Level {
        val level = level(turret.totalAmmo, (turret.block as ItemTurret).ammoPerShot, turret.enabled)
        val low = level == Level.EMPTY || TurretFeeder.fill(turret) < LOW_AMMO
        return if (turret.enabled && low && turret.enemyNear(FIGHT_MARGIN)) Level.FIGHT else level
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
