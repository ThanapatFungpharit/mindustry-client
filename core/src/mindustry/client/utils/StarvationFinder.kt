package mindustry.client.utils

import arc.*
import arc.graphics.*
import arc.graphics.g2d.*
import arc.math.*
import arc.struct.*
import arc.util.*
import mindustry.Vars.*

import mindustry.ctype.*
import mindustry.game.EventType.*
import mindustry.gen.*
import mindustry.graphics.*
import mindustry.type.*
import mindustry.world.blocks.defense.turrets.*
import mindustry.world.blocks.distribution.*
import mindustry.world.blocks.power.*
import mindustry.world.blocks.production.*
import mindustry.world.blocks.storage.*
import mindustry.world.consumers.*

/**
 * The opposite of [OverloadAlarm]: finds buildings on the player's team that stand idle, says why, and follows the supply
 * upstream to the building that is really at fault (e.g. a smelter is idle because the drill feeding it has no power).
 */
object StarvationFinder {
    enum class Reason { NO_ITEM, NO_LIQUID, NO_POWER, NO_AMMO, OUTPUT_FULL, NO_HEAT, CLOGGED, NOT_SUPPLIED, SOURCE_EMPTY, NO_GENERATOR, POWER_SHORT, TOO_SLOW }

    /** Why [build] isn't running. [content] is the missing (or clogging) item or liquid, if that is known. */
    class Diagnosis(@JvmField val build: Building, @JvmField val reason: Reason, @JvmField val content: UnlockableContent? = null) {
        fun describe(): String {
            val name = content?.let { (if (it.hasEmoji()) it.emoji() + " " else "") + it.localizedName } ?: Core.bundle.get("client.starvation.input")
            return Core.bundle.format("client.starvation.reason." + reason.name.lowercase(), name)
        }
    }

    private const val SCAN_INTERVAL = 60f // ticks
    private const val ALERT_COOLDOWN = 15_000L // ms
    private const val MAX_TRACE = 1500 // buildings visited per trace
    private const val MAX_DEPTH = 8
    /** A power graph satisfied less than this makes its consumers count as unpowered. */
    private const val LOW_POWER = 0.25f

    private var since = IntFloatMap()
    private var nextSince = IntFloatMap()
    private val starved = Seq<Diagnosis>(false)
    private var alerted = IntSet()
    private var nextAlerted = IntSet()
    private var lastAlert = 0L
    private val timer = Interval()
    private val color = Color()

    private var hovered: Building? = null
    private var hoveredAt = 0f
    private var hoveredText = ""

    fun init() {
        Events.on(WorldLoadEvent::class.java) { clear() }
    }

    private fun clear() {
        since.clear()
        starved.clear()
        alerted.clear()
        hovered = null
    }

    /** Why [b] can't run right now, or null when it runs, has nothing to do, or was switched off on purpose. */
    fun diagnose(b: Building): Diagnosis? {
        if (!b.enabled || b.cheating()) return null
        val block = b.block

        if (b is Turret.TurretBuild) {
            // hasAmmo() is also false without power or coolant, so look at the ammo itself first
            if (b is ItemTurret.ItemTurretBuild && b.totalAmmo < (block as ItemTurret).ammoPerShot) return Diagnosis(b, Reason.NO_AMMO)
            if (unpowered(b)) return Diagnosis(b, Reason.NO_POWER)
            for (cons in block.nonOptionalConsumers) if (cons !is ConsumeItemFilter) missing(b, cons)?.let { return it }
            return if ((block is LiquidTurret || block is ContinuousLiquidTurret) && !b.hasAmmo()) Diagnosis(b, Reason.NO_AMMO) else null
        }

        if (!b.shouldConsume()) {
            val full = when (b) {
                is GenericCrafter.GenericCrafterBuild -> true // Enabled, so a full output is the only other reason
                is Drill.DrillBuild -> b.dominantItem != null
                else -> false // No target, no plan selected...: nothing to do rather than starved
            }
            return if (full) Diagnosis(b, Reason.OUTPUT_FULL) else null
        }

        // Missing inputs come before power: a factory without its inputs doesn't ask for power either
        for (cons in block.nonOptionalConsumers) missing(b, cons)?.let { return it }
        if (unpowered(b)) return Diagnosis(b, Reason.NO_POWER)
        if (b is HeatCrafter.HeatCrafterBuild && b.heatRequirement() > 0f && b.heat <= 0f) return Diagnosis(b, Reason.NO_HEAT)
        return null
    }

