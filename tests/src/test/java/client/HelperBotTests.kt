package client

import arc.*
import arc.struct.*
import mindustry.Vars.*
import mindustry.client.multiclient.*
import mindustry.client.utils.*
import mindustry.content.*
import mindustry.entities.units.*
import mindustry.game.*
import mindustry.gen.*
import mindustry.gen.Unit
import mindustry.type.*
import mindustry.world.*
import mindustry.world.blocks.defense.turrets.*
import org.junit.jupiter.api.*
import org.junit.jupiter.api.Assertions.*
import test.ApplicationTests

/** Auto transfer, its deposit planning, and the helper bots' identities and build plans. */
class HelperBotTests {
    companion object {
        @BeforeAll @JvmStatic fun launch() {
            ApplicationTests.launchApplication(false)
            mindustry.client.ClientSettings.registerDefaults()
        }
    }

    /** Carries actions out like a server would and remembers them. */
    private class FakeActor(val unit: Unit) : AutoTransfer.Actor {
        val taken = mutableListOf<Triple<Building, Item, Int>>()
        val deposits_ = mutableListOf<Building>()
        override fun unit() = unit
        override fun canAct() = true
        override val deposits = DepositLimiter()
        override fun requestItem(build: Building, item: Item, amount: Int) {
            taken.add(Triple(build, item, amount))
            val n = minOf(amount, build.items[item], unit.maxAccepted(item))
            build.items.remove(item, n)
            unit.addItem(item, n)
        }
        override fun transferInventory(build: Building) {
            deposits_.add(build)
            val n = build.acceptStack(unit.item(), unit.stack.amount, unit)
            if (build is ItemTurret.ItemTurretBuild) build.handleStack(unit.item(), n, unit) else build.items.add(unit.item(), n)
            unit.stack.amount -= n
        }
    }

    private lateinit var actor: FakeActor
    private lateinit var transfer: AutoTransfer

    @BeforeEach fun setup() {
        logic.reset()
        world.beginMapLoad()
        world.resize(60, 60).fill()
        for (x in 40..44) world.tile(x, 30).apply { setFloor(Blocks.stone.asFloor()); setOverlay(Blocks.oreCopper) }
        world.endMapLoad()
        state.rules = Rules()
        TransferPlanner.clear()
        BuildReadiness.clear()
        AutoTransfer.loadSettings()
        AutoTransfer.enabled = true
        AutoTransfer.fromCores = true
        AutoTransfer.fromContainers = true
        AutoTransfer.drain = false
        AutoTransfer.drainToContainers = false
        AutoTransfer.delay = 0f
        val unit = UnitTypes.mega.create(Team.sharded)
        unit.set(10f * tilesize, 10f * tilesize)
        actor = FakeActor(unit)
        transfer = AutoTransfer(actor)
    }

    private fun place(block: Block, x: Int, y: Int): Building {
        world.tile(x, y).setBlock(block, Team.sharded)
        return world.build(x, y)
    }

    private fun container(x: Int, y: Int, item: Item, amount: Int = 100) = place(Blocks.container, x, y).also { it.items.add(item, amount) }

    @Test fun takesFromContainerThatHasWhatIsNeeded() {
        place(Blocks.siliconSmelter, 10, 10)
        container(12, 14, Items.titanium) // Closer, but of no use
        val useful = container(17, 10, Items.coal)
        transfer.item = Items.silicon // Left over from somewhere else: used to rule out every container without it
        transfer.update()
        assertEquals(1, actor.taken.size)
        assertSame(useful, actor.taken[0].first)
        assertEquals(Items.coal, actor.taken[0].second)
    }

    @Test fun suppliesFactoryFromContainer() {
        val smelter = place(Blocks.siliconSmelter, 10, 10)
        container(14, 10, Items.coal)
        repeat(4) { transfer.update() }
        assertTrue(smelter.items[Items.coal] > 0)
        assertEquals(0, actor.unit.stack.amount)
    }

