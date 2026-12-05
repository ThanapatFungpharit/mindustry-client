package mindustry.client.utils

import arc.*
import arc.util.*
import mindustry.Vars.*
import mindustry.entities.units.*
import mindustry.world.*
import mindustry.world.blocks.environment.*

/** Queues boulders (and other breakable props) within build range for removal. They break instantly. */
object BoulderBreaker {
    private const val MAX_QUEUED = 4
    private const val BUSY_PLANS = 8
    private val timer = Interval()

    private fun isBoulder(tile: Tile) = tile.block() is Prop && tile.block().instantDeconstruct

    fun update() {
        if (!Core.settings.getBool("autobreakboulders") || !timer.get(15f)) return
        if (state.rules.editor || player.dead()) return
        val unit = player.unit() ?: return
        if (!unit.canBuild() || !unit.updateBuilding || unit.plans.size >= BUSY_PLANS) return

        var queued = unit.plans.count { it.breaking && it.tile()?.let(::isBoulder) == true }
        if (queued >= MAX_QUEUED) return
        val range = unit.type.buildRange - tilesize
        circle(unit.tileX(), unit.tileY(), range) { tile ->
            if (queued >= MAX_QUEUED || tile == null || !isBoulder(tile)) return@circle
            if (!Build.validBreak(unit.team, tile.x.toInt(), tile.y.toInt())) return@circle
            unit.addBuild(BuildPlan(tile.x.toInt(), tile.y.toInt()))
            queued++
        }
    }
}
