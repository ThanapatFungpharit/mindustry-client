package mindustry.client.utils

import arc.*
import arc.graphics.*
import arc.graphics.g2d.*
import arc.math.*
import arc.struct.*
import arc.util.*
import mindustry.Vars.*
import mindustry.gen.*
import mindustry.graphics.*
import mindustry.world.blocks.distribution.*

/**
 * Warns when conveyors, ducts or bridges on the player's team stay backed up.
 * A building is "overloaded" once it has been jammed for `overloadalarm-delay` seconds.
 * The "heads" are overloaded buildings whose output isn't overloaded, i.e. where the jam actually is.
 */
object OverloadAlarm : BuildingScan {
    private const val ALERT_COOLDOWN = 10_000L // ms

    private val tracker = ProblemTracker<Building>(ALERT_COOLDOWN) { it }
    private val overloadedSet = IntSet()
    private val heads = Seq<Building>(false)
    private val color = Color()

    override fun enabled() = Core.settings.getBool("overloadalarm")

    override fun clear() {
        tracker.clear()
        overloadedSet.clear()
        heads.clear()
    }

    private fun jammed(b: Building) = when (b) {
        is Conveyor.ConveyorBuild -> b.len > 0 && b.clogHeat > 0.5f
        is Duct.DuctBuild -> b.current != null && b.next != null && b.progress >= 1f - 1f / (b.block as Duct).speed
        is ItemBridge.ItemBridgeBuild -> b.items != null && b.block.hasItems && b.items.total() >= b.block.itemCapacity // Liquid bridges extend ItemBridge but have no items
        is DirectionBridge.DirectionBridgeBuild -> b.items != null && b.block.itemCapacity > 0 && b.items.total() >= b.block.itemCapacity
        else -> false
    }

    /** Where [b] sends its items, or null if it outputs into arbitrary neighbours. */
    private fun downstream(b: Building): Building? = when (b) {
        is Conveyor.ConveyorBuild -> b.next
        is Duct.DuctBuild -> b.next
        is ItemBridge.ItemBridgeBuild -> world.build(b.link)
        is DirectionBridge.DirectionBridgeBuild -> b.findLink()
        else -> null
    }

    private fun isHead(b: Building): Boolean {
        val down = downstream(b)
        if (down != null) return !overloadedSet.contains(down.pos())
        // Output end of a bridge: dumps into neighbours, so it's only the jam if none of the neighbours it feeds are jammed
        if (b is ItemBridge.ItemBridgeBuild || b is DirectionBridge.DirectionBridgeBuild) {
            return b.proximity.none { it != null && overloadedSet.contains(it.pos()) && downstream(it) != b }
        }
        return true
    }

    override fun begin() = tracker.begin(Core.settings.getInt("overloadalarm-delay") * 60f)

    override fun visit(b: Building) {
        if (jammed(b)) tracker.report(b)
    }

    override fun finish() {
        tracker.finish()
        overloadedSet.clear()
        heads.clear()
        for (b in tracker.problems) if (b.isValid) overloadedSet.add(b.pos())
        for (b in tracker.problems) if (b.isValid && isHead(b)) heads.add(b)
        tracker.alert(heads, Core.settings.getBool("overloadalarm-notify")) { nearest, _ ->
            Core.bundle.format("client.overloadalarm", heads.size, nearest.tileX(), nearest.tileY(), nearest.block.localizedName)
        }
    }

    fun draw() {
        if (tracker.problems.isEmpty || !Core.settings.getBool("overloadalarm")) return
        val bounds = Core.camera.bounds(Tmp.r3).grow(tilesize * 2f)
        val pulse = Mathf.absin(4f, 1f)

        // Every backed-up building, faintly
        color.set(Color.orange).a(0.25f + 0.25f * pulse)
        for (b in tracker.problems) {
            if (b.isValid && bounds.contains(b.x, b.y)) Drawf.selected(b, color)
        }

        // The jam points, strongly, with arrows from the player toward off-screen ones
        color.set(Color.scarlet).a(0.5f + 0.5f * pulse)
        val unit = player.unit()
        var arrows = 0
        for (h in heads) {
            if (!h.isValid) continue
            if (bounds.contains(h.x, h.y)) {
                Drawf.selected(h, color)
                Lines.stroke(1.5f, color)
                Lines.square(h.x, h.y, h.block.size * tilesize / 2f + 2f + pulse * 2f, 45f)
            } else if (unit != null && arrows < 5 && !player.dead()) {
                arrows++
                Drawf.arrow(player.x, player.y, h.x, h.y, unit.hitSize + 16f, 4f, color)
            }
        }
        Draw.reset()
    }
}
