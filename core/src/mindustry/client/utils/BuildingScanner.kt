package mindustry.client.utils

import arc.*
import arc.math.*
import arc.struct.*
import arc.util.*
import mindustry.Vars.*
import mindustry.game.*
import mindustry.game.EventType.*
import mindustry.gen.*

/** Something that regularly looks at every building of the player's team. Results should only be replaced in [finish], as a pass takes many frames. */
interface BuildingScan {
    /** Runs during every n-th pass of the scanner. */
    val every: Int get() = 1
    fun enabled(): Boolean
    /** Called before the first [visit] of a pass. A pass may be dropped before it finishes. */
    fun begin()
    fun visit(b: Building)
    fun finish()
    /** Drops all results: the scan was disabled, or the world or team changed. */
    fun clear()
}

/** Runs [scans] over a team's buildings in one shared pass, a few buildings per frame, so that large bases don't cause lag spikes. */
class BuildingScanner(private vararg val scans: BuildingScan) {
    companion object {
        /** Ticks one pass over all buildings takes. */
        const val PASS_TIME = 30f
        private val main = BuildingScanner(OverloadAlarm, StarvationFinder, AmmoOverlay)

        fun init() = Events.on(WorldLoadEvent::class.java) { main.reset() }

        fun update() = main.update(if (state.isGame && player != null) player.team() else null, Time.delta)
    }

    /** The team's buildings when the pass started: the team's own list is reordered whenever a building is removed */
    private val buildings = Seq<Building>(false)
    private val running = Seq<BuildingScan>()
    private var team: Team? = null
    private var scanning = false
    private var index = 0
    private var elapsed = 0f
    private var pass = 0

    fun reset() {
        stop()
        pass = 0
        for (scan in scans) scan.clear()
    }

    private fun stop() {
        scanning = false
        running.clear()
        buildings.clear()
    }

    /** Advances by [delta] ticks. [current] is the team to scan, null when there is none. */
    fun update(current: Team?, delta: Float) {
        if (current !== team) {
            reset()
            team = current
        }
        if (current == null) return
        for (scan in scans) if (!scan.enabled()) {
            running.remove(scan, true)
            scan.clear()
        }
        if (!scanning) start(current)

        elapsed += delta
        val end = Mathf.clamp(Mathf.ceil(buildings.size * (elapsed / PASS_TIME)), index, buildings.size)
        while (index < end) {
            val b = buildings[index++]
            if (!b.isValid || b.team !== current) continue // Removed since the pass started
            for (i in 0 until running.size) running[i].visit(b)
        }
        if (elapsed < PASS_TIME) return
        for (i in 0 until running.size) running[i].finish()
        stop()
    }

    private fun start(current: Team) {
        scanning = true
        index = 0
        elapsed = 0f
        buildings.addAll(current.data().buildings)
        for (scan in scans) if (scan.enabled() && pass % scan.every == 0) {
            running.add(scan)
            scan.begin()
        }
        pass++
    }
}
