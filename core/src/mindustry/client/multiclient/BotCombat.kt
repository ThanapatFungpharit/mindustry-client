package mindustry.client.multiclient

import arc.struct.*
import mindustry.gen.*
import mindustry.gen.Unit
import mindustry.type.*

/** Which fights a bot is of use in, and how many bots a fight needs. */
object BotCombat {
    /** Below this fraction of its health, a bot goes to get repaired, or stops closing in on its target if it can't be. */
    const val RETREAT_HEALTH = 0.35f
    /** A bot being repaired goes back to work at this fraction of its health. */
    const val RECOVERED_HEALTH = 0.9f
    /** Seconds in which the defenders together should be able to bring down every enemy. */
    private const val DEFEND_TIME = 8f

    /** Whether weapons of a [type] unit can hit [target] at all. An unknown target counts as one they can. */
    fun canHit(type: UnitType, target: Teamc?): Boolean = when (target) {
        null -> true
        is Unit -> target.checkTarget(type.targetAir, type.targetGround)
        else -> type.targetGround
    }

    /** Whether a [type] bot is of any use in what the main player is shooting at: repairing takes healing weapons. */
    fun canJoin(type: UnitType): Boolean =
        if (LeaderIntel.healTarget != null) type.canHeal else canHit(type, LeaderIntel.target)

    /** Health and shield of [e] that have to be shot down. */
    fun toughness(e: Teamc) = Math.max(((e as? Healthc)?.health() ?: 100f) + ((e as? Shieldc)?.shield() ?: 0f), 1f)

    fun dps(type: UnitType) = Math.max(type.estimateDps(), 1f)

    /** How many of [types], in order, it takes to defend against [enemies]; the others can go on with their work. */
    fun defenders(types: Seq<UnitType>, enemies: Seq<Teamc>): Int {
        if (enemies.isEmpty) return 0
        var missing = 0f
        for (e in enemies) missing += toughness(e) / DEFEND_TIME
        var count = 0
        while (count < types.size && missing > 0f) missing -= dps(types.get(count++))
        return count
    }
}
