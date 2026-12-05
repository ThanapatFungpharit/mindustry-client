package mindustry.client.multiclient

import arc.math.geom.*
import arc.struct.*
import arc.util.*
import mindustry.Vars.*
import mindustry.client.navigation.*
import mindustry.entities.units.*
import mindustry.gen.*
import java.util.concurrent.*

/**
 * Moves a bot to a far-away spot without walking into enemy fire. Paths come from the client's A* ([Navigator.findPathFor])
 * with the bot's own [BotThreats] as obstacles; they are computed on the client thread so the game never waits for them.
 * When a threat moves onto the bot (an enemy unit walking up, a turret getting ammo), the bot backs out of its range first.
 */
class BotTravel(private val ai: AIController) {
    private val path = Seq<Vec2>()
    private val goal = Vec2(Float.NaN, Float.NaN)
    private var job: CompletableFuture<Seq<Vec2>>? = null
    private var requestedAt = 0L
    private val tmp = Vec2()

    private companion object {
        const val REPATH_MS = 3000L
        /** The goal moved this far: the old path is useless. */
        const val GOAL_MOVED = 3f * tilesize
        const val WAYPOINT_REACHED = 1.5f * tilesize
    }

    /** Move toward [target] until within [range] of it. @return whether the bot is already in range. */
    fun moveTo(target: Position, range: Float): Boolean {
        val unit = ai.unit()
        val threats = BotThreats.get(unit.type)

        // Get out of fire before anything else, straight away from the threat's center
        BotThreats.at(threats, unit.x, unit.y)?.let { danger ->
            tmp.set(unit).sub(danger.x, danger.y)
            if (tmp.isZero) tmp.set(1f, 0f)
            tmp.setLength(danger.radius + tilesize * 2f).add(danger.x, danger.y)
            ai.moveTo(tmp, 2f, 10f)
            path.clear() // It was planned before this threat; plan again once out
            return false
        }

        if (unit.within(target, range)) {
            path.clear()
            return true
        }

        val goalMoved = !goal.within(target, GOAL_MOVED)
        if (goalMoved) path.clear()
        if (job == null && (goalMoved || Time.timeSinceMillis(requestedAt) > REPATH_MS)) request(target, threats)
        job?.takeIf { it.isDone }?.let {
            job = null
            if (!it.isCompletedExceptionally) path.set(it.get())
        }

        // Skip waypoints already reached; the path's last point is the target itself
        while (path.size > 1 && unit.within(path.first(), WAYPOINT_REACHED)) path.remove(0)
        if (path.size > 1) ai.moveTo(path.first(), 2f, 20f)
        else ai.moveTo(target, range * 0.8f, 20f) // No path yet, or almost there: head straight for it
        return false
    }

    private fun request(target: Position, threats: Seq<Circle>) {
        val unit = ai.unit()
        goal.set(target.x, target.y)
        requestedAt = Time.millis()
        val start = Vec2(unit.x, unit.y)
        val end = Vec2(target.x, target.y)
        // Copies: the client thread mustn't see the main thread change them
        val obstacles = Seq<Circle>(threats.size).also { s -> threats.each { s.add(Circle(it.x, it.y, it.radius)) } }
        val solidity = if (BotThreats.flies(unit.type)) null else unit.solidity()
        job = clientThread.submit {
            val points = Navigation.navigator.findPathFor(start, end, obstacles) { x, y -> solidity?.solid(x, y) ?: false }
            Seq<Vec2>(points.size).also { out -> points.forEach { out.add(Vec2(it.x, it.y)) } }
        }
    }

    fun reset() {
        path.clear()
        goal.set(Float.NaN, Float.NaN)
        job = null
    }
}
