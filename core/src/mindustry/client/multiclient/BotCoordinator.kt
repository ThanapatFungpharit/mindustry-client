package mindustry.client.multiclient

import arc.*
import arc.math.*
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
 * Decides what each bot does. The bots are helpers, in one of two modes. In AUTO (the default) they serve the main player
 * first and pick the most useful work themselves ([planAuto]): they shoot where the main player shoots, defend them from
 * nearby threats, help build their plans (and rebuild destroyed blocks), and when all is calm, mine what the core needs
 * most. In ASSIST ([planAssist]) they only copy the main player: shoot what they shoot, build their plans, copy their
 * mining and item transfers, and otherwise follow.
 * Build plans go into 8x8 tile cells, and each bot claims a different cell and builds up to [MAX_PLANS] plans from it, so
 * bots don't duplicate work. Plans that can't be built right now are left for later ([BuildReadiness]): the bots do their
 * other work until then. Fighting and rebuilding stay within [LEASH] of the main player. The main player's own build
 * plans and mining are the exceptions: bots go anywhere for them, routing around enemy fire ([MinePlanner], [BotTravel]).
 * The main player's plans come before rebuilding, which bots don't do under enemy fire. Badly hurt bots get repaired
 * first, when there is a repair point ([BotRepair]).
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
    /** Keys of the plans in [cells]: valid, and able to make progress now. */
    private val ready = IntSet()
    /** Keys of the plans in [pool] that rebuild destroyed blocks, rather than being the main player's. */
    private val rebuilds = IntSet()
    private val claimedCells = IntSet()
    /** Whether the plan the main player is building can make progress now. */
    private var leaderPlanReady = false
    private val enemies = Seq<Teamc>()
    private val tmpBuilds = Seq<Building>()
    private val tmpPos = Vec2()

    fun update(bots: Seq<BotPlayer>) {
        // Re-plan at once when the main player starts or stops shooting or building, not at the next tick of the timer
        if (!timer.get(15f) && !LeaderIntel.changed) return
        // Enemies move and turrets run dry: work out the threats and safe ores again
        BotThreats.refresh()
        MinePlanner.refresh()
        val everyone = bots.select { it.active }
        if (everyone.isEmpty) return
        val team = player.team()
        // Bots with a zone do their own job there, and take no part in the rest
        for (bot in everyone) {
            postponeStalled(bot)
            BotRepair.update(bot)
            if (bot.repairAt != null) startRepair(bot)
        }
        val fit = everyone.select { it.repairAt == null }
        val zoned = fit.select { BotZones.get(it) != null }
        val active = fit.select { BotZones.get(it) == null }

        gatherPlans(team)
        val claimed = IntSet()
        for (bot in zoned) planZone(bot, BotZones.get(bot)!!, team, claimed)
        if (active.isEmpty) return
        for (bot in active) {
            // Helping is decided again every time, after the bots' own claims
            if (bot.helping) { bot.assigned.clear(); bot.helping = false }
        }
        for (bot in active) {
            // A claim ends when the plan is done, invalid or can't be built now, or when it leaves the pool (e.g. the main player cancelled it)
            bot.assigned.removeAll { !ready.contains(it.key()) || tooDangerous(it, bot.shadow!!) || !isActive(it, team) || !claimed.add(it.key()) }
        }

        val auto = MultiClient.mode == MultiClient.Mode.AUTO
        val shooting = LeaderIntel.shooting
        // AUTO defends the main player from the enemies threatening them; ASSIST only shoots what the main player shoots
        if (auto) findEnemies(team, true) else enemies.clear()
        // Only AUTO mines for the core, with bots that have nothing better to do; ASSIST bots copy the main player's mining
        val items = if (auto) MinePlanner.rankedItems() else Seq()
        val plan = if (auto) planAuto(active, shooting) else planAssist(active, shooting)

        for (bot in active) if (plan.get(bot) == BotTask.FIGHT) bot.assigned.clear() // Fighters can't build: free their plans
        val builders = active.select { plan.get(it) != BotTask.FIGHT && it.shadow?.canBuild() == true }
        splitPlans(builders, claimed)
        spreadHelpers(builders, active, team)

        for (bot in active) {
            val s = bot.shadow ?: continue
            val planned = plan.get(bot)
            bot.task = when {
                planned == BotTask.FIGHT -> BotTask.FIGHT
                bot.assigned.any() -> BotTask.BUILD
                planned == BotTask.MINE && s.canMine() && items.any() -> BotTask.MINE
                else -> BotTask.FOLLOW // Follows, and copies the main player's mining
            }
        }
        // No target means "shoot where the main player shoots"
        if (shooting || enemies.isEmpty) active.each { it.target = null } else splitTargets(active.select { it.task == BotTask.FIGHT })
        active.each { if (it.task != BotTask.FIGHT) it.target = null }
        splitMining(active, items)
    }

    /** [bot] goes to [BotPlayer.repairAt]: its work is free for the others. */
    private fun startRepair(bot: BotPlayer) {
        bot.task = BotTask.REPAIR
        bot.assigned.clear()
        bot.helping = false
        bot.target = null
        bot.mineItem = null
        bot.errand = null
    }

    /** Whether [plan] is a rebuild inside enemy fire: the block would only be destroyed again, and the bot with it. */
    private fun tooDangerous(plan: BuildPlan, s: Unit) =
        rebuilds.contains(plan.key()) && BotThreats.at(BotThreats.get(s.type), plan.drawx(), plan.drawy()) != null

    /**
     * How much farther a bot goes for the main player's plans than for [plan], in world units: nothing for those plans
     * themselves, and more the less a destroyed block matters (turrets first, walls last).
     */
    private fun detour(plan: BuildPlan): Float = if (!rebuilds.contains(plan.key())) 0f else tilesize * when {
        plan.block.priority >= TargetPriority.turret -> 10f
        plan.block.priority >= TargetPriority.base -> 20f
        else -> 30f
    }

    /** Gives [bot] its work in [zone]: the destroyed blocks to rebuild, or the enemy to shoot. Feeding is planned by the bot itself. */
    private fun planZone(bot: BotPlayer, zone: BotZone, team: mindustry.game.Team, claimed: IntSet) {
        val s = bot.shadow ?: return
        bot.task = BotTask.ZONE
        bot.helping = false
        bot.mineItem = null
        bot.errand = null
        bot.target = if (zone.role == ZoneRole.GUARD && s.hasWeapons()) BotZones.enemy(zone, s) else null
        if (zone.role != ZoneRole.REBUILD || !s.canBuild() || LeaderIntel.buildPaused) {
            bot.assigned.clear()
            return
        }
        fun wanted(plan: BuildPlan) = zone.contains(plan.drawx(), plan.drawy()) && isActive(plan, team) && BuildReadiness.check(plan, team)
        bot.assigned.removeAll { !wanted(it) || !claimed.add(it.key()) }
        if (bot.assigned.size >= REFILL_AT) return
        val found = Seq<BuildPlan>()
        for (b in team.data().plans) {
            if (!zone.contains(b.x * tilesize.toFloat(), b.y * tilesize.toFloat())) continue
            val plan = BuildPlan(b.x.toInt(), b.y.toInt(), b.rotation.toInt(), b.block, b.config)
            if (!claimed.contains(plan.key()) && wanted(plan)) found.add(plan)
        }
        found.sort { p -> p.dst2(s) }
        for (plan in found) {
            if (bot.assigned.size >= MAX_PLANS) break
            if (claimed.add(plan.key())) bot.assigned.add(plan)
        }
    }

    /** Sets aside the plans [bot] is in range of when none of its plans have got anywhere for a while, so it moves on to other work. */
    private fun postponeStalled(bot: BotPlayer) {
        val s = bot.shadow
        val inRange = if (s == null || (bot.task != BotTask.BUILD && bot.task != BotTask.ZONE) || bot.errand != null) Seq() else bot.assigned.select { it.within(s, s.type.buildRange) }
        if (inRange.isEmpty) return bot.buildWatch.reset()
        // Changes with any progress, and when a plan is finished or a new one is reached
        var progress = 0.0
        for (plan in inRange) progress += plan.key() + ((plan.build() as? ConstructBuild)?.progress ?: -1f).toDouble()
        if (!bot.buildWatch.stalled(progress, Time.millis())) return
        inRange.each { BuildReadiness.postpone(it) }
        bot.buildWatch.reset()
    }

    /**
     * Share the build plans fairly: each builder gets at most its share of all the plans, so one bot can't hold a long list
     * while others stand idle. A bot holding more than its share (from when there were fewer builders, or more plans) gives
     * up its farthest plans. The emptiest bots pick first, each from the nearest cell with plans left; cells another bot
     * already works in cost extra, so the bots spread out, but a big cell can still take several bots.
     */
    private fun splitPlans(builders: Seq<BotPlayer>, claimed: IntSet) {
        claimedCells.clear()
        if (builders.isEmpty) return
        // The main player's plans come first: while nobody has some of them, bots give up the rebuilds they haven't started
        if (cells.values().any { cell -> cell.contains { !rebuilds.contains(it.key()) && !claimed.contains(it.key()) } }) {
            for (bot in builders) {
                val current = bot.shadow?.buildPlan()?.key()
                bot.assigned.removeAll { p -> (rebuilds.contains(p.key()) && p.key() != current).also { if (it) claimed.remove(p.key()) } }
            }
        }
        var total = 0
        for (cell in cells.values()) total += cell.size
        val share = Mathf.clamp(Mathf.ceil(total.toFloat() / builders.size), 1, MAX_PLANS)
        for (bot in builders) {
            if (bot.assigned.size <= share) continue
            val s = bot.shadow ?: continue
            bot.assigned.sort { p -> p.dst2(s) }
            while (bot.assigned.size > share) claimed.remove(bot.assigned.pop().key())
        }
        for (bot in builders) bot.assigned.firstOpt()?.let { claimedCells.add(Point2.pack(it.x / CELL, it.y / CELL)) }
        // Emptiest first, so an idle bot isn't left without work by one topping up its list
        val order = builders.copy().sort { b -> b.assigned.size.toFloat() }
        for (bot in order) refill(bot, bot.shadow ?: continue, claimed, share)
    }

    /**
     * Bots with nothing of their own to build join a construction already in progress: builders on the same block add up,
     * so it finishes sooner. Each helper joins the construction with the fewest helpers so far, the main player's first,
     * then the nearest.
     */
    private fun spreadHelpers(builders: Seq<BotPlayer>, active: Seq<BotPlayer>, team: mindustry.game.Team) {
        val leader = player.unit()
        if (leader == null || leader.dead || LeaderIntel.buildPaused) return
        val sites = Seq<BuildPlan>()
        leader.buildPlan()?.takeIf { leader.canBuild() && leader.updateBuilding && isActive(it, team) && leaderPlanReady }?.let { sites.add(it) }
        for (other in active) {
            if (other.helping || other.assigned.isEmpty) continue
            // What it builds now: it re-sorts its plans by distance, so that isn't always the first one it was given
            val plan = other.shadow?.takeIf { other.task == BotTask.BUILD }?.buildPlan() ?: continue
            if (ready.contains(plan.key()) && isActive(plan, team) && !sites.contains { it.x == plan.x && it.y == plan.y }) sites.add(plan)
        }
        if (sites.isEmpty) return
        // The main player's site counts as having one helper fewer, so it gets the first one
        val helpers = IntIntMap()
        sites.firstOpt()?.takeIf { leader.buildPlan() === it }?.let { helpers.put(it.key(), -1) }
        for (bot in builders) {
            if (bot.assigned.any()) continue
            val s = bot.shadow ?: continue
            var best: BuildPlan? = null
            var bestScore = Float.MAX_VALUE
            for (site in sites) {
                // One extra helper outweighs about 40 tiles of travel
                val score = helpers.get(site.key(), 0) * 40f * tilesize + site.dst(s)
                if (score < bestScore) { bestScore = score; best = site }
            }
            val site = best ?: continue
            helpers.increment(site.key())
            bot.assigned.add(site.copy())
            bot.helping = true
        }
    }

    /**
     * Spread the fighters over the enemies: each takes the enemy that costs it the least, counting the distance and how much
     * firepower is already on that enemy, so the bots don't all shoot one target that one of them could kill alone. A bot
     * keeps its target while that one isn't already covered by enough firepower, so it doesn't flick between enemies.
     * Bots only get enemies their weapons can hit.
     */
    private fun splitTargets(fighters: Seq<BotPlayer>) {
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

    /**
     * Spread the miners over the items the core needs, as evenly as the items allow, most needed first. A miner keeps its
     * item while that item doesn't have more than its share of miners, so a bot changing task doesn't send every other miner
     * on a new trip. Only items with ore the bot can reach safely count.
     */
    private fun splitMining(active: Seq<BotPlayer>, items: Seq<mindustry.type.Item>) {
        val miners = active.select { it.task == BotTask.MINE && it.shadow != null }
        active.each { if (it.task != BotTask.MINE || it.shadow == null) it.mineItem = null }
        if (miners.isEmpty) return
        val count = ObjectIntMap<mindustry.type.Item>()
        val choices = ObjectMap<BotPlayer, Seq<mindustry.type.Item>>()
        for (bot in miners) {
            val s = bot.shadow!!
            choices.put(bot, items.select { s.canMine(it) && MinePlanner.ore(it, s.type) != null })
        }
        val reachable = items.count { i -> choices.values().any { it.contains(i) } }
        val share = Math.max(Mathf.ceil(miners.size.toFloat() / Math.max(reachable, 1)), 1)
        val open = Seq<BotPlayer>()
        for (bot in miners) {
            val current = bot.mineItem
            if (current != null && choices.get(bot).contains(current) && count.get(current, 0) < share) count.increment(current)
            else open.add(bot)
        }
        for (bot in open) {
            // Least mined item first; among equals, the most needed (items are ranked)
            val item = choices.get(bot).min { i -> count.get(i, 0) * 1000f + items.indexOf(i) }
            bot.mineItem = item
            if (item == null) bot.task = BotTask.FOLLOW else count.increment(item)
        }
    }

    /**
     * AUTO mode: decide which bots fight and which may go mining. The bots still serve the main player first:
     * - The main player shoots: every bot that can hit (or repair) the same target shoots with them.
     * - Enemies threaten the main player: the strongest bots that can hit them defend, as many as it takes
     *   ([BotCombat.defenders]), or all of them when there is no building to do. The rest keep building.
     * - Nothing to fight or build, and the main player isn't mining: bots mine what the core needs most. With three or more
     *   bots, the strongest armed one stays as a guard.
     * Bots that get no entry here build their share of the plans, or follow.
     */
    private fun planAuto(active: Seq<BotPlayer>, shooting: Boolean): ObjectMap<BotPlayer, BotTask> {
        val out = ObjectMap<BotPlayer, BotTask>()
        val leader = player.unit()
        if (leader == null || leader.dead) return out
        val work = cells.any()
        // Strongest first; with building to do, bots that can't build (or build slowly) fight before the good builders
        val armed = active.select { it.shadow?.hasWeapons() == true }.sort { b ->
            val s = b.shadow!!
            -s.type.estimateDps() + if (work && s.canBuild()) s.type.buildSpeed * 1000f else 0f
        }

        val able = armed.select { b ->
            val type = b.shadow!!.type
            if (shooting) BotCombat.canJoin(type) else enemies.contains { BotCombat.canHit(type, it) }
        }
        val fighters = if (shooting || !work) able.size else BotCombat.defenders(able.map { it.shadow!!.type }, enemies)
        for (i in 0 until fighters) out.put(able.get(i), BotTask.FIGHT)

        // Mine only when the main player is calm, and isn't mining themselves (following bots copy that instead)
        if (!shooting && enemies.isEmpty && leader.mineTile == null) {
            val guard = if (active.size >= 3) armed.max { b -> b.shadow!!.type.estimateDps() } else null
            for (bot in active) if (bot !== guard && !out.containsKey(bot)) out.put(bot, BotTask.MINE)
        }
        return out
    }

    /**
     * ASSIST mode: the bots only copy the main player. While the main player shoots, every bot that can hit the target does too;
     * the others help with the main player's build plans, or follow and copy their mining.
     */
    private fun planAssist(active: Seq<BotPlayer>, shooting: Boolean): ObjectMap<BotPlayer, BotTask> {
        val out = ObjectMap<BotPlayer, BotTask>()
        if (shooting) for (bot in active) if (bot.shadow?.let { it.hasWeapons() && BotCombat.canJoin(it.type) } == true) out.put(bot, BotTask.FIGHT)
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
        ready.clear()
        rebuilds.clear()
        leaderPlanReady = false
        BuildReadiness.begin()
        val unit = player.unit()
        // No main player, no work: the bots wait for them instead of acting on their own
        if (unit == null || unit.dead) return
        // Paused building: the bots pause with the main player, rebuilding included
        if (LeaderIntel.buildPaused) return
        // Helpers work on the main player's queue, whether or not the main player can build themselves
        // Skip the head when the main player is building it already
        // However far away they are: the bots travel to them
        for (i in (if (unit.canBuild() && unit.updateBuilding) 1 else 0) until unit.plans.size) {
            val plan = unit.plans.get(i)
            pool.put(plan.key(), plan)
        }
        // The one the main player is building isn't in the pool, but bots may help with it
        if (unit.canBuild() && unit.updateBuilding) unit.buildPlan()?.let { leaderPlanReady = isActive(it, team) && BuildReadiness.check(it, team) }
        // Rebuilding is the bots' own initiative, so only AUTO does it, and only near the main player
        if (MultiClient.mode == MultiClient.Mode.AUTO && Core.settings.getBool("multiclient-rebuild", true)) {
            for (b in team.data().plans) {
                val key = Point2.pack(b.x.toInt(), b.y.toInt())
                if (pool.containsKey(key) || !unit.within(b.x * tilesize.toFloat(), b.y * tilesize.toFloat(), LEASH)) continue
                rebuilds.add(key)
                pool.put(key, BuildPlan(b.x.toInt(), b.y.toInt(), b.rotation.toInt(), b.block, b.config))
            }
        }
        for (entry in pool) {
            val plan = entry.value
            if (!isActive(plan, team) || !BuildReadiness.check(plan, team)) continue
            ready.add(plan.key())
            val cell = Point2.pack(plan.x / CELL, plan.y / CELL)
            (cells.get(cell) ?: Seq<BuildPlan>().also { cells.put(cell, it) }).add(plan)
        }
    }

    /** Top up [bot]'s plans to [share], from the nearest cells with unclaimed plans, its current cell first and rebuilds later (see [detour]). */
    private fun refill(bot: BotPlayer, s: Unit, claimed: IntSet, share: Int) {
        if (bot.assigned.size >= Math.min(REFILL_AT, share) || cells.isEmpty) return
        val anchor = bot.assigned.firstOpt()?.let { Point2.pack(it.x / CELL, it.y / CELL) } ?: -1
        // Another bot's cell costs as much as being this much farther away
        val busy = CELL * 2f * tilesize
        val order = Seq<Int>()
        val dst = IntFloatMap()
        for (entry in cells) {
            var detour = Float.MAX_VALUE
            for (plan in entry.value) if (!claimed.contains(plan.key()) && !tooDangerous(plan, s)) detour = Math.min(detour, detour(plan))
            if (detour == Float.MAX_VALUE) continue
            val cx = (Point2.x(entry.key) * CELL + CELL / 2f) * tilesize
            val cy = (Point2.y(entry.key) * CELL + CELL / 2f) * tilesize
            dst.put(entry.key, detour + when {
                entry.key == anchor -> -1f
                claimedCells.contains(entry.key) -> s.dst(cx, cy) + busy
                else -> s.dst(cx, cy)
            })
            order.add(entry.key)
        }
        order.sort { k -> dst.get(k, 0f) }
        for (key in order) {
            if (bot.assigned.size >= share) break
            claimedCells.add(key)
            for (plan in cells.get(key).select { !claimed.contains(it.key()) && !tooDangerous(it, s) }.sort { p -> p.dst(s) + detour(p) }) {
                if (bot.assigned.size >= share) break
                bot.assigned.add(plan.copy())
                claimed.add(plan.key())
            }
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
        ready.clear()
        rebuilds.clear()
        BuildReadiness.clear()
    }
}
