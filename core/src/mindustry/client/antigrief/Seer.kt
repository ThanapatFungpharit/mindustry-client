package mindustry.client.antigrief

import arc.*
import arc.struct.*
import arc.util.*
import mindustry.*
import mindustry.client.utils.*
import mindustry.game.*
import mindustry.gen.*
import mindustry.world.*
import mindustry.world.blocks.logic.*
import java.io.*
import java.time.*
import java.util.zip.*

// Client side moderation and player tracking
object Seer {
    val players = Seq<PlayerData>()
    val timer = Interval()

    /** A player's votekick isn't called again for this long. */
    private const val KICK_COOLDOWN_MS = 5 * 60_000L
    private const val WARN_COOLDOWN_MS = 30_000L
    /** The same action on the same tile within this time extends its timeline entry instead of adding one. */
    private const val MERGE_MS = 10_000L
    private const val MAX_EVENTS = 300

    fun init() {
        Events.on(EventType.ConfigEvent::class.java) {
            if (it.player != null && it.player != Vars.player && it.tile?.tile != null) blockConfig(it.player, it.tile.tile, it.value)
        }
    }

    fun registerPlayer(player: Player) {
        val data = player.getData()
        if (data == null) players.add(PlayerData(player, Instant.now()))
        else {
            data.id = player.id
            data.lastInstance = player
        }
    }

    fun update() {
        // per 30 seconds * 60 frames
        val interval = Core.settings.getInt("seer-scoredecayinterval") // 0 never decays
        if (Core.settings.getBool("seer-scoring") && interval > 0 && timer[interval * 1800f]) {
            decayScores()
        }
    }

    private fun decayScores() {
        players.each {
            if (!Groups.player.contains { p -> p.id == it.id}) return@each // Do not score decay players who've left
            it.score = (it.score - Core.settings.getInt("seer-scoredecay")).coerceAtLeast(0f)
        }
    }

    private fun Player.getData(): PlayerData? {
        return players.find { it.id == id || it.lastInstance == this }
    }

    /** The player's data, starting to track them if needed. */
    private fun track(player: Player): PlayerData = player.getData() ?: PlayerData(player, Instant.now()).also { players.add(it) }

    /** Adds [points] to the player's score for [action] (a `client.seer.action.*` bundle key) at [x], [y], and puts it on their timeline. */
    fun record(player: Player, action: String, points: Float, x: Int, y: Int) {
        if (!Core.settings.getBool("seer-enabled")) return
        val data = track(player)
        data.add(Event(Instant.now(), action, points, x, y))
        data.score += points
        warnIfNeeded(data, player)
    }

    private fun warnIfNeeded(data: PlayerData, player: Player) {
        val warn = Core.settings.getInt("seer-warnthreshold")
        if (Core.settings.getBool("seer-warnings") && data.score >= warn && data.warnings.ready()) {
            Vars.player.sendMessage(Core.bundle.format("client.seer.warning", player.coloredName(), Strings.autoFixed(data.score, 1)))
        }
        if (Core.settings.getBool("seer-autokick") && data.score >= Core.settings.getInt("seer-autokickthreshold") && data.kicks.ready()) {
            Call.sendChatMessage("/votekick #${player.id}")
        }
    }

    fun thoriumReactor(player: Player?, distance: Float) {
        if (player == null || !Core.settings.getBool("seer-enabled")) return
        // Called for every step of the construction: score the reactor once, not its progress
        val data = track(player)
        if (Time.timeSinceMillis(data.lastReactor) < MERGE_MS) { data.lastReactor = Time.millis(); return }
        data.lastReactor = Time.millis()
        val plan = player.unit()?.buildPlan()
        record(player, "reactor", Core.settings.getInt("seer-reactorscore") * distance / Core.settings.getInt("seer-reactordistance").coerceAtLeast(1), plan?.x ?: player.tileX(), plan?.y ?: player.tileY())
    }

    fun blockConfig(player: Player, tile: Tile, config: Any?) {
        if (!Core.settings.getBool("seer-enabled")) return
        val points = Core.settings.getInt("seer-configscore") * tile.dst(player) / (Core.settings.getInt("seer-configdistance").coerceAtLeast(1) * 5f) // 5f per config score
        record(player, "config", points, tile.x.toInt(), tile.y.toInt())
        if (tile.block() is LogicBlock && config != null) handleLogicConfig(player, tile, config)
    }

    private fun handleLogicConfig(player: Player, tile: Tile, config: Any) {
        // Code taken from LogicBlock
        if (config is ByteArray) {
            try {
                DataInputStream(InflaterInputStream(ByteArrayInputStream(config))).use { stream ->
                    val version = stream.read()
                    val bytelen = stream.readInt()
                    if (bytelen > LogicBlock.maxByteLen) throw IOException("Malformed logic data! Length: $bytelen")
                    val bytes = ByteArray(bytelen)
                    stream.readFully(bytes)
                    val total = stream.readInt()
                    if (version == 0) {
                        //old version just had links, ignore those
                        for (i in 0 until total) stream.readInt()
                    } else if (total >= Core.settings.getInt("seer-proclinkthreshold")) procLinkSpam(player, tile)
                }
            } catch (_: Exception) {} // Do nothing about it if its malformed data
        } else if (config is Int) {
            if (!(tile.block() as LogicBlock).accessible()) return // Ignore if world proc
            val entity = tile.build as LogicBlock.LogicBuild // For simplicity sake
            if (entity.links.size + 1 >= Core.settings.getInt("seer-proclinkthreshold")) procLinkSpam(player, tile)
        }
    }

    private fun procLinkSpam(player: Player, tile: Tile) = record(player, "proclinks", Core.settings.getInt("seer-proclinkscore").toFloat(), tile.x.toInt(), tile.y.toInt())

    /** Something a player did that counted toward their score, [count] times in a row. */
    class Event(var time: Instant, val action: String, var points: Float, val x: Int, val y: Int) {
        var count = 1
        fun describe(): String = Core.bundle.get("client.seer.action.$action") + if (count > 1) " x$count" else ""
    }

    class PlayerData(
        var id: Int,
        var lastInstance: Player,
        val firstJoined: Instant
    ) {
        var score: Float = 0f
        /** What they did, oldest first */
        val events = Seq<Event>()
        internal val warnings = Cooldown(WARN_COOLDOWN_MS)
        internal val kicks = Cooldown(KICK_COOLDOWN_MS)
        internal var lastReactor = 0L

        fun add(event: Event) {
            val last = if (events.isEmpty) null else events.peek()
            if (last != null && last.action == event.action && last.x == event.x && last.y == event.y && Duration.between(last.time, event.time).toMillis() < MERGE_MS) {
                last.time = event.time
                last.points += event.points
                last.count++
                return
            }
            if (events.size >= MAX_EVENTS) events.remove(0)
            events.add(event)
        }

        constructor(instance: Player, timestamp: Instant): this(instance.id, instance, timestamp)
    }
}
