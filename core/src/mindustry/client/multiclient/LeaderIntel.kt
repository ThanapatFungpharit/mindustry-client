package mindustry.client.multiclient

import arc.*
import mindustry.Vars.*
import mindustry.client.utils.*
import mindustry.entities.*
import mindustry.gen.*

/**
 * What the main player is doing, read every frame straight from this client. The bots run in the same process, so they
 * don't have to guess the main player's intent from server data: they see the input, the auto-shoot target and the build
 * queue the moment they change.
 */
object LeaderIntel {
    /** Whether the main player is shooting, by hand or through auto-shoot. */
    var shooting = false
        private set
    /** Where the main player is aiming. */
    var aimX = 0f
        private set
    var aimY = 0f
        private set
    /** The enemy the main player is shooting at, if any: auto-shoot's target, or whatever is under the aim. Bots lead it. */
    var target: Teamc? = null
        private set
    /** The damaged building of their own team the main player is repairing, by auto-target or by hand, if any. */
    var healTarget: Building? = null
        private set
    /** Whether the main player has build plans queued and building isn't paused. */
    var building = false
        private set
    /**
     * Whether the main player paused building by hand. Auto-pause (the "buildautopause" setting, which pauses when the queue
     * empties) doesn't count: that isn't a choice to stop, and it would also stop the bots rebuilding.
     */
    var buildPaused = false
        private set
    /** Size of the main player's build queue, to notice plans being cancelled or finished. */
    var planCount = 0
        private set
    /** Set on the frame the main player's shooting or building changes, so the bots re-plan at once. */
    var changed = false
        private set

    /** Formation spacing from the assist distance setting, in world units. */
    var spacing = 40f
        private set
    /** Angle the formation has circled by, when circle assist is on. */
    var theta = 0f
        private set

    /**
     * The way the main player is heading, smoothed: the direction they move in, or that they face while standing still.
     * Bots line up behind it, out of the main player's way.
     */
    var heading = 0f
        private set

    private const val PICK_RADIUS = 3f * 8f

    fun update() {
        val unit = player.unit()
        val alive = unit != null && !unit.dead
        val wasShooting = shooting
        val wasBuilding = building
        val wasPaused = buildPaused
        val oldCount = planCount

        shooting = alive && (player.shooting || unit.isShooting)
        buildPaused = alive && !control.input.isBuilding && !control.input.buildWasAutoPaused
        planCount = if (alive) unit.plans.size else 0
        building = alive && !buildPaused && planCount > 0
        if (alive) {
            aimX = unit.aimX
            aimY = unit.aimY
            val moving = unit.vel.len2() > 0.25f
            heading = arc.math.Angles.moveToward(heading, if (moving) unit.vel.angle() else unit.rotation,
                (if (moving) 8f else 2f) * arc.util.Time.delta)
        }
        target = if (!shooting) null else autoShootTarget?.takeIf { it.team() != player.team() && valid(it) }
            ?: Units.closestTarget(player.team(), aimX, aimY, PICK_RADIUS)?.takeIf(::valid)
        healTarget = if (!shooting || !unit.type.canHeal) null else ((autoShootTarget as? Building) ?: world.buildWorld(aimX, aimY))
            ?.takeIf { it.isValid && it.team == player.team() && it.damaged() }
        // A cancelled plan must be dropped by the bots at once, not after the next timed re-plan
        changed = shooting != wasShooting || building != wasBuilding || buildPaused != wasPaused || planCount < oldCount

        // Read once here instead of by every bot every frame
        spacing = 8f * Math.max(Core.settings.getFloat("assistdistance", 5f), 2f)
        if (Core.settings.getBool("circleassist")) {
            theta = (theta + arc.util.Time.delta / 60f * Core.settings.getFloat("circleassistspeed", 0f) * 360f) % 360f
        }
    }

    private fun valid(t: Teamc) = (t as? Healthc)?.isValid ?: t.isAdded
}
