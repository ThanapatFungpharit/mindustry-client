package mindustry.client.utils

import arc.*
import arc.struct.*
import arc.util.*
import mindustry.Vars.*
import mindustry.game.*
import mindustry.game.EventType.*
import mindustry.type.*
import kotlin.math.*

/**
 * Samples the player's core inventory once a second so `!rates` can report net income/consumption per minute.
 * Keeps up to [MAX_SECONDS] of history.
 */
object CoreRates {
    const val MAX_SECONDS = 300
    private const val CAPACITY = MAX_SECONDS + 1

    /** Ring buffer of core item amounts, indexed [sample][item id] */
    private var samples = arrayOf<IntArray>()
    private var head = 0 // index of the next slot to write
    private var count = 0
    private var team: Team? = null
    private val timer = Interval()

    fun init() {
        Events.on(WorldLoadEvent::class.java) { reset() }
    }

    private fun reset() {
        count = 0
        head = 0
        team = null
    }

    fun update() {
        if (!state.isGame || player == null || !timer.get(60f)) return
        val core = player.team().core()
        if (core == null || player.team() != team) {
            reset()
            if (core == null) return
            team = player.team()
        }
        val items = content.items()
        if (samples.size != CAPACITY || samples[0].size != items.size) samples = Array(CAPACITY) { IntArray(items.size) }

        val slot = samples[head]
        for (i in 0 until items.size) slot[i] = core.items.get(items[i])
        head = (head + 1) % CAPACITY
        count = min(count + 1, CAPACITY)
        updateForecasts(core.storageCapacity)
    }

    /** History used for forecasts: long enough to smooth out deliveries, short enough to notice changes. */
    private const val FORECAST_SECONDS = 60
    private const val FORECAST_MIN_SECONDS = 15
    /** Forecasts further away than this aren't shown: they are guesses, and there is time to react. */
    private const val FORECAST_HORIZON = 10 * 60f
    private var forecasts = arrayOf<String>()

    private fun updateForecasts(capacity: Int) {
        val items = content.items()
        if (forecasts.size != items.size) forecasts = Array(items.size) { "" }
        val enough = available() >= FORECAST_MIN_SECONDS
        for (i in 0 until items.size) {
            val seconds = if (enough) secondsLeft(amount(items[i]), rate(items[i], FORECAST_SECONDS), capacity) else Float.NaN
            forecasts[i] = when {
                seconds.isNaN() || abs(seconds) > FORECAST_HORIZON -> ""
                seconds < 0f -> " [scarlet]-${clock(-seconds)}[]"
                else -> " [lightgray]+${clock(seconds)}[]"
            }
        }
    }

    private fun amount(item: Item) = samples[(head - 1 + CAPACITY) % CAPACITY][item.id.toInt()]

    /** Seconds until [amount] changing by [perMinute] hits 0 (negative) or [capacity] (positive). NaN when it does neither. */
    @JvmStatic
    fun secondsLeft(amount: Int, perMinute: Float, capacity: Int): Float = when {
        perMinute < 0f && amount > 0 -> amount / perMinute * 60f
        perMinute > 0f && amount < capacity -> (capacity - amount) / perMinute * 60f
        else -> Float.NaN
    }

    fun clock(seconds: Float): String = ceil(seconds).toInt().let { "${it / 60}:${(it % 60).toString().padStart(2, '0')}" }

    /** Shown after [item]'s amount in the core item display: when it runs out (-m:ss) or fills the core (+m:ss), or nothing. */
    @JvmStatic
    fun forecast(item: Item): String =
        if (!Core.settings.getBool("coreforecast") || count == 0) "" else forecasts.getOrElse(item.id.toInt()) { "" }

    private val needed = ObjectFloatMap<Item>()

    /** When the core can pay for the player's whole build queue, or null when it already can (or there is no queue). */
    fun queueForecast(): String? {
        if (!Core.settings.getBool("queueforecast") || player.dead() || state.rules.infiniteResources || player.team().rules().infiniteResources) return null
        val plans = player.unit().plans ?: return null
        val core = player.team().core() ?: return null
        if (plans.isEmpty) return null
        needed.clear()
        for (plan in plans) {
            if (plan.breaking) continue
            val progress = (plan.build() as? mindustry.world.blocks.ConstructBlock.ConstructBuild)?.progress ?: 0f
            for (stack in plan.block.requirements) needed.increment(stack.item, 0f, stack.amount * state.rules.buildCostMultiplier * (1f - progress))
        }
        var worst: Item? = null
        var worstTime = 0f
        var worstMissing = 0
        for (entry in needed) {
            val missing = ceil(entry.value - 0.01f).toInt() - core.items[entry.key]
            if (missing <= 0) continue
            val rate = if (available() >= FORECAST_MIN_SECONDS) rate(entry.key, FORECAST_SECONDS) else 0f
            val time = if (rate > 0f) missing / rate * 60f else Float.POSITIVE_INFINITY
            if (worst == null || time > worstTime || (time == worstTime && missing > worstMissing)) { worst = entry.key; worstTime = time; worstMissing = missing }
        }
        val item = worst ?: return null
        val name = (if (item.hasEmoji()) item.emoji() + " " else "") + item.localizedName
        return if (worstTime.isInfinite()) Core.bundle.format("client.queueforecast.never", worstMissing, name)
        else Core.bundle.format("client.queueforecast.time", clock(worstTime), worstMissing, name)
    }

    /** Seconds of history currently available. */
    fun available() = max(count - 1, 0)

    /** Net change per minute of [item] over the last [seconds] seconds, or 0 without enough history. */
    fun rate(item: Item, seconds: Int): Float {
        val span = min(seconds, available())
        if (span <= 0) return 0f
        val latest = samples[(head - 1 + CAPACITY) % CAPACITY]
        val oldest = samples[(head - 1 - span + CAPACITY * 2) % CAPACITY]
        if (item.id >= latest.size) return 0f
        return (latest[item.id.toInt()] - oldest[item.id.toInt()]) * 60f / span
    }

    /** Net change per minute for each item over the last [seconds] seconds (clamped to the available history), sorted by magnitude, zero rates omitted. */
    fun rates(seconds: Int): Seq<Pair<Item, Float>> {
        val out = Seq<Pair<Item, Float>>()
        val span = min(seconds, available())
        if (span <= 0) return out
        val latest = samples[(head - 1 + CAPACITY) % CAPACITY]
        val oldest = samples[(head - 1 - span + CAPACITY * 2) % CAPACITY]
        val items = content.items()
        for (i in 0 until min(items.size, latest.size)) {
            val diff = latest[i] - oldest[i]
            if (diff != 0) out.add(items[i] to diff * 60f / span)
        }
        out.sort { a, b -> abs(b.second).compareTo(abs(a.second)) }
        return out
    }
}
