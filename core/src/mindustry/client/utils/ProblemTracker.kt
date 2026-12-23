package mindustry.client.utils

import arc.struct.*
import arc.util.*
import mindustry.Vars.*
import mindustry.client.ui.*
import mindustry.gen.*

/**
 * Keeps the buildings a [BuildingScan] finds something wrong with: only those where it lasts for a while count as [problems],
 * and [alert] tells the player about each of them once. [T] describes a problem, [building] is where it is.
 */
class ProblemTracker<T : Any>(alertCooldown: Long, private val building: (T) -> Building) {
    /** What was wrong as of the last finished pass. */
    var problems = Seq<T>(false)
        private set
    private var next = Seq<T>(false)
    /** pos -> Time.time when first seen with a problem */
    private var since = IntFloatMap()
    private var nextSince = IntFloatMap()
    private var alerted = IntSet()
    private var nextAlerted = IntSet()
    private val cooldown = Cooldown(alertCooldown)
    private var delay = 0f

    /** Starts a pass. A problem counts once it has lasted [delay] ticks. */
    fun begin(delay: Float) {
        this.delay = delay
        next.clear()
        nextSince.clear()
    }

    fun report(problem: T) {
        val pos = building(problem).pos()
        val start = since.get(pos, Time.time)
        nextSince.put(pos, start)
        if (Time.time - start >= delay) next.add(problem)
    }

    fun finish() {
        problems = next.also { next = problems }
        since = nextSince.also { nextSince = since }
    }

    fun clear() {
        problems.clear()
        since.clear()
        alerted.clear()
    }

    /** The one of [candidates] closest to the player that wasn't alerted to yet, and how many of those there are. A problem that goes away and comes back is new again. */
    fun unseen(candidates: Seq<T>): Pair<T, Int>? {
        nextAlerted.clear()
        var nearest: T? = null
        var count = 0
        for (c in candidates) {
            val b = building(c)
            if (!b.isValid) continue
            if (alerted.contains(b.pos())) { nextAlerted.add(b.pos()); continue }
            count++
            if (nearest == null || b.dst2(player) < building(nearest).dst2(player)) nearest = c
        }
        alerted = nextAlerted.also { nextAlerted = alerted }
        return nearest?.let { it to count }
    }

    /** Call after every pass: alerts to the [unseen] ones of [candidates] if [enabled], with the text [message] makes of the nearest and the number of them. */
    fun alert(candidates: Seq<T>, enabled: Boolean, message: (T, Int) -> String) {
        val (nearest, count) = unseen(candidates) ?: return
        if (!enabled || !cooldown.ready()) return
        for (c in candidates) alerted.add(building(c).pos())
        Notify.alert(message(nearest, count))
    }
}
