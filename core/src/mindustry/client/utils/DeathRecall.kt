package mindustry.client.utils

import arc.*
import arc.graphics.*
import arc.graphics.g2d.*
import arc.math.*
import arc.math.geom.*
import arc.util.*
import mindustry.Vars.*
import mindustry.core.*
import mindustry.game.EventType.*
import mindustry.graphics.*

/**
 * Remembers where your unit last died, marks the spot in the world (with an arrow when it's off-screen),
 * and lets `!back` navigate there. The marker clears once you get close to it or the map changes.
 */
object DeathRecall {
    private const val CLEAR_RANGE = 3 * 8f // world units

    /** Where the player's unit last died, or null if not since the map loaded / since we returned there. */
    @JvmStatic var deathPos: Vec2? = null
        private set
    private var deathUnitName = ""
    private val color = Color()

    fun init() {
        Events.on(UnitDeadEvent::class.java) {
            // killed() runs before the player is detached from the unit, so isLocal() is still accurate here
            if (it.unit.isLocal()) {
                deathPos = Vec2(it.unit.x, it.unit.y)
                deathUnitName = it.unit.type.localizedName
                DeathReport.died(it.unit)
            }
        }
        Events.on(WorldLoadEvent::class.java) { deathPos = null }
    }

    fun update() {
        val pos = deathPos ?: return
        if (!player.dead() && player.unit().within(pos, CLEAR_RANGE)) deathPos = null // Made it back
    }

    fun draw() {
        val pos = deathPos ?: return
        if (!Core.settings.getBool("deathmarker")) return
        val pulse = Mathf.absin(4f, 1f)
        color.set(Color.scarlet).a(0.6f + 0.4f * pulse)

        val bounds = Core.camera.bounds(Tmp.r3)
        if (bounds.contains(pos.x, pos.y)) {
            Drawf.target(pos.x, pos.y, 6f + pulse * 2f, color)
        } else if (!player.dead()) {
            Drawf.arrow(player.x, player.y, pos.x, pos.y, player.unit().hitSize + 24f, 4f, color)
        }
        Draw.reset()
    }

    fun describe(): String? {
        val pos = deathPos ?: return null
        return Core.bundle.format("client.deathrecall.where", deathUnitName, World.toTile(pos.x), World.toTile(pos.y))
    }
}
