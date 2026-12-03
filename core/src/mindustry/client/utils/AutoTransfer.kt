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

/** An auto transfer setup based on Ferlern/extended-ui */
class AutoTransfer {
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
        /** Ticks before consumption data of buildings that haven't been seen is dropped */
        private const val TRACKER_TTL = 60F * 60F

        fun init() {
            // Main settings
            enabled = Core.settings.getBool("autotransfer", false)
            fromCores = Core.settings.getBool("autotransfer-fromcores", true)
            fromContainers = Core.settings.getBool("autotransfer-fromcontainers", true)
            minCoreItems = Core.settings.getInt("autotransfer-mincoreitems", 100)
            delay = Core.settings.getFloat("autotransfer-transferdelay", 60F)
            minTransferTotal = Core.settings.getInt("autotransfer-mintransfertotal", 10)
            minTransfer = Core.settings.getInt("autotransfer-mintransfer", 2)
            satisfiedFill = Core.settings.getInt("autotransfer-satisfiedpercent", 60).coerceIn(0, 100) / 100F
            // Drain settings, undocumented for now as drain is still experimental
            drain = Core.settings.getBool("autotransfer-drain", false)
            drainToContainers = Core.settings.getBool("autotransfer-draintocontainers", false)
        }
    }

    val builds = Seq<Building>(false) // Not ordered as we sort *after* mutation is finished.
    val containers = Seq<Building>()
    var item: Item? = null
    var timer = 0F
    /** Raw amount of each item wanted by buildings that actually need it */
    val counts = IntArray(content.items().size)
    val ammoCounts = IntArray(content.items().size)
    /** [counts] weighted by how urgently each building needs the item */
    val scores = FloatArray(content.items().size)
    val ammoScores = FloatArray(content.items().size)
    val dpsCounts = FloatArray(content.items().size)
    var core: Building? = null
    var justTransferred = false

    /** A single (building, item) need found during the last scan. Pooled to avoid creating garbage every scan. */
    private class Demand {
        lateinit var build: Building
        lateinit var item: Item
        var accepted = 0
        var urgency = 0F
        var ammo = false
        var requestable = false
    }
    private val demands = Seq<Demand>()
    private var demandCount = 0
    private val depositOrder = Seq<Demand>()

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
        if (!debug || player.unit().item() == null) return
        val held = player.unit().item()
        for (i in 0 until demandCount) {
            val d = demands[i]
            if (d.item != held || !d.build.isValid) continue
            val color = when {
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
        if (ratelimitRemaining <= 1) return // Leave one config for other stuff
        if (player.dead()) return
        player.unit()?.item() ?: return
        timer += Time.delta
        if (timer < delay) return
        timer -= delay
        counts.fill(0) // reset needed item counters
        ammoCounts.fill(0)
        scores.fill(0f)
        ammoScores.fill(0f)
        dpsCounts.fill(0f)
        demandCount = 0
        pruneTrackers()
        if (!justTransferred && drain && drain()) return
        justTransferred = false
        transfer()
    }

    /** Transfers items from core/containers into buildings, most urgent buildings first */
    private fun transfer() {
        core = if (fromCores) player.closestCore() else null
        if (Navigation.currentlyFollowing is MinePath) { // Only allow autotransfer + minepath when within mineTransferRange
            if (core != null && (Navigation.currentlyFollowing as MinePath).tile?.within(core, mineTransferRange - tilesize * 10) != true) return
        } // Ngl this looks spaghetti

        val buildTree = player.team().data().buildingTree ?: return
        var held = player.unit().stack.amount

        buildTree.intersect(player.x - itemTransferRange, player.y - itemTransferRange, itemTransferRange * 2, itemTransferRange * 2, builds.clear()) // grab all buildings in range

        if (fromContainers && (core == null || !player.within(core, itemTransferRange))) core = containers.selectFrom(builds) { it.block is StorageBlock && (item == null || it.items.has(item)) }.min { it -> it.dst(player) }

        // Gather what every nearby building needs and how badly it needs it
        val minItems = if (core == null) 0 else if (core is CoreBlock.CoreBuild) minCoreItems else 1 // FINISHME: Is this else 1 right? It seems odd...
        builds.retainAll { it.block.findConsumer<Consume?> { it is ConsumeItems || it is ConsumeItemFilter || it is ConsumeItemDynamic } != null && it !is NuclearReactorBuild && player.within(it, itemTransferRange) }
            .each { processTransferTarget(it, minItems) }

        // Deposit what we're holding into the buildings that need it most
        val heldItem = player.unit().item()
        depositOrder.clear()
        for (i in 0 until demandCount) {
            val d = demands[i]
            if (d.item == heldItem && d.urgency > 0F) depositOrder.add(d)
        }
        depositOrder.sort { d -> -d.urgency }
        for (d in depositOrder) {
            if (ratelimitRemaining <= 1 || held <= 0) break
            val remaining = depositIntoBuilding(d.build, held)
            val deposited = min(held - remaining, d.accepted)
            held = remaining
            if (deposited <= 0) continue
            markDeposited(d.build, d.item)
            if (!d.requestable) continue
            val id = d.item.id.toInt() // This demand is (being) satisfied, don't request items for it again
            if (d.ammo) {
                ammoCounts[id] -= deposited
                ammoScores[id] = max(0F, ammoScores[id] - deposited * d.urgency)
            } else {
                counts[id] -= deposited
                scores[id] = max(0F, scores[id] - deposited * d.urgency)
            }
        }

        // Pick the item with the highest urgency-weighted demand
        var bestID = -1
        for (i in counts.indices) {
            if (counts[i] >= minTransferTotal && (bestID == -1 || scores[i] > scores[bestID])) bestID = i
        }
        var bestAmmoID = -1 // Among ammo types, prefer the one that deals the most damage where it's needed
        for (i in ammoCounts.indices) {
            if (ammoCounts[i] >= minTransferTotal && (bestAmmoID == -1 || dpsCounts[i] > dpsCounts[bestAmmoID])) bestAmmoID = i
        }
        val doAmmo = bestAmmoID != -1 && (bestID == -1 || ammoScores[bestAmmoID] * AMMO_WEIGHT > scores[bestID])

        val chosen = if (doAmmo) bestAmmoID else bestID
        item = if (chosen == -1) null else content.item(chosen)
        val need = if (chosen == -1) 0 else if (doAmmo) ammoCounts[chosen] else counts[chosen]

        Time.run(delay/2F) {
            val unit = player.unit() ?: return@run // FINISHME: Should we reset the delay?
            val target = item
            val source = core
            if (target != null && source != null && player.within(source, itemTransferRange) && ratelimitRemaining > 1) {
                if (held > 0 && target != unit.stack.item && (!net.server() || unit.stack.amount > 0)) Call.transferInventory(player, source)
                else {
                    // Only take what the needy buildings can use, and never dip the core below its reserve
                    val holding = if (target == unit.stack.item) max(held, 0) else 0
                    var amount = need - holding
                    if (source is CoreBlock.CoreBuild) amount = min(amount, source.items[target] - minCoreItems)
                    if (amount >= minTransfer) Call.requestItem(player, source, target, amount)
                }
                item = null
                justTransferred = true
            } else {
                timer = delay
            }
        }
    }

    /** Transfers outputs from blocks into core/containers */
    private fun drain(): Boolean { // FINISHME: Until this class is refactored to have a more generic input output system I'm just gonna copy a lot of code into this function
        core = player.closestCore() ?: return false
        val nearCore = player.within(core, itemTransferRange)
        if (!nearCore) core = null

        val buildTree = player.team().data().buildingTree ?: return false
        buildTree.intersect(player.x - itemTransferRange, player.y - itemTransferRange, itemTransferRange * 2, itemTransferRange * 2, builds.clear()) // grab all buildings in range

        val bestContainers = if (!nearCore && drainToContainers) findDrainDestinations() else emptyArray() // This uses the nearby builds so we do this after the intersect

        val nonContainerBuilds = builds.select { it.block.findConsumer<Consume?> { it is ConsumeItems || it is ConsumeItemFilter || it is ConsumeItemDynamic } != null && it !is NuclearReactorBuild && player.within(it, itemTransferRange) }
            .sort { b -> -b.acceptStack(player.unit().item(), player.unit().stack.amount, player.unit()).toFloat() }

        nonContainerBuilds.each { processTransferTarget(it, 0) }

        val nonContainerDrainCounts = counts.copyOf() // Direct to factory drain targets. This is scuffed but oh well
        for ((index, i) in ammoCounts.withIndex()) nonContainerDrainCounts[index] += i // Include turret ammo counts as they're separate FINISHME: hack

        // Find the drainable items
        counts.fill(0)
        processDrainSources()

        var maxID = -1
        var maxCount = 0
        if (nearCore) { // Draining to core: Drain as much as possible always (without overfilling cores)
            val playerCap = player.unit().itemCapacity()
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
        if (item == null) return false

        maxCount = maxCount.coerceAtMost(player.unit().maxAccepted(item))
        builds.sort { b -> b.items[maxID].toFloat() - b.getMaximumAccepted(item) }.forEach {
            if (ratelimitRemaining <= 1 || it.items[maxID] < minTransfer || maxCount < minTransfer) return@forEach // No ratelimit left or this building doesn't have enough of the item or the player unit is full

            Call.requestItem(player, it, item, maxCount)
            maxCount -= it.items[maxID]
        }

        Time.run(delay/2F) {
            if (player.unit() == null) return@run // FINISHME: Should we reset the delay?
            if (core != null) { // Standard single target drain
                if (ratelimitRemaining > 1 && (maxCount != player.unit().maxAccepted(item) || maxCount == 0)) { // If theres ratelimit remaining and the player has grabbed anything or if the player is holding something else
                    if (maxCount == 0) { // We're holding something else and we need to dispose of it somehow
                        justTransferred = true // Force an autotransfer next time, draining probably won't fix much
                        timer = delay // Immediately pick up items on the next frame
                    }
                    if (core!!.getMaximumAccepted(item) > 0) Call.transferInventory(player, core) // Drain to the block
                }
            } else { // Drain into (possibly) multiple buildings
                var held = counts[maxID] // FINISHME: This number will probably be wrong, we should somehow fix this to save ratelimit
                nonContainerBuilds.forEach {
                    if (ratelimitRemaining <= 1) return@forEach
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
            if (it.block !is StorageBlock || it.block is CoreBlock || !player.within(it, itemTransferRange)) return@each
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
        if (held <= 0
        || player.unit().item() == Items.blastCompound && build.block.findConsumer<ConsumeItems> { it is ConsumeItemExplode } != null // Don't explode things
        || build.block.findConsumer<ConsumeItems> { it.booster && it is ConsumeItems && it.items.any { it.item == player.unit().item()} } != null // Don't provide boosters
        ) return held
        val accepted = build.acceptStack(player.unit().item(), player.unit().stack.amount, player.unit())

        if (accepted <= 0) return held // FINISHME: Shouldn't we be enforcing minTransfer here too?
        Call.transferInventory(player, build)
        return held - accepted
    }

    /** Records the needs of [build] as [Demand]s and adds the ones worth fulfilling to [counts], [ammoCounts], [scores], [ammoScores] and [dpsCounts]. */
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
                    val acceptedC = build.acceptStack(i.item, build.getMaximumAccepted(i.item), player.unit())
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
                    val acceptedC = if (i == Items.blastCompound && build.block.findConsumer<Consume> { it is ConsumeItemExplode } != null) 0 else build.acceptStack(i, Int.MAX_VALUE, player.unit())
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
        d.accepted = accepted
        d.urgency = urgency
        d.ammo = ammo
        d.requestable = requestable
        if (urgency <= 0F || !requestable) return // Sufficiently supplied, or the source can't spare this item

        val id = item.id.toInt()
        if (ammo) {
            ammoCounts[id] += accepted
            ammoScores[id] += accepted * urgency
            dpsCounts[id] += accepted * urgency * dps
        } else {
            counts[id] += accepted
            scores[id] += accepted * urgency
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
