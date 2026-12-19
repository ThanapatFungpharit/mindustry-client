package mindustry.client.multiclient

import arc.*
import arc.math.*
import arc.math.geom.*
import arc.util.*
import mindustry.Vars.*
import mindustry.client.utils.*
import mindustry.entities.*
import mindustry.entities.units.*
import mindustry.gen.*
import mindustry.gen.Unit

/**
 * Helper controller for a bot's shadow unit: it works for the main player and stays within
 * [BotCoordinator.LEASH] of them, except to build their plans or mine. It reuses [AIController]'s movement and weapon code, and the
 * [BotCoordinator] decides what each bot works on. Like the client's [mindustry.client.navigation.AssistPath], a
 * following bot copies the main player's shooting and mining and circles them using the assist settings. It only writes to the detached shadow unit. [BotPlayer] turns the
 * shadow's state into client snapshots, and the server then moves, builds, mines and shoots for the bot's real player.
 */
class AssistantAI(private val bot: BotPlayer) : AIController() {
    private val formation = Vec2()
    private val aimPos = Vec2()
    private val travel = BotTravel(this)
    /** The bot's own target, when the main player has auto-target on and isn't shooting. */
    private var autoTarget: Teamc? = null
    /** Whether the bot wants to fire this frame; a mech lands for it. */
    private var wantsFire = false

    private companion object {
        /** Widest arc, in degrees, the following bots spread over behind the main player. */
        const val BEHIND_SPAN = 150f
    }

    /** Whether the bot should hover. Mechs can't shoot while boosted, but must boost to cross blocks. */
    var wantsBoost = true
        private set

    override fun updateUnit() {
        super.updateUnit()
        face()
    }

    // Facing is decided once per tick in face(). The default turns toward prefRotation, which fights the aim and jitters.
    override fun updateVisuals() {
        if (unit.isFlying() && unit.type.wobble) unit.wobble()
    }

    /** Pick one direction to face: the aim while shooting, then the build plan, the mined tile, then the movement direction. */
    private fun face() {
        val plan = unit.buildPlan()
        when {
            unit.isShooting -> unit.lookAt(unit.aimX, unit.aimY)
            unit.updateBuilding && plan != null && unit.within(plan, unit.type.buildRange) -> unit.lookAt(plan)
            unit.mineTile != null -> unit.lookAt(unit.mineTile)
            unit.vel.len2() > 0.01f -> unit.lookAt(unit.vel.angle())
        }
    }

    private val feeder by lazy { TurretFeeder(bot.transferActor) } // Lazy: the bot creates its AI before its actor

    /** The bot's own job in its zone. Unlike everything else, it goes on while the main player is dead or far away. */
    private fun workZone(zone: BotZone) {
        unit.mineTile = null
        unit.updateBuilding = zone.role == ZoneRole.REBUILD && bot.assigned.any()
        if (!unit.updateBuilding) unit.plans.clear()
        if (zone.role != ZoneRole.FEED) feeder.reset()
        val enemy = bot.target
        val supply = if (zone.role == ZoneRole.FEED) feeder.update(BotZones.turrets(zone)) else null
        when {
            unit.updateBuilding -> build()
            supply != null -> if (travel.moveTo(supply, itemTransferRange - tilesize * 3f)) unit.vel.scl(Mathf.clamp(1f - 0.2f * Time.delta))
            zone.role == ZoneRole.GUARD && enemy != null && !invalid(enemy) && unit.health >= unit.maxHealth * BotCombat.RETREAT_HEALTH -> {
                val range = unit.type.range * 0.8f
                if (unit.type.circleTarget) circle(enemy, range) else moveTo(enemy, range, 20f, true, null)
            }
            else -> if (travel.moveTo(zone.center, tilesize * 3f)) unit.vel.scl(Mathf.clamp(1f - 0.2f * Time.delta))
        }
        wantsBoost = unit.type.canBoost && (!wantsFire || unit.onSolid() || unit.floorOn().isDeep)
    }

