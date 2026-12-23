package mindustry.client.multiclient

import arc.math.*
import arc.struct.*
import arc.util.*
import mindustry.Vars.*
import mindustry.entities.units.*
import mindustry.game.*
import mindustry.type.*
import mindustry.world.blocks.ConstructBlock.*

/**
 * Which build plans can make progress right now. The bots leave the others for later and do something else meanwhile,
 * instead of hovering over them:
 * - plans the core lacks the items for wait until it has some again ([shortages] says what is missing, so it can be mined);
 * - plans a bot was working on without any progress, for whatever reason (a unit in the way, the server refusing it...),
 *   are set aside for [RETRY_MS].
 */
object BuildReadiness {
    /** Same as BuilderComp.shouldSkip: builders pass over a plan when the core has fewer than this of an item it needs. */
    const val START_ITEMS = 15
    /** A plan that ran out of items resumes at this many, so the bots don't switch back and forth for every few items. */
    const val RESUME_ITEMS = 60
    /** No progress for this long while in range: the plan is stuck. */
    const val STALL_MS = 4_000L
    const val RETRY_MS = 10_000L

    /** Items that plans are waiting for. */
    val shortages = ObjectSet<Item>()
    private var waiting = IntSet()
    private var nextWaiting = IntSet()
    private val retryAt = ObjectMap<Int, Long>()

    /** Called before checking all plans again with [check]. */
    fun begin() {
        shortages.clear()
        // Plans that are gone by now aren't carried over
        val old = waiting
        waiting = nextWaiting
        nextWaiting = old
        nextWaiting.clear()
        val now = Time.millis()
        val it = retryAt.entries().iterator()
        while (it.hasNext()) if (it.next().value <= now) it.remove()
    }

    /** Whether [plan], already known to be valid, can make progress now. Call once per plan after [begin]. */
    fun check(plan: BuildPlan, team: Team): Boolean {
        val key = plan.pos()
        if (retryAt.containsKey(key)) return false
        if (!needsItems(plan, team)) return true
        val items = team.core()?.items ?: return false
        val limit = if (waiting.contains(key)) RESUME_ITEMS else START_ITEMS
        var ready = true
        val progress = (plan.build() as? ConstructBuild)?.progress ?: 0f
        for (stack in plan.block.requirements) {
            val need = needed(stack.amount, state.rules.buildCostMultiplier, progress, limit)
            if (need == 0 || items.has(stack.item, need)) continue
            shortages.add(stack.item)
            ready = false
        }
        if (!ready) nextWaiting.add(key)
        return ready
    }

    private fun needsItems(plan: BuildPlan, team: Team) = !(plan.breaking || state.rules.infiniteResources ||
        team.rules().infiniteResources || plan.isRotation(team) || plan.isDerelictRepair)

    /** How many of an item costing [amount] the core must have for a construction at [progress] to be worth going to, at most [limit]. */
    fun needed(amount: Int, multiplier: Float, progress: Float, limit: Int): Int {
        val cost = Mathf.round(amount * multiplier)
        if (cost <= 0) return 0
        return Mathf.ceil(cost * (1f - Mathf.clamp(progress))).coerceIn(1, limit)
    }

    /** Sets [plan] aside for a while. */
    fun postpone(plan: BuildPlan) {
        retryAt.put(plan.pos(), Time.millis() + RETRY_MS)
    }

    fun clear() {
        shortages.clear()
        waiting.clear()
        nextWaiting.clear()
        retryAt.clear()
    }

    private fun BuildPlan.pos() = arc.math.geom.Point2.pack(x, y)

    /** Notices when a builder stops getting anywhere. */
    class Watch {
        private var last = Double.NaN
        private var since = 0L

        /** @param state anything that changes whenever there is progress. @return whether it has been the same for [STALL_MS] */
        fun stalled(state: Double, now: Long): Boolean {
            if (state != last) {
                last = state
                since = now
                return false
            }
            return now - since >= STALL_MS
        }

        fun reset() { last = Double.NaN }
    }
}
