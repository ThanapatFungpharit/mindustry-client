package mindustry.client.multiclient

import arc.math.geom.*
import arc.struct.*
import mindustry.Vars.*
import mindustry.client.utils.*
import mindustry.entities.*
import mindustry.game.*
import mindustry.gen.*
import mindustry.world.blocks.defense.turrets.BaseTurret.*

/** Which enemies the bots defend the main player from, and which bot shoots which of them. */
object BotTargets {
    private const val THREAT_RANGE = 15f * tilesize

    /** The threats of the last [find], empty when there are none to defend against. */
    val enemies = Seq<Teamc>()
    private val tmpBuilds = Seq<Building>()
    private val tmpPos = Vec2()

    fun clear() {
        enemies.clear()
    }

    /**
     * Finds the [enemies] near the main player that can hurt them, the one the main player aims at first: armed units close enough to reach them soon, and turrets whose range covers them.
     */
    fun find(team: Team) {
        enemies.clear()
        val leader = player.unit()
        if (leader == null || leader.dead) return
        // Prefer whatever the main player is shooting at
        val focus = if (player.shooting) tmpPos.set(player.mouseX, player.mouseY) else tmpPos.set(leader.x, leader.y)
        Units.nearbyEnemies(team, leader.x - THREAT_RANGE, leader.y - THREAT_RANGE, THREAT_RANGE * 2f, THREAT_RANGE * 2f) {
            if (!it.isValid || !it.targetable(team) || it.inFogTo(team)) return@nearbyEnemies
            if (!it.canShoot() || !it.within(leader, Math.max(it.range(), tilesize * 4f) + BotCoordinator.LEASH / 2f)) return@nearbyEnemies
            enemies.add(it)
        }
        // Turrets shooting at the main player, within reach of the bots
        val air = leader.isFlying
        eachEnemyTeam(team) { data ->
            tmpBuilds.clear()
            data.turretTree?.intersect(leader.x - BotCoordinator.LEASH, leader.y - BotCoordinator.LEASH, BotCoordinator.LEASH * 2f, BotCoordinator.LEASH * 2f, tmpBuilds)
            for (b in tmpBuilds) {
                if (b is BaseTurretBuild && b.canHit(air) && !b.inFogTo(team) && b.within(leader, b.range() + leader.hitSize)) enemies.add(b)
            }
        }
        // Closest to the focus first
        enemies.sort { e -> e.dst2(focus) }
        if (enemies.size > 6) enemies.truncate(6)
    }

    /**
     * Spread the fighters over the enemies: each takes the enemy that costs it the least, counting the distance and how much
     * firepower is already on that enemy, so the bots don't all shoot one target that one of them could kill alone. A bot
     * keeps its target while that one isn't already covered by enough firepower, so it doesn't flick between enemies.
     * Bots only get enemies their weapons can hit.
     */
    fun split(fighters: Seq<BotPlayer>) {
        // Seconds of fire each enemy should take to go down: more firepower on it than that is wasted
        val killTime = 3f
        val fire = ObjectFloatMap<Teamc>()
        fun need(e: Teamc) = BotCombat.toughness(e) / killTime
        fun dps(b: BotPlayer) = b.shadow?.type?.let(BotCombat::dps) ?: 1f
        val open = Seq<BotPlayer>()
        for (bot in fighters) {
            val current = bot.target
            if (current != null && enemies.contains(current, true) && BotCombat.canHit(bot.shadow!!.type, current) && fire.get(current, 0f) < need(current)) {
                fire.increment(current, 0f, dps(bot))
            } else open.add(bot)
        }
        for (bot in open) {
            val s = bot.shadow ?: continue
            var best: Teamc? = null
            var bestCost = Float.MAX_VALUE
            for (e in enemies) {
                if (!BotCombat.canHit(s.type, e)) continue
                val covered = fire.get(e, 0f) / need(e)
                val cost = s.dst(e) / Math.max(s.range(), tilesize.toFloat()) + covered * 2f
                if (cost < bestCost) { bestCost = cost; best = e }
            }
            bot.target = best
            best?.let { fire.increment(it, 0f, dps(bot)) }
        }
    }
}