    /** Guards shoot the enemy they were given; the other roles hold fire. */
    private fun targetZone(zone: BotZone) {
        wantsFire = false
        bot.healTarget = null
        autoTarget = null
        val enemy = bot.target
        if (zone.role != ZoneRole.GUARD || enemy == null || invalid(enemy) || !unit.hasWeapons()) return holdFire()
        super.updateTargeting()
        wantsFire = unit.isShooting || unit.within(enemy, unit.range())
        unit.isShooting = wantsFire && !(unit.type.canBoost && unit.isFlying)
    }

    /** Badly hurt: drop everything and stay at the repair point until repaired. Goes on without the main player, too. */
    private fun getRepaired(site: Building) {
        feeder.reset()
        unit.mineTile = null
        unit.updateBuilding = false
        unit.plans.clear()
        if (travel.moveTo(site, BotRepair.range(site))) unit.vel.scl(Mathf.clamp(1f - 0.2f * Time.delta))
        wantsBoost = unit.type.canBoost
    }

    override fun updateMovement() {
        val repairAt = bot.repairAt
        if (bot.task == BotTask.REPAIR && repairAt != null) return getRepaired(repairAt)
        val zone = BotZones.get(bot)
        if (zone != null && bot.task == BotTask.ZONE) return workZone(zone)
        feeder.reset()
        // player.unit() is null while the main player is dead or respawning: wait in place until they're back
        val leader = player.unit()?.takeIf { !it.dead } ?: return waitForLeader()
        // Paused building takes effect on this frame, before the coordinator has dropped the claims
        if (bot.task == BotTask.BUILD && LeaderIntel.buildPaused) bot.task = BotTask.FOLLOW
        unit.updateBuilding = bot.task == BotTask.BUILD
        // Plans are sent to the server in every snapshot: a bot that isn't building must not keep a queue there
        if (bot.task != BotTask.BUILD) unit.plans.clear()
        if (bot.task == BotTask.BUILD || bot.task == BotTask.FIGHT) unit.mineTile = null

        // A transfer to copy comes first, except for MINE mode miners, which run their own trips
        if (bot.task == BotTask.MINE || !runErrand()) {
            if (bot.task != BotTask.MINE && bot.task != BotTask.BUILD) travel.reset()
            when (bot.task) {
                BotTask.BUILD -> build()
                BotTask.FIGHT -> fight(leader)
                BotTask.MINE -> mine()
                BotTask.FOLLOW, BotTask.ZONE, BotTask.REPAIR -> follow(leader) // ZONE without a zone: it was just taken away
            }
        }
        // Mechs only land to fight or shoot, and stay up while over blocks, or they'd get stuck or fall into them
        wantsBoost = unit.type.canBoost && ((bot.task != BotTask.FIGHT && !wantsFire) || unit.onSolid() || unit.floorOn().isDeep)
    }

    /** No main player to help: stop building and mining, hover if it can, and slow to a stop, out of enemy fire. */
    private fun waitForLeader() {
        unit.updateBuilding = false
        unit.plans.clear()
        unit.mineTile = null
        // Going to where it already is only moves the bot when it has to get out of enemy fire
        if (travel.moveTo(unit, tilesize.toFloat())) unit.vel.scl(Mathf.clamp(1f - 0.2f * Time.delta))
        wantsBoost = unit.type.canBoost
    }

