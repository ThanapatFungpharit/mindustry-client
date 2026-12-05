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
