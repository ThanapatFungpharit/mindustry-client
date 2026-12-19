package mindustry.client.antigrief

import arc.*
import arc.math.geom.*
import arc.struct.*
import arc.util.*
import mindustry.Vars.*
import mindustry.client.*
import mindustry.client.multiclient.*
import mindustry.client.ui.*
import mindustry.client.utils.*
import mindustry.game.EventType.*
import mindustry.gen.*
import mindustry.ui.*
import mindustry.world.*
import mindustry.world.blocks.power.*

/**
 * Notices teammates who deconstruct others' buildings, cut power links or change configs at a rate nobody builds at, and
 * offers to undo it right from the alert.
 */
object GriefAlerts {
    enum class Kind(val setting: String, val default: Int) {
        BREAK("griefalerts-break", 25), POWER("griefalerts-power", 8), CONFIG("griefalerts-config", 25)
    }

    const val WINDOW_MS = 10_000L
    private const val COOLDOWN_MS = 30_000L
    private const val TOAST_SECONDS = 12f

    /** Counts what happened within the last [window] ms. */
    class SlidingCount(private val window: Long) {
        private val times = LongSeq()
        private val amounts = IntSeq()
        private var sum = 0

        /** Adds [amount] at [now]. @return the total within the window */
        fun add(now: Long, amount: Int): Int {
            times.add(now)
            amounts.add(amount)
            sum += amount
            var old = 0
            while (old < times.size && now - times.get(old) > window) sum -= amounts.get(old++)
            if (old > 0) {
                times.removeRange(0, old - 1)
                amounts.removeRange(0, old - 1)
            }
            return sum
        }

        fun clear() { times.clear(); amounts.clear(); sum = 0 }
    }

    private class Activity {
        val counts = Array(Kind.entries.size) { SlidingCount(WINDOW_MS) }
        val alerted = LongArray(Kind.entries.size)
        /** The building configured last: dragging one slider around isn't mass configuring */
        var lastConfig = -1
    }
    private val activity = IntMap<Activity>()

    fun init() {
        Events.on(WorldLoadEvent::class.java) { activity.clear() }
        Events.on(PlayerLeave::class.java) { if (it.player != null) activity.remove(it.player.id) }

        Events.on(BlockBuildBeginEventBefore::class.java) { e ->
            val by = e.unit?.player ?: return@on
            val tile = e.tile ?: return@on
            if (!e.breaking || !suspect(by) || tile.team() !== player.team() || tile.build == null || builtBy(tile) == by.id) return@on
            count(by, Kind.BREAK, 1, tile)
        }
        Events.on(ConfigEvent::class.java) { e ->
            val by = e.player ?: return@on
            val build = e.tile ?: return@on
            if (!suspect(by) || build.team !== player.team()) return@on
            if (build is PowerNode.PowerNodeBuild) {
                val cut = linksCut(build, e.value, e.previous)
                if (cut > 0) count(by, Kind.POWER, cut, build.tile)
            } else {
                val data = of(by)
                if (data.lastConfig == build.pos()) return@on
                data.lastConfig = build.pos()
                count(by, Kind.CONFIG, 1, build.tile)
            }
        }
    }

    private fun of(by: Player) = activity.get(by.id) ?: Activity().also { activity.put(by.id, it) }

    private fun suspect(by: Player) = Core.settings.getBool("griefalerts") && !state.rules.editor && by !== player && !by.admin && by.team() === player.team() &&
        !MultiClient.bots.contains { it.playerId == by.id }

    /** The id of the player who last built on [tile], or -1 if unknown. */
    private fun builtBy(tile: Tile) = TileRecords[tile]?.lastLogs(20)?.lastOrNull { it is TilePlacedLog }?.cause?.playerID ?: -1

    @Suppress("unchecked_cast")
    private fun linksCut(node: PowerNode.PowerNodeBuild, value: Any?, previous: Any?): Int {
        val before = previous as? Array<Point2> ?: return 0
        return when (value) {
            is Int -> Point2.unpack(value).sub(node.tileX(), node.tileY()).let { if (before.contains(it)) 1 else 0 }
            is Array<*> -> before.count { !value.contains(it) }
            else -> 0
        }
    }

    private fun count(by: Player, kind: Kind, amount: Int, tile: Tile) {
        val data = of(by)
        val total = data.counts[kind.ordinal].add(Time.millis(), amount)
        if (total < Core.settings.getInt(kind.setting, kind.default)) return
        data.counts[kind.ordinal].clear()
        if (Time.timeSinceMillis(data.alerted[kind.ordinal]) < COOLDOWN_MS) return
        data.alerted[kind.ordinal] = Time.millis()
        Seer.record(by, "mass" + kind.name.lowercase(), 5f, tile.x.toInt(), tile.y.toInt())
        alert(by, kind, total, tile.x.toInt(), tile.y.toInt())
    }

    private fun alert(by: Player, kind: Kind, total: Int, x: Int, y: Int) {
        val text = Core.bundle.format("client.griefalert." + kind.name.lowercase(), by.coloredName(), total, x, y)
        val id = by.id
        val name = by.plainName()
        ui.chatfrag.addMsg(text).findCoords().addButton(name) { Spectate.spectate(by) }
        Sounds.uiNotify.play(Core.settings.getInt("sfxvol") / 100f)
        Toast(TOAST_SECONDS).apply {
            add(text).style(Styles.outlineLabel).pad(6f).colspan(3).row()
            defaults().size(150f, 44f).pad(4f)
            button("@client.griefalert.undo", Icon.undoSmall) { if (SeerDialog.undoAll(id)) setFadeAfter(0f) }
            button("@client.griefalert.look", Icon.eyeSmall) { SeerDialog.jump(x, y) }
            button("@client.griefalert.copy", Icon.copySmall) { Core.app.clipboardText = id.toString() }
        }
    }
}