    /**
     * Who the bot shoots, in order: what the main player shoots; the enemy the coordinator assigned in FIGHT mode; and when
     * the main player has auto-target on, the bot's own pick with the same rules ([autoTargetFor]), from its own position
     * and weapons. Otherwise it holds fire.
     */
    override fun updateTargeting() {
        val zone = BotZones.get(bot)
        if (zone != null && bot.task == BotTask.ZONE) return targetZone(zone)
        wantsFire = false
        bot.healTarget = null
        // Players can't shoot while building or mining
        if (bot.task == BotTask.BUILD || bot.task == BotTask.MINE || !unit.hasWeapons()) {
            holdFire()
            return
        }
        val leaderHeal = LeaderIntel.healTarget
        when {
            // The main player is repairing: each healing bot repairs a different damaged building, and only joins the main
            // player's when there are none left in its range
            leaderHeal != null && unit.type.canHeal -> {
                target = null
                autoTarget = null
                val heal = pickHeal(leaderHeal) ?: leaderHeal
                bot.healTarget = heal
                unit.aim(heal.x, heal.y)
                wantsFire = unit.within(heal, unit.range() + heal.hitSize() / 2f)
            }
            LeaderIntel.shooting && BotCombat.canJoin(unit.type) -> {
                // Shoot what the main player shoots, which also covers buildings an enemy scan would miss
                target = null
                autoTarget = null
                val aim = sharedAim()
                unit.aim(aim.x, aim.y)
                wantsFire = unit.within(aim, unit.range() + tilesize * 2f)
            }
            bot.task == BotTask.FIGHT && bot.target != null -> {
                autoTarget = null
                super.updateTargeting() // FIGHT mode: the coordinator assigned an enemy near the main player
                wantsFire = unit.isShooting
            }
            Core.settings.getBool("autotarget") && unit.mineTile == null -> {
                target = null
                val current = autoTarget
                if (timer.get(timerTarget3, 6f) || (current as? Healthc)?.isValid == false) autoTarget = autoTargetFor(unit, current)
                autoTarget?.let {
                    val aim = autoAimFor(unit, it)
                    unit.aim(aim.x, aim.y)
                    wantsFire = true
                }
                // Nothing to shoot: repair, like the main player's auto-target, each bot its own building
                if (autoTarget == null && unit.type.canHeal) pickHeal(null)?.let {
                    bot.healTarget = it
                    unit.aim(it.x, it.y)
                    wantsFire = true
                }
            }
            else -> autoTarget = null // Not the bot's call: it holds fire until the main player shoots
        }
        // Boosted mechs can't shoot: they land first (see updateMovement)
        unit.isShooting = wantsFire && !(unit.type.canBoost && unit.isFlying)
        if (!wantsFire) target = null
    }

    /**
     * A damaged building in range for this bot to repair that the main player ([leaderHeal]) and the other bots aren't
     * repairing already. Re-picked on a timer; until then the current one is kept while it still needs repair.
     */
    private var healPick: Building? = null
    private fun pickHeal(leaderHeal: Building?): Building? {
        val taken = arc.func.Boolf<mindustry.gen.Building> { b -> b === leaderHeal || MultiClient.bots.contains { it !== bot && it.healTarget === b } }
        val current = healPick?.takeIf { it.isValid && it.damaged() && !taken.get(it) }
        if (current == null || timer.get(timerTarget2, 20f)) healPick = autoHealTargetFor(unit, current, taken)
        return healPick
    }

    private fun holdFire() {
        unit.isShooting = false
        target = null
        autoTarget = null
    }

    override fun findMainTarget(x: Float, y: Float, range: Float, air: Boolean, ground: Boolean): Teamc? {
        val assigned = bot.target
        if (assigned != null && !invalid(assigned) && assigned.within(x, y, range + 8f)) return assigned
        return super.findMainTarget(x, y, range, air, ground)
    }

    override fun retarget() = timer.get(timerTarget, if (target == null) 20f else 40f)

    // The server limits a player's speed with the strafe penalty, which speed() skips for non-player units. Apply it here
    // with a small margin, so strict mode doesn't snap the bot back.
    override fun prefSpeed(): Float {
        val strafe = if (unit.isGrounded || unit.vel.isZero(0.01f)) 1f
            else Mathf.lerp(1f, unit.type.strafePenalty, arc.math.Angles.angleDist(unit.vel.angle(), unit.rotation) / 180f)
        return unit.speed() * strafe * 0.95f
    }