    private fun unpowered(b: Building) = b.block.consPower.let { it != null && !it.buffered && it.usage > 0f && !it.optional } && b.power != null && b.power.status < LOW_POWER

    // The stock is checked directly, as some consumers' efficiency() is only right during the building's own update
    private fun missing(b: Building, cons: Consume): Diagnosis? {
        when (cons) {
            is ConsumeItems -> if (b.items != null && !b.consumeTriggerValid()) {
                cons.items.find { b.items[it.item] < Mathf.round(it.amount * cons.multiplier.get(b)) }?.let { return Diagnosis(b, Reason.NO_ITEM, it.item) }
            }
            is ConsumeItemDynamic -> if (b.items != null && !b.consumeTriggerValid()) {
                cons.items.get(b).find { b.items[it.item] < Mathf.round(it.amount * cons.multiplier.get(b)) }?.let { return Diagnosis(b, Reason.NO_ITEM, it.item) }
            }
            is ConsumeItemFilter -> if (b.items != null && !b.consumeTriggerValid() && cons.getConsumed(b) == null) {
                return Diagnosis(b, Reason.NO_ITEM, content.items().find { cons.filter.get(it) }?.takeIf { only -> content.items().count { cons.filter.get(it) } == 1 && only != null })
            }
            is ConsumeLiquid -> if (b.liquids != null && b.liquids[cons.liquid] < 0.01f) return Diagnosis(b, Reason.NO_LIQUID, cons.liquid)
            is ConsumeLiquids -> if (b.liquids != null) cons.liquids.find { b.liquids[it.liquid] < 0.01f }?.let { return Diagnosis(b, Reason.NO_LIQUID, it.liquid) }
            is ConsumeLiquidFilter -> if (b.liquids != null && content.liquids().none { cons.filter.get(it) && b.liquids[it] >= 0.01f }) return Diagnosis(b, Reason.NO_LIQUID)
        }
        return null
    }

    private inline fun <T> Seq<T>.none(predicate: (T) -> Boolean): Boolean {
        for (i in 0 until size) if (predicate(get(i))) return false
        return true
    }

    /** Whether [from] passes its items on to [to]. */
    private fun feeds(from: Building, to: Building): Boolean = when (from) {
        is Conveyor.ConveyorBuild -> from.next === to
        is StackConveyor.StackConveyorBuild -> from.front() === to || from.link == to.pos()
        is Duct.DuctBuild -> from.next === to
        // The far end of a bridge drops items into its neighbours; the near end only sends them over
        is BufferedItemBridge.BufferedItemBridgeBuild, is ItemBridge.ItemBridgeBuild -> world.build((from as ItemBridge.ItemBridgeBuild).link) !is ItemBridge.ItemBridgeBuild
        is DirectionBridge.DirectionBridgeBuild -> from.findLink() == null
        is Junction.JunctionBuild, is Router.RouterBuild, is Sorter.SorterBuild, is OverflowGate.OverflowGateBuild,
        is DuctRouter.DuctRouterBuild, is OverflowDuct.OverflowDuctBuild -> to.block !is Conveyor || to.front() !== from
        is MassDriver.MassDriverBuild -> world.build(from.link) !is MassDriver.MassDriverBuild
        is Unloader.UnloaderBuild, is DirectionalUnloader.DirectionalUnloaderBuild -> true
        is GenericCrafter.GenericCrafterBuild, is Separator.SeparatorBuild, is Drill.DrillBuild, is BeamDrill.BeamDrillBuild, is WallCrafter.WallCrafterBuild -> true
        else -> false
    }

    private fun produces(b: Building, item: Item): Boolean = when (b) {
        is GenericCrafter.GenericCrafterBuild -> (b.block as GenericCrafter).outputItems?.any { it.item == item } == true
        is Separator.SeparatorBuild -> (b.block as Separator).results.any { it.item == item }
        is Drill.DrillBuild -> b.dominantItem == item
        is BeamDrill.BeamDrillBuild -> b.lastItem == item
        is WallCrafter.WallCrafterBuild -> (b.block as WallCrafter).output == item
        else -> false
    }

    /** Follows [d] upstream to its root cause. Returns [d] itself when that can't be narrowed down. */
    fun trace(d: Diagnosis): Diagnosis = trace(d, IntSet(), 0)