    @Test fun drainsFullFactoryIntoCoreOnce() {
        AutoTransfer.drain = true
        val smelter = place(Blocks.siliconSmelter, 10, 10)
        val core = place(Blocks.coreShard, 15, 10)
        val full = smelter.block.itemCapacity
        smelter.items.add(Items.silicon, full)
        repeat(6) { transfer.update() }
        assertEquals(0, smelter.items[Items.silicon])
        assertEquals(full, core.items[Items.silicon])
        assertEquals(1, actor.deposits_.count { it === core })
    }

    @Test fun nothingToDrainDoesNotSkewTransfers() {
        AutoTransfer.drain = true
        val smelter = place(Blocks.siliconSmelter, 10, 10)
        container(14, 10, Items.coal)
        val wanted = smelter.acceptStack(Items.coal, Int.MAX_VALUE, actor.unit)
        transfer.update()
        assertEquals(1, actor.taken.size)
        assertEquals(minOf(wanted, actor.unit.itemCapacity()), actor.taken[0].third)
    }

    /** A core at 20, 10 holding [items]. */
    private fun core(vararg items: Pair<Item, Int>) = place(Blocks.coreShard, 20, 10).also { c -> items.forEach { c.items.add(it.first, it.second) } }

    /** A salvo at 10, 10 with a sixth of its ammo, or none. */
    private fun salvo(empty: Boolean = false) = (place(Blocks.salvo, 10, 10) as ItemTurret.ItemTurretBuild).also {
        if (!empty) it.totalAmmo = (it.block as ItemTurret).maxAmmo / 6
        AutoTransfer.minTransfer = 1 // A mod that other tests leave in the data folder changes how much ammo an item gives
    }

    /** A graphite press at 14, 10 that holds up to 20 coal and needs 3 to run. */
    private fun press(coal: Int = 0) = place(Blocks.multiPress, 14, 10).also { it.items.add(Items.coal, coal) }

    private fun attack(type: UnitType = UnitTypes.dagger) = enemy(type, 10, 20)

    private fun firstTaken(): Item? {
        transfer.update()
        return actor.taken.firstOrNull()?.second
    }

    @Test fun lowTurretInAFightComesFirst() {
        core(Items.coal to 1000, Items.graphite to 1000)
        salvo()
        press()
        attack()
        assertEquals(Items.graphite, firstTaken())
    }

    @Test fun lowTurretWaitsWithoutAFight() {
        core(Items.coal to 1000, Items.graphite to 1000)
        salvo()
        press()
        assertEquals(Items.coal, firstTaken())
    }

    @Test fun aircraftDontCountForGroundTurrets() {
        core(Items.coal to 1000, Items.graphite to 1000)
        place(Blocks.hail, 10, 10)
        press()
        attack(UnitTypes.flare)
        assertEquals(Items.coal, firstTaken())
    }

    @Test fun loneEmptySalvoGetsAmmo() {
        core(Items.graphite to 1000)
        salvo(empty = true)
        assertEquals(Items.graphite, firstTaken())
    }

    @Test fun emptyComesBeforeToppingUp() {
        core(Items.coal to 1000, Items.graphite to 1000)
        place(Blocks.duo, 10, 10)
        press(coal = 7) // Runs, but takes 13 more
        assertEquals(Items.graphite, firstTaken())
    }

    @Test fun factoriesAreSuppliedWithoutAmmo() {
        core(Items.coal to 1000)
        salvo()
        press()
        attack()
        assertEquals(Items.coal, firstTaken())
    }

    @Test fun fillTargetDoesNotStarveAFight() {
        AutoTransfer.satisfiedFill = 0f
        core(Items.coal to 1000, Items.graphite to 1000)
        salvo()
        press()
        attack()
        assertEquals(Items.graphite, firstTaken())
    }

    @Test fun turretServedByOthersIsLeftToThem() {
        core(Items.coal to 1000, Items.graphite to 1000)
        val salvo = salvo()
        press()
        attack()
        TransferPlanner.plan(Any(), salvo, Items.graphite, salvo.acceptStack(Items.graphite, 100, null))
        assertEquals(Items.coal, firstTaken())
    }

    @Test fun disabledTurretHoldsNothingUp() {
        core(Items.coal to 1000, Items.graphite to 1000)
        salvo().enabled = false
        press()
        attack()
        assertEquals(Items.coal, firstTaken())
    }