    private fun build() {
        unit.plans.clear()
        if (bot.assigned.isEmpty) return
        // Re-sort rarely, so the build beam doesn't flick between plans as the bot moves
        if (timer.get(timerTarget4, 60f)) bot.assigned.sort { p -> p.dst2(unit) }
        bot.assigned.each { unit.plans.addLast(it) }
        val plan = unit.plans.first()
        val tile = plan.tile() ?: return
        val range = Math.min(unit.type.buildRange - unit.type.hitSize * 2f, 220f)
        // However far the plan is, go there, by a route around enemy fire. A plan inside enemy fire can't be reached
        // safely, so the bot goes straight for it, as the main player asked for it
        if (BotThreats.at(BotThreats.get(unit.type), tile.worldx(), tile.worldy()) != null) moveTo(tile, range, 20f)
        else if (travel.moveTo(tile, range)) unit.vel.scl(Mathf.clamp(1f - 0.2f * Time.delta)) // In range: hold position
    }

    private fun fight(leader: Unit) {
        if (leader.dead) return
        val t = bot.target
        if (t == null) return assistShoot(leader)
        if (invalid(t)) return follow(leader)
        // Guard the main player: never chase a target away from them
        if (leader.dead || !t.within(leader, BotCoordinator.LEASH)) return follow(leader)
        // Badly hurt: fall back to the main player's side and keep shooting from there, instead of closing in
        if (unit.health < unit.maxHealth * BotCombat.RETREAT_HEALTH) return follow(leader)
        val range = unit.type.range * 0.8f
        if (unit.type.circleTarget) circle(t, range) else moveTo(t, range, 20f, true, null)
    }

    /**
     * Where to aim to hit what the main player is shooting. With a known target (auto-shoot's, or the enemy under the
     * cursor) the bot leads it with its own bullet speed, since the main player's aim is led for their weapon, not the bot's.
     * Otherwise it aims at the main player's aim point.
     */
    private fun sharedAim(): Vec2 {
        // Repairing: go for this bot's own building, not the main player's
        bot.healTarget?.let { return aimPos.set(it) }
        val t = LeaderIntel.target
        val bullet = unit.type.weapons.firstOpt()?.bullet
        if (t == null) return aimPos.set(LeaderIntel.aimX, LeaderIntel.aimY)
        if (bullet == null || bullet.speed <= 0f || unit.type.weapons.contains { !it.predictTarget }) return aimPos.set(t)
        return aimPos.set(Predict.intercept(unit, t, bullet))
    }

    /** Get in range of where the main player is shooting, without leaving them. */
    private fun assistShoot(leader: Unit) {
        if (!LeaderIntel.shooting) return follow(leader)
        sharedAim()
        val range = unit.range() * 0.8f
        // Out of reach even at the end of the leash: stay in formation and shoot if it comes in range
        if (!aimPos.within(leader, BotCoordinator.LEASH + range)) return follow(leader)
        if (unit.within(aimPos, range)) {
            unit.vel.scl(Mathf.clamp(1f - 0.2f * arc.util.Time.delta)) // In range: hold position
            return
        }
        // Step back toward the main player if the spot in range would be past the leash
        aimPos.sub(leader).limit(Math.max(aimPos.len() - range, 0f).coerceAtMost(BotCoordinator.LEASH)).add(leader)
        moveTo(aimPos, 4f, 20f)
    }

