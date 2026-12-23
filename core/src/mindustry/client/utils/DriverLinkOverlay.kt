package mindustry.client.utils

import arc.*
import arc.graphics.*
import arc.graphics.g2d.*
import arc.math.*
import arc.math.geom.*
import arc.util.*
import mindustry.Vars.*
import mindustry.client.ClientVars.*
import mindustry.content.*
import mindustry.gen.*
import mindustry.world.blocks.distribution.*
import mindustry.world.blocks.payloads.*

/** Lines between linked mass drivers, colored by whether they can send. */
object DriverLinkOverlay {
    private val working: Color = Color.green.cpy().a(.7f)
    private val waiting: Color = Color.yellow.cpy().a(.7f)
    private val unpowered: Color = Color(Color.red).a(0.7f)

    fun draw() {
        val bounds = Core.camera.bounds(Tmp.r3).grow(tilesizeF)
        if (showingMassDrivers) {
            val progress = (Time.globalTime % 80f) / 60f // 1 second arrow time with 0.333 second pause
            bounds.grow(tilesizeF * Blocks.massDriver.size - tilesizeF) // grow bounds to accommodate for entire mass driver
            val aS = Mathf.clamp(bounds.width / 100f, 8f, 20f) // arrow size
            massDrivers.forEach { b ->
                if (!b.linkValid() || !b.isDiscovered(player.team())) return@forEach
                val to = world.tile(b.link).build as? MassDriver.MassDriverBuild ?: return@forEach
                val toBlock = to.block as MassDriver
                drawLink(b, to, bounds, progress, aS,
                    if (b.efficiency <= 0f) unpowered
                    else if (b.state === MassDriver.DriverState.idle && toBlock.itemCapacity - to.items.total() < toBlock.minDistribute) waiting
                    else working
                )
            }
            Draw.reset()
            bounds.grow(tilesizeF * (Blocks.largePayloadMassDriver.size - Blocks.massDriver.size))
            payloadMassDrivers.forEach { b ->
                if (!b.linkValid() || !b.isDiscovered(player.team())) return@forEach
                val to = world.tile(b.link).build as? PayloadMassDriver.PayloadDriverBuild ?: return@forEach
                drawLink(b, to, bounds, progress, aS, if (to.state === PayloadMassDriver.PayloadDriverState.idle) waiting else working)
            }
            Draw.reset()
        }
    }

    /** A line between linked mass drivers, if it's in [bounds], with an arrow of size [arrow] that is [progress] of the way along (hidden above 1). */
    private fun drawLink(from: Building, to: Building, bounds: Rect, progress: Float, arrow: Float, color: Color) {
        if (!(bounds.contains(from.x, from.y) && bounds.contains(to.x, to.y)) && !Intersector.intersectSegmentRectangle(from.x, from.y, to.x, to.y, bounds)) return
        Lines.stroke(1.5f, color)
        Lines.line(from.x, from.y, to.x, to.y)
        // TODO: change color according to item type? or is that too inconsistent
        if (progress > 1f) return
        val x = Mathf.lerp(from.x, to.x, progress)
        val y = Mathf.lerp(from.y, to.y, progress)
        if (bounds.contains(x, y)) Tex.logicNode.draw(x - arrow / 2, y - arrow / 2, arrow / 2, arrow / 2, arrow, arrow, 1f, 1f, Mathf.angle(to.x - from.x, to.y - from.y))
    }
}