    @Test fun takesAmmoFromTheContainerThatHasIt() {
        salvo()
        press()
        attack()
        container(10, 14, Items.coal)
        val ammo = container(10, 6, Items.graphite)
        transfer.update()
        assertSame(ammo, actor.taken[0].first)
    }

    @Test fun onlyAFightUsesTheReserve() {
        core(Items.graphite to 50) // The reserve is 100
        salvo(empty = true)
        assertNull(firstTaken())
        attack()
        assertEquals(Items.graphite, firstTaken())
    }

    @Test fun othersOnTheTripLeaveTheReserveAlone() {
        core(Items.graphite to 50)
        val wanted = salvo(empty = true).acceptStack(Items.graphite, 100, null)
        place(Blocks.hail, 14, 10) // Can't hit aircraft, so it isn't in the fight
        attack(UnitTypes.flare)
        transfer.update()
        assertEquals(wanted, actor.taken[0].third) // Nothing for the hail
    }

    @Test fun carriedItemsArePutAwayForAFight() {
        val home = core(Items.graphite to 1000)
        salvo()
        press(coal = 10) // Takes 10 of the 30
        attack()
        actor.unit.addItem(Items.coal, 30)
        repeat(2) { transfer.update() }
        assertSame(home, actor.deposits_[0])
        assertEquals(Items.graphite, actor.taken[0].second)
    }

    @Test fun carriedItemsGoToABuildingThatTakesThemAll() {
        core(Items.graphite to 1000)
        salvo()
        val press = press()
        attack()
        actor.unit.addItem(Items.coal, 15)
        repeat(2) { transfer.update() }
        assertSame(press, actor.deposits_[0])
        assertEquals(Items.graphite, actor.taken[0].second)
    }

    @Test fun carriedItemsAreDeliveredWithoutAmmo() {
        core()
        salvo()
        val press = press(coal = 10)
        attack()
        actor.unit.addItem(Items.coal, 30)
        transfer.update()
        assertSame(press, actor.deposits_[0])
    }

    @Test fun fightComesBeforeEmptyingBuildings() {
        AutoTransfer.drain = true
        core(Items.graphite to 1000)
        salvo()
        attack()
        place(Blocks.siliconSmelter, 14, 10).let { it.items.add(Items.silicon, it.block.itemCapacity) }
        assertEquals(Items.graphite, firstTaken())
    }

    @Test fun emptyingContinuesAfterAnInterruptingFight() {
        AutoTransfer.drain = true
        val home = core(Items.graphite to 1000)
        salvo()
        val kiln = place(Blocks.kiln, 14, 10)
        kiln.items.add(Items.metaglass, kiln.block.itemCapacity)
        transfer.update()
        assertEquals(Items.metaglass, actor.unit.item())

        state.rules.coreIncinerates = false
        val capacity = home.getMaximumAccepted(Items.metaglass)
        home.items.set(Items.metaglass, capacity) // Nowhere to put it during the fight
        val enemy = attack()
        transfer.update()
        assertEquals(kiln.block.itemCapacity, actor.unit.stack.amount)

        enemy.remove()
        state.teams.updateTeamStats()
        home.items.set(Items.metaglass, 0)
        repeat(3) { transfer.update() }
        assertEquals(0, actor.unit.stack.amount)
        assertEquals(kiln.block.itemCapacity, home.items[Items.metaglass])
    }

    @Test fun plannerCountsDepositsUntilAnswered() {
        val build = container(10, 10, Items.coal, 10)
        val me = Any()
        TransferPlanner.plan(me, build, Items.coal, 5)
        assertEquals(0, TransferPlanner.incoming(build, Items.coal, me, false, true)) // Not its own plans
        assertEquals(5, TransferPlanner.incoming(build, Items.coal, Any(), false, true))
        TransferPlanner.deposited(me, build, Items.coal, 5)
        assertEquals(5, TransferPlanner.incoming(build, Items.coal, me, false, false))
        TransferPlanner.prune()
        assertEquals(5, TransferPlanner.incoming(build, Items.coal, me, false, false))
        build.items.add(Items.coal, 5)
        TransferPlanner.prune()
        assertEquals(0, TransferPlanner.incoming(build, Items.coal, me, false, false))
    }