    /** MINE mode: mine the item the coordinator picked, at the safest ore close to a core, wherever that is. */
    private fun mine() {
        val item = bot.mineItem ?: return
        val stack = unit.stack
        if (stack.amount >= unit.type.itemCapacity || (stack.amount > 0 && stack.item != item)) {
            unit.mineTile = null
            deliver()
            return
        }
        val ore = MinePlanner.ore(item, unit.type)
        bot.ore = ore
        if (ore == null) { // Every ore of this item is under fire now; the coordinator picks another item at the next re-plan
            unit.mineTile = null
            return
        }
        travel.moveTo(ore, unit.type.mineRange * 0.7f)
        unit.mineTile = if (unit.within(ore, unit.type.mineRange) && unit.validMine(ore)) ore else null
    }

    /** Take the carried items to the nearest core by a safe route, and hand them over there. @return false without a core */
    private fun deliver(): Boolean {
        val core = unit.closestCore() ?: return false
        if (travel.moveTo(core, itemTransferRange - tilesize * 3f)) bot.deposit(core)
        return true
    }

    /**
     * Copy a transfer the main player just did: walk to the building if it's out of reach, then deposit, or take the same
     * item. @return whether the bot is busy with it
     */
    private fun runErrand(): Boolean {
        val e = bot.errand ?: return false
        val stack = unit.stack
        val item = e.item
        val pointless = if (item == null) stack.amount <= 0 || e.build.acceptStack(stack.item, stack.amount, unit) <= 0
            else (stack.amount > 0 && stack.item != item) || stack.amount >= unit.type.itemCapacity || e.build.items?.has(item) != true
        if (!e.build.isValid || Time.millis() > e.expires || pointless) {
            bot.errand = null
            return false
        }
        unit.mineTile = null
        if (!travel.moveTo(e.build, itemTransferRange - tilesize * 2f)) return true
        if (item == null) { if (!bot.depositInto(e.build)) return true } // Wait out the deposit limit rather than be rejected
        else bot.requestItem(e.build, item, unit.type.itemCapacity - stack.amount)
        bot.errand = null
        return true
    }

    private fun follow(leader: Unit) {
        if (leader.dead) return
        if (mirrorMining(leader)) return
        formationSlot(leader)
        moveTo(formation, 4f, 30f)
        if (unit.within(formation, tilesize * 1.5f)) unit.vel.scl(Mathf.clamp(1f - 0.2f * Time.delta)) // Settle instead of jittering
    }

    /**
     * The bot's place around the main player. Same distance setting as AssistPath. The bots stand in an arc behind the way
     * the main player is heading, so they never block them; with circle assist on, they spread over the full circle and
     * turn as one instead.
     */
    private fun formationSlot(leader: Unit) {
        val n = Math.max(MultiClient.bots.size, 1)
        val radius = leader.hitSize / 2f + unit.hitSize / 2f + LeaderIntel.spacing
        val angle = if (Core.settings.getBool("circleassist")) 360f / n * bot.index + 90f + LeaderIntel.theta
        else {
            // Wider arc for more bots, but never reaching the main player's sides
            val span = Math.min(BEHIND_SPAN, 35f * (n - 1))
            LeaderIntel.heading + 180f + if (n == 1) 0f else -span / 2f + span * bot.index / (n - 1)
        }
        formation.trns(angle, radius).add(leader.x, leader.y)
    }

    /**
     * AssistPath: mine what the main player mines. The bot moves into mining range when its formation slot is too far from
     * the ore, and takes full loads to the core. @return whether this is moving the bot, instead of the formation
     */
    private fun mirrorMining(leader: Unit): Boolean {
        val tile = leader.mineTile
        if (tile == null || !unit.canMine() || !unit.validMine(tile, false)) {
            unit.mineTile = null
            return false
        }
        val item = unit.getMineResult(tile)
        if (item == null || !unit.acceptsItem(item)) { // Full, or holding something else
            unit.mineTile = null
            return deliver()
        }
        val range = unit.type.mineRange
        unit.mineTile = if (unit.within(tile, range)) tile else null
        formationSlot(leader)
        if (formation.within(tile, range * 0.8f)) return false // Mining works from the slot
        moveTo(tile, range * 0.7f, 20f)
        return true
    }
}