    private fun trace(d: Diagnosis, seen: IntSet, depth: Int): Diagnosis {
        if (depth >= MAX_DEPTH || !seen.add(d.build.pos())) return d
        return when (d.reason) {
            Reason.NO_POWER -> tracePower(d, seen, depth)
            Reason.NO_ITEM -> traceItem(d, seen, depth)
            else -> d
        }
    }

    private fun tracePower(d: Diagnosis, seen: IntSet, depth: Int): Diagnosis {
        val graph = d.build.power?.graph ?: return d
        if (graph.producers.isEmpty) return Diagnosis(d.build, Reason.NO_GENERATOR)
        // A generator that stands still for lack of fuel explains it better than the shortage does
        for (i in 0 until graph.producers.size) {
            val g = graph.producers[i]
            if (g.powerProduction > 0f) continue
            diagnose(g)?.takeIf { it.reason != Reason.NO_POWER }?.let { return trace(it, seen, depth + 1) }
        }
        return Diagnosis(d.build, Reason.POWER_SHORT)
    }

    private fun traceItem(d: Diagnosis, seen: IntSet, depth: Int): Diagnosis {
        val item = d.content as? Item ?: return d
        val visited = IntSet()
        val queue = Queue<Building>()
        queue.addLast(d.build)
        visited.add(d.build.pos())
        var fed = false
        var farthest = d.build
        var working = false
        var broken: Diagnosis? = null
        var clogged: Diagnosis? = null

        while (!queue.isEmpty && visited.size < MAX_TRACE) {
            val to = queue.removeFirst()
            farthest = to
            fun visit(from: Building) {
                if (from.team != d.build.team || !visited.add(from.pos())) return
                fed = true
                if (from is Unloader.UnloaderBuild) { // Takes from the storage next to it
                    if (from.sortItem != null && from.sortItem != item) return
                    val stores = from.proximity.select { it.block is StorageBlock }
                    if (stores.isEmpty) return
                    if (stores.contains { it.items[item] > 0 }) working = true
                    else if (broken == null) broken = Diagnosis(stores.first(), Reason.SOURCE_EMPTY, item)
                    return
                }
                if (produces(from, item)) {
                    val why = diagnose(from)
                    // Its output is full, yet we don't get any: the line between is at fault
                    if (why == null || why.reason == Reason.OUTPUT_FULL) working = true
                    else if (broken == null) broken = trace(why, seen, depth + 1)
                    return
                }
                if (from is GenericCrafter.GenericCrafterBuild || from is Drill.DrillBuild) return // Makes something else
                if (from is Conveyor.ConveyorBuild && from.len > 0 && from.clogHeat > 0.5f) {
                    val front = from.ids[from.len - 1]
                    // Only the last conveyor tells which item is stuck: the ones behind it just wait
                    if (clogged == null && front != null && to === d.build && front != item && !to.acceptItem(from, front)) clogged = Diagnosis(from, Reason.CLOGGED, front)
                }
                queue.addLast(from)
            }
            for (i in 0 until to.proximity.size) {
                val from = to.proximity[i]
                if (feeds(from, to)) visit(from)
            }
            if (to is ItemBridge.ItemBridgeBuild) for (i in 0 until to.incoming.size) world.build(to.incoming[i])?.let { visit(it) }
            if (to is DirectionBridge.DirectionBridgeBuild) to.occupied.forEach { if (it != null) visit(it) }
        }
        return when {
            clogged != null -> clogged!!
            broken != null && !working -> broken!!
            !fed -> Diagnosis(d.build, Reason.NOT_SUPPLIED, item)
            working -> Diagnosis(d.build, Reason.TOO_SLOW, item)
            else -> Diagnosis(farthest, Reason.NOT_SUPPLIED, item) // The line starts here, with nothing feeding it this item
        }
    }

