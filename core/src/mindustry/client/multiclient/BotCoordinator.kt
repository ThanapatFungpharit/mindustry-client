package mindustry.client.multiclient

import arc.*
import arc.math.geom.*
import arc.struct.*
import arc.util.*
import mindustry.Vars.*
import mindustry.entities.*
import mindustry.entities.units.*
import mindustry.gen.*
import mindustry.gen.Unit
import mindustry.type.*
import mindustry.world.*
import mindustry.world.blocks.ConstructBlock.*
import mindustry.world.blocks.defense.turrets.BaseTurret.*

/**
 * Decides what each bot does. The bots are helpers: in AUTO mode (the default) they serve the main player first and pick
 * the most useful work themselves ([planAuto]): they shoot where the main player shoots, defend them from nearby threats,
 * help build their plans (and rebuild destroyed blocks), and when all is calm, mine what the core needs most.
 * Build plans go into 8x8 tile cells, and each bot claims a different cell and builds up to [MAX_PLANS] plans from it, so
 * bots don't duplicate work. Building and fighting stay within [LEASH] of the main player. Mining is the exception: bots go
 * anywhere for the ore the core needs most, routing around enemy fire ([MinePlanner], [BotTravel]).
 */
object BotCoordinator {
    /** How far from the main player a bot will go to work. */
    const val LEASH = 20f * tilesize
    private const val CELL = 8
    private const val MAX_PLANS = 20
    private const val REFILL_AT = 4
    private const val THREAT_RANGE = 15f * tilesize

    private val timer = Interval()
    private val pool = IntMap<BuildPlan>()
    private val cells = IntMap<Seq<BuildPlan>>()
    private val claimedCells = IntSet()
    private val enemies = Seq<Teamc>()
    private val tmpBuilds = Seq<Building>()
    private val tmpPos = Vec2()

    fun update(bots: Seq<BotPlayer>) {
        // Re-plan at once when the main player starts or stops shooting or building, not at the next tick of the timer
        if (!timer.get(15f) && !LeaderIntel.changed) return
        // Enemies move and turrets run dry: work out the threats and safe ores again
        BotThreats.refresh()
        MinePlanner.refresh()
        val active = bots.select { it.active }
        if (active.isEmpty) return
        val team = player.team()

        gatherPlans(team)
        val claimed = IntSet()
        for (bot in active) {
            // A claim ends when the plan is done or invalid, or when it leaves the pool (e.g. the main player cancelled it)
            bot.assigned.removeAll { !pool.containsKey(it.key()) || !isActive(it, team) || !claimed.add(it.key()) }
        }

        val mode = MultiClient.mode
        val shooting = LeaderIntel.shooting
        val auto = mode == MultiClient.Mode.AUTO
        // FIGHT picks enemies near the main player; AUTO only picks the ones threatening them
        if (mode == MultiClient.Mode.FIGHT || auto) findEnemies(team, auto) else enemies.clear()
        claimedCells.clear()
        var miners = 0
        var fighterIndex = 0
        // MINE mode always mines; AUTO mines for the core only with bots that have nothing better to do
        val items = if (mode == MultiClient.Mode.MINE || auto) MinePlanner.rankedItems() else Seq()
        val plan = if (auto) planAuto(active, shooting) else null

        for (bot in active) {
            val s = bot.shadow ?: continue
            val autoTask = plan?.get(bot)
            if (autoTask == BotTask.FIGHT) bot.assigned.clear() // Fighters can't build: free their plans for the others
            else if (auto || mode == MultiClient.Mode.BUILD) refill(bot, s, claimed)
            else bot.assigned.clear()

            bot.task = when (mode) {
                MultiClient.Mode.FOLLOW -> BotTask.FOLLOW
                MultiClient.Mode.BUILD -> if (bot.assigned.any()) BotTask.BUILD else BotTask.FOLLOW
                MultiClient.Mode.FIGHT -> if (s.hasWeapons() && (shooting || enemies.any())) BotTask.FIGHT else BotTask.FOLLOW
                MultiClient.Mode.MINE -> if (s.canMine() && items.any()) BotTask.MINE else BotTask.FOLLOW
                MultiClient.Mode.AUTO -> when {
                    autoTask == BotTask.FIGHT -> BotTask.FIGHT
                    bot.assigned.any() -> BotTask.BUILD
                    autoTask == BotTask.MINE && s.canMine() && items.any() -> BotTask.MINE
                    else -> BotTask.FOLLOW // Follows, and copies the main player's mining
                }
            }

            // No target means "shoot where the main player shoots"; otherwise spread the fighters over the enemies,
            // keeping the current target while it's still a threat so the bots don't flick between enemies
            bot.target = if (bot.task == BotTask.FIGHT && !shooting && enemies.any()) {
                val current = bot.target
                if (current != null && enemies.contains(current, true)) current else enemies.get(fighterIndex % enemies.size)
            } else null
            if (bot.task == BotTask.FIGHT) fighterIndex++
            if (bot.task == BotTask.MINE) {
                // Most needed items first, spread over the miners; only items with ore the bot can reach safely
                val choice = items.select { s.canMine(it) && MinePlanner.ore(it, s.type) != null }
                bot.mineItem = if (choice.isEmpty) null else choice.get(miners % choice.size)
                if (bot.mineItem == null) bot.task = BotTask.FOLLOW else miners++
            } else bot.mineItem = null
        }
    }