    @Test fun depositLimiterAllowsTwoPerWindow() {
        val old = net
        net = object : mindustry.net.Net(null) { override fun client() = true }
        try {
            state.rules.itemDepositCooldown = 0.5f // 1 second window
            val limiter = DepositLimiter()
            repeat(2) { assertTrue(limiter.ready()); limiter.record() }
            assertFalse(limiter.ready())
            Thread.sleep(1000 + DepositLimiter.MARGIN_MS + 50)
            assertTrue(limiter.ready())
        } finally {
            net = old
        }
    }

    @Test fun migratedBotIdentitySurvivesRestart() {
        fun restart() { // Forget everything but the settings
            IdentityManager::class.java.getDeclaredField("loaded").apply { isAccessible = true }.set(IdentityManager, false)
            (IdentityManager::class.java.getDeclaredField("botProfiles").apply { isAccessible = true }.get(IdentityManager) as Seq<*>).clear()
        }
        Core.settings.remove("client-uuid-bot-profiles")
        val uuid = IdentityManager.randomId()
        val usid = IdentityManager.randomId()
        Core.settings.put("multiclient-uuid-bot0-uuid", uuid)
        Core.settings.put("multiclient-uuid-bot0-usid", usid)
        repeat(2) {
            restart()
            val profile = IdentityManager.botProfile(0)
            assertEquals(uuid, profile.uuid)
            assertEquals(usid, profile.usids[IdentityManager.BOT_USID])
        }
    }

    private fun check(plan: BuildPlan): Boolean {
        BuildReadiness.begin()
        return BuildReadiness.check(plan, Team.sharded)
    }

    @Test fun planWaitsForItemsThenResumes() {
        val core = place(Blocks.coreShard, 30, 30)
        val plan = BuildPlan(10, 10, 0, Blocks.siliconSmelter) // 30 copper, 25 lead
        core.items.add(Items.lead, 100)
        assertFalse(check(plan))
        assertTrue(BuildReadiness.shortages.contains(Items.copper))
        assertFalse(BuildReadiness.shortages.contains(Items.lead))
        core.items.add(Items.copper, BuildReadiness.START_ITEMS)
        assertFalse(check(plan)) // Resumes only with a decent amount
        core.items.add(Items.copper, 100)
        assertTrue(check(plan))
        assertTrue(BuildReadiness.shortages.isEmpty)
        assertTrue(check(BuildPlan(10, 10))) // Breaking needs nothing
    }

    @Test fun stalledPlanIsSetAside() {
        place(Blocks.coreShard, 30, 30).items.also { it.add(Items.copper, 500); it.add(Items.lead, 500) }
        val plan = BuildPlan(10, 10, 0, Blocks.siliconSmelter)
        assertTrue(check(plan))
        BuildReadiness.postpone(plan)
        assertFalse(check(plan))

        val watch = BuildReadiness.Watch()
        assertFalse(watch.stalled(0.1, 0))
        assertFalse(watch.stalled(0.2, BuildReadiness.STALL_MS)) // Progress
        assertFalse(watch.stalled(0.2, BuildReadiness.STALL_MS * 2 - 1))
        assertTrue(watch.stalled(0.2, BuildReadiness.STALL_MS * 2))
    }

    /** Accepts everything and does nothing, like a server the bot has joined. */
    private class FakeLink : BotLink {
        override val state = BotConnection.State.CONFIRMED
        override var onClose: ((String) -> kotlin.Unit)? = null
        override var onSetPosition: ((Float, Float) -> kotlin.Unit)? = null
        override fun connect() {}
        override fun send(packet: mindustry.net.Packet, reliable: Boolean) {}
        override fun close(reason: String) {}
    }