    fun update() {
        if (!Core.settings.getBool("starvation") || player == null || !state.isGame) {
            if (!since.isEmpty || !starved.isEmpty) clear()
            return
        }
        if (!timer.get(SCAN_INTERVAL)) return
        val delay = Core.settings.getInt("starvation-delay", 10) * 60f
        starved.clear()
        nextSince.clear()
        for (b in player.team().data().buildings) {
            val d = diagnose(b) ?: continue
            val start = since.get(b.pos(), Time.time)
            nextSince.put(b.pos(), start)
            if (Time.time - start >= delay) starved.add(d)
        }
        since = nextSince.also { nextSince = since }

        nextAlerted.clear()
        var nearest: Diagnosis? = null
        var count = 0
        for (d in starved) {
            if (d.reason == Reason.OUTPUT_FULL) continue // Normal in a base that is doing well: highlighted, but no alarm
            if (alerted.contains(d.build.pos())) { nextAlerted.add(d.build.pos()); continue }
            count++
            if (nearest == null || d.build.dst2(player) < nearest.build.dst2(player)) nearest = d
        }
        if (nearest != null && Core.settings.getBool("starvation-notify") && Time.timeSinceMillis(lastAlert) > ALERT_COOLDOWN) {
            lastAlert = Time.millis()
            for (d in starved) nextAlerted.add(d.build.pos())
            ui.showInfoToast(Core.bundle.format("client.starvation.alert", count, nearest.build.block.localizedName, nearest.build.tileX(), nearest.build.tileY(), trace(nearest).describe()), 4f)
            Sounds.uiNotify.play(Core.settings.getInt("sfxvol") / 100f)
        }
        alerted = nextAlerted.also { nextAlerted = alerted }
    }

    /** On-screen part of [starved], only used while drawing */
    private val visible = Seq<Diagnosis>(false)

    fun draw() {
        if (starved.isEmpty || !Core.settings.getBool("starvation")) return
        val bounds = Core.camera.bounds(Tmp.r3).grow(tilesize * 4f)
        val pulse = Mathf.absin(5f, 1f)
        val mouse = Core.input.mouseWorld()
        val over = world.buildWorld(mouse.x, mouse.y)
        // The outlines, content icons and font icons are on different textures. Mixing them would flush the batch (and reupload
        // its buffers) several times per building, so each kind is drawn in its own pass
        var hoveredCause: Diagnosis? = null
        visible.clear()
        for (d in starved) {
            val b = d.build
            if (!b.isValid || !bounds.contains(b.x, b.y)) continue
            visible.add(d)
            if (b === over) hoveredCause = d
            color.set(if (d.reason == Reason.OUTPUT_FULL) Color.orange else Color.scarlet).a(if (d.reason == Reason.OUTPUT_FULL) 0.25f else 0.35f + 0.35f * pulse)
            Drawf.selected(b, color)
        }
        Draw.color()
        for (d in visible) d.content?.let { Draw.rect(it.uiIcon, d.build.x, d.build.y, 6f, 6f) }
        for (d in visible) {
            if (d.content != null) continue
            val icon = when (d.reason) {
                Reason.NO_POWER -> Icon.power.region
                Reason.OUTPUT_FULL -> Icon.box.region
                else -> Icon.warning.region
            }
            Draw.rect(icon, d.build.x, d.build.y, 6f, 6f)
        }
        visible.clear()
        hoveredCause?.let(::drawCause)
        Draw.reset()
    }

    /** For the building under the cursor: what is wrong with it, and a line to the root cause. */
    private fun drawCause(d: Diagnosis) {
        if (hovered !== d.build || Time.time - hoveredAt > 60f) { // Tracing walks the whole supply line: not every frame
            hovered = d.build
            hoveredAt = Time.time
            hoveredRoot = trace(d)
            val root = hoveredRoot!!
            hoveredText = d.describe() + if (root === d) "" else "\n" + (if (root.build === d.build) "" else "${root.build.block.localizedName} (${root.build.tileX()}, ${root.build.tileY()}): ") + root.describe()
        }
        val root = hoveredRoot ?: return
        if (root.build !== d.build && root.build.isValid) {
            Lines.stroke(1.5f, Color.scarlet)
            Lines.line(d.build.x, d.build.y, root.build.x, root.build.y)
            Drawf.selected(root.build, Color.scarlet)
        }
        mindustry.ui.Fonts.outline.draw(hoveredText, d.build.x, d.build.y + d.build.hitSize() / 2f + 10f, Color.white, 0.25f, false, Align.center)
        Draw.color()
    }
    private var hoveredRoot: Diagnosis? = null

    /** Every starved building grouped by root cause, most affected first, for the `!starving` command. Scans right away, without the delay. */
    fun report(): List<Pair<Diagnosis, Int>> {
        val causes = LinkedHashMap<Triple<Int, Reason, UnlockableContent?>, Pair<Diagnosis, Int>>()
        for (b in player.team().data().buildings) {
            val d = diagnose(b)?.takeIf { it.reason != Reason.OUTPUT_FULL } ?: continue
            val root = trace(d)
            val key = Triple(root.build.pos(), root.reason, root.content)
            causes[key] = root to (causes[key]?.second ?: 0) + 1
        }
        return causes.values.sortedByDescending { it.second }
    }
}
