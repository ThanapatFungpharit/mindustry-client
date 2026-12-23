package mindustry.client.multiclient

import arc.util.*
import mindustry.Vars.*
import mindustry.gen.*
import mindustry.logic.*
import mindustry.world.meta.*

/** Sends badly hurt bots to a repair point, and back to work once they're repaired. */
object BotRepair {
    /** Repair points farther than this aren't worth the trip. */
    private const val MAX_DISTANCE = 100f * tilesize
    /** After a repair point didn't help (no power, busy with other units), carry on for this long before trying again. */
    private const val RETRY_MS = 30_000L

    /** How close to [site] a bot has to be to get repaired, with some margin. */
    fun range(site: Building) = ((site as? Ranged)?.range() ?: 0f) * 0.6f

    /** Decides whether [bot] should be at a repair point ([BotPlayer.repairAt]). Called on every re-plan. */
    fun update(bot: BotPlayer) {
        val s = bot.shadow ?: return
        val health = s.health / s.maxHealth
        val threats = BotThreats.get(s.type)
        fun usable(b: Building) = b.isValid && b.team === s.team && BotThreats.at(threats, b.x, b.y) == null

        bot.repairAt?.let { site ->
            if (health >= BotCombat.RECOVERED_HEALTH || !usable(site)) bot.repairAt = null
            else if (!s.within(site, range(site) + tilesize)) bot.repairWatch.reset() // Still on its way
            else if (bot.repairWatch.stalled(s.health.toDouble(), Time.millis())) {
                bot.repairAt = null
                bot.repairRetryAt = Time.millis() + RETRY_MS
            }
        }
        if (bot.repairAt != null || health >= BotCombat.RETREAT_HEALTH || Time.millis() < bot.repairRetryAt) return
        bot.repairWatch.reset()
        bot.repairAt = indexer.getFlagged(s.team, BlockFlag.repair)
            .select { range(it) > 0f && it.within(s, MAX_DISTANCE) && usable(it) }.min { b -> b.dst2(s) }
    }
}