    /**
     * AUTO mode: decide which bots fight and which may go mining. The bots still serve the main player first:
     * - The main player shoots: every armed bot shoots with them.
     * - Enemies threaten the main player: the strongest armed bots defend, one per enemy, and every armed bot when there
     *   is no building to do. The rest keep building.
     * - Nothing to fight or build, and the main player isn't mining: bots mine what the core needs most. With three or more
     *   bots, the strongest armed one stays as a guard.
     * Bots that get no entry here build their share of the plans, or follow.
     */
    private fun planAuto(active: Seq<BotPlayer>, shooting: Boolean): ObjectMap<BotPlayer, BotTask> {
        val out = ObjectMap<BotPlayer, BotTask>()
        val leader = player.unit()
        if (leader == null || leader.dead) return out
        val armed = active.select { it.shadow?.hasWeapons() == true }.sort { b -> -(b.shadow?.type?.estimateDps() ?: 0f) }
        val work = cells.any()

        val fighters = when {
            shooting -> armed.size
            enemies.isEmpty -> 0
            !work -> armed.size
            else -> Math.min(armed.size, enemies.size)
        }
        for (i in 0 until fighters) out.put(armed.get(i), BotTask.FIGHT)

        // Mine only when the main player is calm, and isn't mining themselves (following bots copy that instead)
        if (!shooting && enemies.isEmpty && leader.mineTile == null) {
            val guard = if (active.size >= 3) armed.firstOpt() else null
            for (bot in active) if (bot !== guard && !out.containsKey(bot)) out.put(bot, BotTask.MINE)
        }
        return out
    }

    private fun BuildPlan.key() = Point2.pack(x, y)

    /** Same validity check as BuilderAI: in-progress construction of this block, or a placement/break that is still valid. */
    fun isActive(plan: BuildPlan, team: mindustry.game.Team): Boolean {
        val tile = plan.tile() ?: return false
        if (!plan.breaking && tile.build is ConstructBuild && (tile.build as ConstructBuild).current == plan.block) return true
        return if (plan.breaking) Build.validBreak(team, plan.x, plan.y) else Build.validPlace(plan.block, team, plan.x, plan.y, plan.rotation)
    }