    @Test fun botMinesUntilItCanBuild() {
        val core = place(Blocks.coreShard, 30, 30)
        core.items.add(Items.lead, 500)
        val oldPlayer = player
        val oldMode = MultiClient.mode
        player = Player.create()
        try {
            MultiClient.mode = MultiClient.Mode.AUTO
            player.team(Team.sharded)
            val leader = UnitTypes.mega.create(Team.sharded)
            leader.set(core)
            leader.add()
            player.unit(leader)
            leader.updateBuilding = false // Leaves its plan to the bots
            leader.plans.addLast(BuildPlan(20, 20, 0, Blocks.siliconSmelter))

            val bot = BotPlayer(BotIdentity(0, "Helper1", "", ""), FakeLink())
            val shadow = UnitTypes.poly.create(Team.sharded)
            shadow.set(core)
            BotPlayer::class.java.getDeclaredField("shadow").apply { isAccessible = true }.set(bot, shadow)
            val bots = Seq.with(bot)
            fun replan() {
                arc.util.Time.time += 60f
                BotCoordinator.update(bots)
            }

            replan()
            assertEquals(BotTask.MINE, bot.task)
            assertEquals(Items.copper, bot.mineItem)
            core.items.add(Items.copper, 500)
            replan()
            assertEquals(BotTask.BUILD, bot.task)
            assertEquals(1, bot.assigned.size)
            core.items.set(Items.copper, 0)
            replan()
            assertEquals(BotTask.MINE, bot.task)
            assertTrue(bot.assigned.isEmpty)
        } finally {
            BotCoordinator.clear()
            player = oldPlayer
            MultiClient.mode = oldMode
        }
    }

    /** Runs [body] with a main player in AUTO mode at ([x], [y]) who leaves building to the bots, and a function that re-plans. */
    private fun withLeader(x: Int, y: Int, body: (leader: Unit, replan: (Seq<BotPlayer>) -> kotlin.Unit) -> kotlin.Unit) {
        val oldPlayer = player
        val oldMode = MultiClient.mode
        player = Player.create()
        try {
            MultiClient.mode = MultiClient.Mode.AUTO
            player.team(Team.sharded)
            val leader = UnitTypes.mega.create(Team.sharded)
            leader.set(x * 8f, y * 8f)
            leader.add()
            player.unit(leader)
            leader.updateBuilding = false
            BotCoordinator.clear()
            body(leader) {
                arc.util.Time.time += 60f
                BotCoordinator.update(it)
            }
        } finally {
            BotCoordinator.clear()
            player = oldPlayer
            MultiClient.mode = oldMode
        }
    }

    private fun bot(slot: Int, type: UnitType, x: Int, y: Int): BotPlayer {
        val bot = BotPlayer(BotIdentity(slot, "Helper$slot", "", ""), FakeLink())
        val shadow = type.create(Team.sharded)
        shadow.set(x * 8f, y * 8f)
        BotPlayer::class.java.getDeclaredField("shadow").apply { isAccessible = true }.set(bot, shadow)
        return bot
    }

    private fun enemy(type: UnitType, x: Int, y: Int): Unit = type.create(Team.crux).also {
        it.set(x * 8f, y * 8f)
        it.add()
        Groups.unit.updatePhysics()
        state.teams.updateTeamStats()
    }

    @Test fun turretKnowsWhenAnEnemyItCanHitIsNear() {
        val duo = place(Blocks.duo, 10, 10) as BaseTurret.BaseTurretBuild // Range 20 tiles
        val hail = place(Blocks.hail, 12, 10) as BaseTurret.BaseTurretBuild // Only targets ground
        assertFalse(duo.enemyNear(8f * tilesize))
        enemy(UnitTypes.flare, 10, 34)
        assertTrue(duo.enemyNear(8f * tilesize)) // Out of range, but within the margin
        assertFalse(duo.enemyNear(2f * tilesize))
        assertFalse(hail.enemyNear(8f * tilesize)) // In range, but it can't hit aircraft
        enemy(UnitTypes.dagger, 10, 20)
        assertTrue(hail.enemyNear(8f * tilesize))
    }

