package mindustry.client.multiclient

import arc.*
import arc.graphics.*
import arc.graphics.g2d.*
import arc.struct.*
import arc.util.*
import mindustry.Vars.*
import mindustry.client.utils.*
import mindustry.game.EventType.*
import mindustry.graphics.*
import mindustry.ui.*

/**
 * Multi-client player simulation: spawns extra players that help the main player Poly-style. On a server they connect as
 * separate clients; in single player they are added to the game directly (see [LocalBotLink]). See [BotPlayer] (one bot), [AssistantAI] (its behaviour) and [BotCoordinator] (task split).
 */
object MultiClient {
    /** AUTO: the bots pick the most useful work themselves. ASSIST: they only copy what the main player does. */
    enum class Mode { AUTO, ASSIST }

    val bots = Seq<BotPlayer>()
    /** Saved between sessions. AUTO, where each bot decides what is most useful, is the default. */
    var mode = Mode.AUTO
        set(value) {
            field = value
            Core.settings.put("multiclient-mode", value.name.lowercase())
        }

    private var ip: String? = null
    private var port = 0
    private val pendingSlots = Queue<Int>()
    private val spawnTimer = Interval()

    /** How long a bot keeps trying to copy a transfer before giving up. */
    private const val ERRAND_MS = 10_000L

    /**
     * Vanilla servers ban an IP that sends more than 10 distinct UUIDs in 3 hours (`uuidChangeLimit`). Every bot is its own UUID
     * from the same IP as the main client, so this caps the bots well under that, leaving room for the main client and a profile switch.
     */
    const val MAX_BOTS = 6

    val maxBots get() = Core.settings.getInt("multiclient-max", 4).coerceIn(1, MAX_BOTS)

    /** Whether [unit] is controlled by one of our helper bots. */
    @JvmStatic
    fun isBot(unit: mindustry.gen.Unit): Boolean {
        val id = unit.player?.id ?: return false
        return bots.contains { it.playerId == id }
    }

    fun init() {
        // Settings saved by older versions may name a mode that no longer exists (follow, build...): those fall back to AUTO
        mode = Mode.entries.find { it.name.equals(Core.settings.getString("multiclient-mode", "auto"), true) } ?: Mode.AUTO
        Events.on(ClientServerConnectEvent::class.java) {
            removeAll("main client changed server")
            ip = it.ip
            port = it.port
        }
        // Hosting a local game: the bots join our own server over loopback
        Events.on(HostEvent::class.java) {
            removeAll("main client changed server")
            ip = "127.0.0.1"
            port = Core.settings.getInt("port", mindustry.Vars.port)
        }
        // AssistPath behaviour: when the main player deposits into or takes from a building, the bots helping them do the
        // same, walking over first if it's out of their reach. Miners in MINE mode are busy with their own trips.
        // Not for the main player's auto transfer: the server reports those back too, but the bots run their own, planned
        // together with it (copying it would only send them to buildings it has just filled)
        Events.on(DepositEvent::class.java) { e ->
            if (e.player == player && e.tile != null && !AutoTransfer.isOwnEcho(e.tile, true)) bots.each {
                if (it.active && it.task != BotTask.MINE && it.task != BotTask.ZONE) it.errand = Errand(e.tile, null, Time.millis() + ERRAND_MS)
            }
        }
        Events.on(WithdrawEvent::class.java) { e ->
            if (e.player == player && e.tile != null && e.item != null && !AutoTransfer.isOwnEcho(e.tile, false)) bots.each {
                if (it.active && it.task != BotTask.MINE && it.task != BotTask.ZONE) it.errand = Errand(e.tile, e.item, Time.millis() + ERRAND_MS)
            }
        }
        BotZones.init()
        // Loading another world clears the local bots' players: add them again in the new one
        Events.on(ResetEvent::class.java) {
            if (bots.contains { it.connection is LocalBotLink }) dropForRejoin()
        }
        // Client.update only runs in game, so catch the main client leaving here
        Events.run(Trigger.update) {
            if ((bots.any() || !pendingSlots.isEmpty) && !inGame()) removeAll("main client left the server")
            // A map change makes the main client load the new world again (worldDataBegin), which drops the bots' server sessions
            else if (bots.any() && netClient.isConnecting()) dropForRejoin()
        }
    }