    private fun gatherPlans(team: mindustry.game.Team) {
        pool.clear()
        cells.clear()
        val unit = player.unit()
        // No main player, no work: the bots wait for them instead of acting on their own
        if (unit == null || unit.dead) return
        // Paused building: the bots pause with the main player, rebuilding included
        if (LeaderIntel.buildPaused) return
        // Helpers work on the main player's queue, whether or not the main player can build themselves
        // Skip the head when the main player is building it already
        for (i in (if (unit.canBuild() && unit.updateBuilding) 1 else 0) until unit.plans.size) {
            val plan = unit.plans.get(i)
            if (plan.within(unit, LEASH)) pool.put(plan.key(), plan)
        }
        if (Core.settings.getBool("multiclient-rebuild", true)) {
            for (b in team.data().plans) {
                val key = Point2.pack(b.x.toInt(), b.y.toInt())
                if (pool.containsKey(key) || !unit.within(b.x * tilesize.toFloat(), b.y * tilesize.toFloat(), LEASH)) continue
                pool.put(key, BuildPlan(b.x.toInt(), b.y.toInt(), b.rotation.toInt(), b.block, b.config))
            }
        }
        for (entry in pool) {
            val plan = entry.value
            if (!isActive(plan, team)) continue
            val cell = Point2.pack(plan.x / CELL, plan.y / CELL)
            (cells.get(cell) ?: Seq<BuildPlan>().also { cells.put(cell, it) }).add(plan)
        }
    }

    private fun refill(bot: BotPlayer, s: Unit, claimed: IntSet) {
        if (!s.canBuild() || bot.assigned.size >= REFILL_AT || cells.isEmpty) return
        // Pick the nearest cell no other bot took this round, preferring the cell of the bot's current work
        var best = -1
        var bestDst = Float.MAX_VALUE
        val anchor = bot.assigned.firstOpt()
        for (entry in cells) {
            if (claimedCells.contains(entry.key) || entry.value.allMatch { claimed.contains(it.key()) }) continue
            val cx = (Point2.x(entry.key) * CELL + CELL / 2f) * tilesize
            val cy = (Point2.y(entry.key) * CELL + CELL / 2f) * tilesize
            var dst = s.dst2(cx, cy)
            if (anchor != null && Point2.pack(anchor.x / CELL, anchor.y / CELL) == entry.key) dst = -1f
            if (dst < bestDst) { bestDst = dst; best = entry.key }
        }
        if (best == -1) return
        claimedCells.add(best)
        val plans = cells.get(best).select { !claimed.contains(it.key()) }.sort { p -> p.dst2(s) }
        for (plan in plans) {
            if (bot.assigned.size >= MAX_PLANS) break
            bot.assigned.add(plan.copy())
            claimed.add(plan.key())
        }
    }

    /**
     * Enemies near the main player, the one they aim at first. With [threatsOnly] (AUTO mode), only the ones that can hurt
     * the main player: armed units close enough to reach them soon, and turrets whose range covers them.
     */
    private fun findEnemies(team: mindustry.game.Team, threatsOnly: Boolean) {
        enemies.clear()
        val leader = player.unit()
        if (leader == null || leader.dead) return
        // Prefer whatever the main player is shooting at
        val focus = if (player.shooting) tmpPos.set(player.mouseX, player.mouseY) else tmpPos.set(leader.x, leader.y)
        Units.nearbyEnemies(team, leader.x - THREAT_RANGE, leader.y - THREAT_RANGE, THREAT_RANGE * 2f, THREAT_RANGE * 2f) {
            if (!it.isValid || !it.targetable(team) || it.inFogTo(team)) return@nearbyEnemies
            if (threatsOnly && (!it.canShoot() || !it.within(leader, Math.max(it.range(), tilesize * 4f) + LEASH / 2f))) return@nearbyEnemies
            enemies.add(it)
        }
        if (threatsOnly) {
            // Turrets shooting at the main player, within reach of the bots
            val air = leader.isFlying
            for (data in state.teams.present) {
                if (data.team === team || data.team === mindustry.game.Team.derelict) continue
                tmpBuilds.clear()
                data.turretTree?.intersect(leader.x - LEASH, leader.y - LEASH, LEASH * 2f, LEASH * 2f, tmpBuilds)
                for (b in tmpBuilds) {
                    if (b !is BaseTurretBuild || !b.canShoot() || b.inFogTo(team)) continue
                    if (!(if (air) b.targetAir() else b.targetGround()) || !b.within(leader, b.range() + leader.hitSize)) continue
                    enemies.add(b)
                }
            }
        }
        // Closest to the focus first
        enemies.sort { e -> e.dst2(focus) }
        if (enemies.size > 6) enemies.truncate(6)
    }

    fun clear() {
        MinePlanner.clear()
        BotThreats.refresh()
        pool.clear()
        cells.clear()
    }
}
