package mindustry.client.utils

import arc.util.*

/** Lets something happen at most once every [ms] milliseconds. */
class Cooldown(private val ms: Long) {
    private var last = 0L

    /** @return whether it may happen now; if so, the wait starts over. Check this last, after all other conditions. */
    @JvmOverloads
    fun ready(now: Long = Time.millis()): Boolean {
        if (now - last <= ms) return false
        last = now
        return true
    }
}
