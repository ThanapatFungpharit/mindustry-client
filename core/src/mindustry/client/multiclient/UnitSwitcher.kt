package mindustry.client.multiclient

import arc.*
import arc.struct.*
import arc.util.*
import mindustry.Vars.*
import mindustry.gen.*
import mindustry.gen.Unit
import mindustry.net.*
import mindustry.type.*

/**
 * Lets bots take control of other units, the way a player does: it sends the same unit control request, and the server
 * applies the same rules (possession must be allowed, and the unit must be an AI unit of the bot's team that players can
 * control). [BotPlayer] notices the new unit through the main client's copy of the world and drives it from then on.
 */
object UnitSwitcher {
    sealed interface Choice {
        /** Keep whatever unit the bot has. */
        data object Keep : Choice
        /** Go back to a core unit. */
        data object Core : Choice
        /** Use the same unit type as the main player. */
        data object Copy : Choice
        data class Type(val type: UnitType) : Choice
    }

    var choice: Choice = Choice.Keep
        set(value) {
            field = value
            refused.clear()
            attempts.clear()
            requestedAt.clear()
        }

    private const val RETRY_MS = 3000L
    /** Requests a bot sends without its unit changing before it stops asking: the server is refusing them. */
    private const val MAX_ATTEMPTS = 3
    private val timer = Interval()
    private val claimed = IntSet()
    /** Bot slot -> when it last sent a request, so it doesn't resend while the server is still answering. */
    private val requestedAt = IntMap<Long>()
    /** Bot slot -> requests sent since its unit last matched the choice. */
    private val attempts = IntIntMap()
    /** Bots already reported as refused, so the message shows once. */
    private val refused = IntSet()

    fun update(bots: Seq<BotPlayer>) {
        if (choice == Choice.Keep || !timer.get(30f)) return
        val leader = player.unit()?.takeIf { !it.dead }
        claimed.clear()
        for (bot in bots) {
            val s = bot.shadow ?: continue
            val real = bot.player?.unit() ?: continue
            if (Time.timeSinceMillis(requestedAt.get(bot.identity.slot, 0L)) < RETRY_MS) continue

            val wanted: UnitType? = when (val c = choice) {
                Choice.Keep -> return
                Choice.Core -> null
                // A main player in a core unit means the bots should be in core units too
                Choice.Copy -> if (leader == null) continue else if (leader.spawnedByCore) null else leader.type
                is Choice.Type -> c.type
            }

            val done = if (wanted == null) real.spawnedByCore else s.type == wanted
            if (done) {
                attempts.remove(bot.identity.slot)
                continue
            }
            if (attempts.get(bot.identity.slot) >= MAX_ATTEMPTS) {
                // The last request has had its time to work too: the server is refusing them
                if (refused.add(bot.identity.slot)) player.sendMessage(Core.bundle.format("client.multiclient.unit.refused", bot.identity.name))
                continue
            }
            if (wanted == null) {
                request(bot, UnitClearCallPacket())
                continue
            }
            if (!state.rules.possessionAllowed) continue
            val unit = findFree(wanted, leader ?: s) ?: continue
            claimed.add(unit.id)
            request(bot, UnitControlCallPacket().apply { this.unit = unit })
        }
    }

    private fun request(bot: BotPlayer, packet: Packet) {
        val slot = bot.identity.slot
        requestedAt.put(slot, Time.millis())
        attempts.increment(slot)
        bot.connection.send(packet, true)
    }

    /** The free unit of [type] nearest [near]: one the server lets a player take, that no player or other bot has. */
    fun findFree(type: UnitType, near: Posc): Unit? {
        val units = player.team().data().unitCache(type) ?: return null
        var best: Unit? = null
        var bestDst = Float.MAX_VALUE
        for (u in units) {
            if (u.dead || !u.isAI || !u.playerControllable() || claimed.contains(u.id)) continue
            val dst = u.dst2(near)
            if (dst < bestDst) { best = u; bestDst = dst }
        }
        return best
    }

    /** How many units of [type] the bots could take right now. */
    fun available(type: UnitType): Int = player.team().data().unitCache(type)?.count { !it.dead && it.isAI && it.playerControllable() } ?: 0

    /** Find a unit type by its internal or displayed name, ignoring case and colors. */
    fun parseType(name: String): UnitType? = content.units().find {
        it.name.equals(name, true) || Strings.stripColors(it.localizedName).equals(name, true)
    }

    fun clear() {
        refused.clear()
        attempts.clear()
        requestedAt.clear()
        claimed.clear()
    }

    fun describe(): String = when (val c = choice) {
        Choice.Keep -> Core.bundle.get("client.multiclient.unit.keep")
        Choice.Core -> Core.bundle.get("client.multiclient.unit.core")
        Choice.Copy -> Core.bundle.get("client.multiclient.unit.copy")
        is Choice.Type -> Core.bundle.format("client.multiclient.unit.type", c.type.localizedName, available(c.type))
    }
}