    /** Whether the main player is on a server they joined, hosting one (not a headless one), or playing single player. */
    private fun inGame() = net.client() || (!headless && (net.server() || state.isGame))

    /** Whether the main client is in game. The bots copy its world and need the server to have added their players to it. */
    private fun mainReady() = inGame() && state.isPlaying && !netClient.isConnecting()

    /**
     * Closes every bot connection but keeps their slots queued, so they reconnect once the main client is back in game.
     * Closing the sessions also frees their identities on the server, so the reconnect isn't refused as already connected.
     */
    private fun dropForRejoin() {
        while (bots.any()) bots.peek().let { pendingSlots.addLast(it.identity.slot); it.remove("main client is reloading"); bots.remove(it, true) }
        BotCoordinator.clear()
        UnitSwitcher.clear()
    }

    /** Queues [count] bots. They connect one per second, so the server isn't hit with simultaneous joins. @return an error, or null */
    fun spawn(count: Int): String? {
        if (!inGame() || (net.active() && ip == null)) return Core.bundle.get("client.multiclient.notconnected")
        var queued = 0
        var slot = 0
        while (queued < count && bots.size + pendingSlots.size < maxBots) {
            if (bots.contains { it.identity.slot == slot } || pendingSlots.contains(slot)) { slot++; continue }
            pendingSlots.addLast(slot++)
            queued++
        }
        return if (queued < count) Core.bundle.format("client.multiclient.limit", maxBots) else null
    }

    fun remove(count: Int) {
        var left = count
        while (left > 0 && !pendingSlots.isEmpty) { pendingSlots.removeLast(); left-- }
        repeat(Math.min(left, bots.size)) { bots.peek().let { it.remove(); bots.remove(it, true) } }
    }

    fun removeAll(reason: String = "removed") {
        pendingSlots.clear()
        while (bots.any()) bots.peek().let { it.remove(reason); bots.remove(it, true) }
        BotCoordinator.clear()
        UnitSwitcher.clear()
    }

    fun update() {
        val host = ip
        if (!pendingSlots.isEmpty && (!net.active() || host != null) && mainReady() && spawnTimer.get(60f)) {
            val identity = BotIdentityStore.get(pendingSlots.removeFirst())
            val bot = BotPlayer(identity, if (net.active()) BotConnection(identity, host!!, port) else LocalBotLink(identity))
            bot.connection.onClose = { reason ->
                bots.remove(bot, true)
                reindex()
                player.sendMessage(Core.bundle.format("client.multiclient.left", bot.identity.name, reason))
            }
            bots.add(bot)
            reindex()
            bot.connection.connect()
        }
        if (bots.isEmpty) return
        LeaderIntel.update()
        BotCoordinator.update(bots)
        UnitSwitcher.update(bots)
        bots.each { it.update() }
    }

    private fun reindex() = bots.each { it.index = bots.indexOf(it, true) }

    fun describe(): String = if (bots.isEmpty) Core.bundle.get("client.multiclient.none") else bots.toString("\n") {
        val s = it.shadow
        "[accent]${it.identity.name}[]: ${it.connection.state.name.lowercase()}" +
            (if (s != null) ", ${it.task.name.lowercase()}, ${s.type.localizedName}, ${it.assigned.size} plans" else "")
    }

    fun draw() {
        BotZones.draw()
        if (bots.isEmpty || !Core.settings.getBool("multiclient-debug")) return
        Draw.z(Layer.overlayUI)
        for (bot in bots) {
            val s = bot.shadow ?: continue
            Lines.stroke(1f, Pal.accent)
            Lines.circle(s.x, s.y, s.hitSize)
            bot.assigned.each { Lines.line(s.x, s.y, it.drawx(), it.drawy()) }
            bot.target?.let { Draw.color(Color.scarlet); Lines.line(s.x, s.y, it.x, it.y) }
            bot.ore?.takeIf { bot.task == BotTask.MINE }?.let { Draw.color(Color.sky); Lines.line(s.x, s.y, it.worldx(), it.worldy()) }
            Fonts.outline.draw("${bot.identity.name} (${bot.task.name.lowercase()})", s.x, s.y + s.hitSize + 6f, Color.white, 0.25f, false, Align.center)
        }
        Draw.reset()
    }
}
