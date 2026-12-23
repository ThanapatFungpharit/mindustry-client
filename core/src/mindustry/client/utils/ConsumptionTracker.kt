package mindustry.client.utils

import arc.math.*
import arc.struct.*
import arc.util.*
import mindustry.Vars.*
import mindustry.gen.*
import kotlin.math.*

/** Estimates how fast buildings use up their items, by sampling their stock over time. Stock is kept per slot: an item id, or [wholeStock]. */
class ConsumptionTracker {
    private companion object {
        private const val RATE_SMOOTHING = 0.3F
        private const val MIN_SAMPLES: Byte = 3
        /** Minimum ticks between consumption samples, scans are more frequent than this */
        private const val MIN_SAMPLE_TICKS = 60F
        /** Ticks before consumption data of buildings that haven't been seen is dropped */
        private const val TRACKER_TTL = 60F * 60F
    }

    /** Observed item levels of a building over time, used to estimate how fast it consumes each item. */
    private class Tracker(val build: Building, slots: Int) {
        val last = IntArray(slots) { -1 }
        val lastTime = FloatArray(slots)
        /** Smoothed net consumption in items per tick, negative when something else (e.g. conveyors) is feeding it faster than it consumes */
        val rate = FloatArray(slots)
        val samples = ByteArray(slots)
        var seen = 0F

        fun estimate(slot: Int, fallback: Float): Float {
            val rate = if (samples[slot] >= MIN_SAMPLES) rate[slot] else fallback
            return if (rate.isNaN()) 0F else max(rate, 0F)
        }
    }
    private val trackers = IntMap<Tracker>()
    private val staleTrackers = IntSeq()
    private var lastPrune = 0F

    /** Slot for the whole stock of a building (turret ammo, total fuel of filter consumers) */
    val wholeStock get() = content.items().size

    /**
     * Samples the [current] stock of [slot] in [build] and returns its estimated net consumption in items per tick.
     * Observed consumption is preferred as it accounts for other inputs like conveyors, until enough samples exist the [fallback] estimate is used.
     */
    fun rate(build: Building, slot: Int, current: Int, fallback: Float): Float {
        var t = trackers.get(build.pos())
        if (t == null || t.build !== build) { // New building or a different one was built here
            t = Tracker(build, wholeStock + 1)
            trackers.put(build.pos(), t)
        }
        t.seen = Time.time
        val last = t.last[slot]
        if (last >= 0 && Time.time - t.lastTime[slot] in 0F..<MIN_SAMPLE_TICKS) return t.estimate(slot, fallback) // Too soon for a meaningful sample, keep the current estimate
        if (last >= 0) {
            val dt = Time.time - t.lastTime[slot]
            if (dt > 0F) {
                val observed = (last - current) / dt
                t.rate[slot] = if (t.samples[slot] == 0.toByte()) observed else Mathf.lerp(t.rate[slot], observed, RATE_SMOOTHING)
                if (t.samples[slot] < Byte.MAX_VALUE) t.samples[slot]++
            }
        }
        t.last[slot] = current
        t.lastTime[slot] = Time.time

        return t.estimate(slot, fallback)
    }

    /** Call after adding to the stock of [slot]: that would look like negative consumption, so this restarts the baseline for the next sample. */
    fun forget(build: Building, slot: Int) {
        val t = trackers.get(build.pos()) ?: return
        if (t.build !== build) return
        t.last[slot] = -1
        t.last[wholeStock] = -1
    }

    /** Drops buildings that are gone or haven't been sampled for a while. */
    fun prune() {
        if (Time.time - lastPrune < TRACKER_TTL || Time.time < lastPrune) {
            if (Time.time < lastPrune) lastPrune = Time.time // Time was reset
            return
        }
        lastPrune = Time.time
        staleTrackers.clear()
        for (e in trackers) {
            if (Time.time - e.value.seen > TRACKER_TTL || !e.value.build.isValid) staleTrackers.add(e.key)
        }
        for (i in 0 until staleTrackers.size) trackers.remove(staleTrackers[i])
    }
}