    @Test fun onlyBotsThatCanHitTheEnemyFight() {
        place(Blocks.coreShard, 30, 30)
        withLeader(30, 30) { _, replan ->
            val horizon = bot(0, UnitTypes.horizon, 30, 30) // Bombs: ground only
            val zenith = bot(1, UnitTypes.zenith, 30, 30)
            val flare = enemy(UnitTypes.flare, 33, 30)
            assertFalse(BotCombat.canHit(UnitTypes.horizon, flare))
            assertTrue(BotCombat.canHit(UnitTypes.horizon, UnitTypes.dagger.create(Team.crux)))
            replan(Seq.with(horizon, zenith))
            assertNotEquals(BotTask.FIGHT, horizon.task)
            assertEquals(BotTask.FIGHT, zenith.task)
            assertSame(flare, zenith.target)
        }
    }

    @Test fun defendersMatchTheThreat() {
        val types = Seq.with(UnitTypes.zenith, UnitTypes.zenith, UnitTypes.zenith, UnitTypes.zenith)
        assertEquals(0, BotCombat.defenders(types, Seq()))
        assertEquals(1, BotCombat.defenders(types, Seq.with<Teamc>(UnitTypes.flare.create(Team.crux))))
        assertEquals(4, BotCombat.defenders(types, Seq.with<Teamc>(UnitTypes.reign.create(Team.crux))))
    }

    @Test fun hurtBotGetsRepairedThenWorks() {
        place(Blocks.coreShard, 30, 30)
        val site = place(Blocks.repairPoint, 20, 30)
        withLeader(30, 30) { _, replan ->
            val bot = bot(0, UnitTypes.poly, 30, 30)
            val s = bot.shadow!!
            replan(Seq.with(bot))
            assertNotEquals(BotTask.REPAIR, bot.task)
            s.health = s.maxHealth * 0.2f
            replan(Seq.with(bot))
            assertEquals(BotTask.REPAIR, bot.task)
            assertSame(site, bot.repairAt)
            s.health = s.maxHealth * 0.6f // Stays until it's nearly whole
            replan(Seq.with(bot))
            assertEquals(BotTask.REPAIR, bot.task)
            s.health = s.maxHealth
            replan(Seq.with(bot))
            assertNotEquals(BotTask.REPAIR, bot.task)
        }
    }

    @Test fun mainPlayersPlansComeBeforeRebuilds() {
        place(Blocks.coreShard, 30, 30).items.also { it.add(Items.copper, 1000); it.add(Items.lead, 1000) }
        withLeader(30, 30) { leader, replan ->
            val bot = bot(0, UnitTypes.poly, 30, 30)
            for (x in 24..36) Team.sharded.data().plans.addLast(Teams.BlockPlan(x, 25, 0.toShort(), Blocks.copperWall, null))
            replan(Seq.with(bot))
            assertEquals(BotTask.BUILD, bot.task)
            assertTrue(bot.assigned.size > 4)
            leader.plans.addLast(BuildPlan(30, 40, 0, Blocks.copperWall)) // Farther than the rebuilds
            replan(Seq.with(bot))
            assertEquals(40, bot.assigned.first().y)
        }
    }

    @Test fun noRebuildingUnderFire() {
        place(Blocks.coreShard, 30, 30).items.add(Items.copper, 1000)
        withLeader(30, 30) { _, replan ->
            val bot = bot(0, UnitTypes.poly, 30, 30)
            Team.sharded.data().plans.addLast(Teams.BlockPlan(30, 18, 0.toShort(), Blocks.copperWall, null))
            replan(Seq.with(bot))
            assertEquals(1, bot.assigned.size)
            enemy(UnitTypes.fortress, 30, 10).also { replan(Seq.with(bot)) }.remove() // Can't hit a flying bot
            assertEquals(1, bot.assigned.size)
            val enemy = enemy(UnitTypes.scepter, 30, 10)
            replan(Seq.with(bot))
            assertTrue(bot.assigned.isEmpty)
            enemy.remove()
            state.teams.updateTeamStats()
            replan(Seq.with(bot))
            assertEquals(1, bot.assigned.size)
        }
    }

    @Test fun neededItems() {
        assertEquals(15, BuildReadiness.needed(100, 1f, 0f, 15))
        assertEquals(50, BuildReadiness.needed(100, 1f, 0.5f, 60))
        assertEquals(1, BuildReadiness.needed(100, 1f, 1f, 15))
        assertEquals(0, BuildReadiness.needed(100, 0f, 0f, 15))
    }
}
