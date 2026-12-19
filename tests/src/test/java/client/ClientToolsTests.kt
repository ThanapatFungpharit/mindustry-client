package client

import arc.*
import arc.files.*
import arc.math.geom.*
import arc.struct.*
import arc.util.*
import mindustry.Vars.*
import mindustry.ai.*
import mindustry.client.antigrief.*
import mindustry.client.multiclient.*
import mindustry.client.utils.*
import mindustry.content.*
import mindustry.entities.units.*
import mindustry.game.*
import mindustry.gen.*
import mindustry.type.*
import mindustry.world.*
import mindustry.world.blocks.defense.turrets.*
import org.junit.jupiter.api.*
import org.junit.jupiter.api.Assertions.*
import test.ApplicationTests

/** Starvation finder, forecasts, turret feeding, wave readiness, ratios, schematic checks, Seer, grief detection and bot zones. */
class ClientToolsTests {
    companion object {
        private var oldBundle: I18NBundle? = null

        @BeforeAll @JvmStatic fun launch() {
            ApplicationTests.launchApplication(false)
            oldBundle = Core.bundle
            Core.bundle = I18NBundle.createBundle(Fi("bundles/bundle"), java.util.Locale.ENGLISH) // To check the real texts
        }

        @AfterAll @JvmStatic fun restore() { Core.bundle = oldBundle }
    }

    @BeforeEach fun setup() {
        logic.reset()
        world.beginMapLoad()
        world.resize(80, 80).fill()
        for (x in 40..44) world.tile(x, 30).apply { setFloor(Blocks.stone.asFloor()); setOverlay(Blocks.oreCopper) }
        world.endMapLoad()
        state.rules = Rules()
        TransferPlanner.clear()
        AutoTransfer.loadSettings()
    }

    private fun place(block: Block, x: Int, y: Int, rotation: Int = 0): Building {
        world.tile(x, y).setBlock(block, Team.sharded, rotation)
        return world.build(x, y)
    }

    // Starvation finder

    @Test fun idleForLackOfItem() {
        val smelter = place(Blocks.siliconSmelter, 10, 10)
        smelter.power.status = 1f
        val d = StarvationFinder.diagnose(smelter)!!
        assertEquals(StarvationFinder.Reason.NO_ITEM, d.reason)
        assertEquals(StarvationFinder.Reason.NOT_SUPPLIED, StarvationFinder.trace(d).reason)
        assertSame(smelter, StarvationFinder.trace(d).build)
    }

    @Test fun suppliedFactoryLacksPower() {
        val smelter = place(Blocks.siliconSmelter, 10, 10)
        smelter.items.add(Items.coal, 5)
        smelter.items.add(Items.sand, 5)
        smelter.power.status = 0f
        val d = StarvationFinder.diagnose(smelter)!!
        assertEquals(StarvationFinder.Reason.NO_POWER, d.reason)
        assertEquals(StarvationFinder.Reason.NO_GENERATOR, StarvationFinder.trace(d).reason)
        smelter.power.status = 1f
        assertNull(StarvationFinder.diagnose(smelter))
    }

    @Test fun fullFactoryIsNotStarved() {
        val press = place(Blocks.graphitePress, 10, 10)
        press.items.add(Items.graphite, press.block.itemCapacity)
        assertEquals(StarvationFinder.Reason.OUTPUT_FULL, StarvationFinder.diagnose(press)!!.reason)
    }

    @Test fun tracesThroughConveyorsToTheFactoryAtFault() {
        // The press would deliver graphite, but has no coal itself
        val press = place(Blocks.graphitePress, 10, 10) // covers 10..11
        for (x in 12..15) place(Blocks.conveyor, x, 10)
        val consumer = place(Blocks.siliconCrucible, 17, 10)
        val root = StarvationFinder.trace(StarvationFinder.Diagnosis(consumer, StarvationFinder.Reason.NO_ITEM, Items.graphite))
        assertSame(press, StarvationFinder.diagnose(press)!!.build)
        assertEquals(Items.coal, root.content)
        assertSame(press, root.build)
        assertEquals(StarvationFinder.Reason.NOT_SUPPLIED, root.reason)
    }

    @Test fun emptyTurretHasNoAmmo() {
        val duo = place(Blocks.duo, 10, 10)
        assertEquals(StarvationFinder.Reason.NO_AMMO, StarvationFinder.diagnose(duo)!!.reason)
        duo.handleItem(null, Items.copper)
        assertNull(StarvationFinder.diagnose(duo))
    }

    @Test fun poweredTurretWithAmmoButNoPower() {
        val foreshadow = place(Blocks.foreshadow, 20, 20)
        foreshadow.handleItem(null, Items.surgeAlloy)
        repeat(40) { foreshadow.handleItem(null, Items.surgeAlloy) }
        foreshadow.power.status = 0f
        assertEquals(StarvationFinder.Reason.NO_POWER, StarvationFinder.diagnose(foreshadow)!!.reason)
    }

    @Test fun everyTextExists() {
        for (r in StarvationFinder.Reason.entries) assertTrue(Core.bundle.has("client.starvation.reason." + r.name.lowercase()), r.name)
        for (g in WaveReadiness.Gap.entries) assertTrue(Core.bundle.has("client.waves." + g.name.lowercase()) && Core.bundle.has("client.waves.short." + g.name.lowercase()), g.name)
        for (k in GriefAlerts.Kind.entries) assertTrue(Core.bundle.has("client.griefalert." + k.name.lowercase()) && Core.bundle.has("client.seer.action.mass" + k.name.lowercase()), k.name)
        for (a in listOf("reactor", "config", "proclinks")) assertTrue(Core.bundle.has("client.seer.action.$a"), a)
    }

    // Core forecast

    @Test fun forecastsWhenTheCoreRunsOutOrFills() {
        assertEquals(-120f, CoreRates.secondsLeft(200, -100f, 4000), 0.01f)
        assertEquals(180f, CoreRates.secondsLeft(1000, 1000f, 4000), 0.01f)
        assertTrue(CoreRates.secondsLeft(1000, 0f, 4000).isNaN())
        assertTrue(CoreRates.secondsLeft(4000, 50f, 4000).isNaN())
        assertEquals("2:05", CoreRates.clock(124.2f))
        assertEquals("1:00", CoreRates.clock(59.5f))
    }

    // Feeding turrets

    private class FakeActor(val unit: mindustry.gen.Unit) : AutoTransfer.Actor {
        override fun unit() = unit
        override fun canAct() = true
        override val deposits = DepositLimiter()
        override fun requestItem(build: Building, item: Item, amount: Int) {
            val n = minOf(amount, build.items[item], unit.maxAccepted(item))
            build.items.remove(item, n)
            unit.addItem(item, n)
        }
        override fun transferInventory(build: Building) {
            val n = build.acceptStack(unit.item(), unit.stack.amount, unit)
            build.handleStack(unit.item(), n, unit)
            unit.stack.amount -= n
        }
    }

    @Test fun feedsFarTurretFromCore() {
        val core = place(Blocks.coreShard, 10, 10)
        core.items.add(Items.graphite, 1000)
        val duo = place(Blocks.duo, 70, 70) as ItemTurret.ItemTurretBuild
        val unit = UnitTypes.mega.create(Team.sharded)
        unit.set(core)
        val feeder = TurretFeeder(FakeActor(unit))
        val turrets = Seq.with(duo)
        assertSame(core, feeder.update(turrets))
        assertEquals(Items.graphite, unit.stack.item)
        assertTrue(unit.stack.amount > 0)
        assertSame(duo, feeder.update(turrets)) // Too far to deposit yet
        assertEquals(0, duo.totalAmmo)
        unit.set(duo)
        Thread.sleep(700) // It waits for the server to answer the withdrawal
        feeder.update(turrets)
        assertTrue(TurretFeeder.fill(duo) >= TurretFeeder.REFILL_BELOW)
        Thread.sleep(700)
        if (unit.stack.amount > 0) { // The rest goes back
            assertSame(core, feeder.update(turrets))
            unit.set(core)
            feeder.update(turrets)
        }
        assertNull(feeder.update(turrets))
    }

    @Test fun suggestsMuchBetterAmmoOnly() {
        val duo = place(Blocks.duo, 10, 10) as ItemTurret.ItemTurretBuild
        assertNull(AmmoOverlay.betterAmmo(duo) { true }) // Empty: that's low, not poor
        duo.handleItem(null, Items.copper)
        assertNull(AmmoOverlay.betterAmmo(duo) { it == Items.copper })
        val types = (duo.block as ItemTurret).ammoTypes
        fun dps(item: Item) = types[item].let { it.estimateDPS() * it.reloadMultiplier }
        for (item in types.keys().toSeq()) assertEquals(dps(item) > dps(Items.copper) * 1.6f, AmmoOverlay.betterAmmo(duo) { it == item } != null, item.name)
    }

    // Wave readiness

    private fun route(cost: Int) = WaveReadiness.Route(-1, false, cost, FloatSeq().apply { for (i in 0..50) add(i * 16f, 0f) })
    private fun threat(type: UnitType, count: Int) = Seq.with(WaveReadiness.Threat(SpawnGroup(type), type, count, type.health))

    @Test fun airNeedsAntiAir() {
        val gun = WaveReadiness.Gun(400f, 0f, 100f, 50f, 20f, false, true)
        val guns = Seq.with(gun)
        val ground = route(Pathfinder.costGround)
        val air = route(Pathfinder.costNone)
        val exposure = floatArrayOf(WaveReadiness.exposure(ground.points, gun))
        assertTrue(exposure[0] in 180f..220f)
        assertTrue(WaveReadiness.load(air, threat(UnitTypes.flare, 1), guns, exposure).isInfinite())
        val one = WaveReadiness.load(ground, threat(UnitTypes.dagger, 1), guns, exposure)
        assertTrue(one > 0f && one.isFinite())
        assertEquals(one * 10f, WaveReadiness.load(ground, threat(UnitTypes.dagger, 10), guns, exposure), one * 0.01f)
    }

    @Test fun armorReducesWeakHits() {
        assertEquals(0.5f, WaveReadiness.armorFactor(20f, 10f), 0.001f)
        assertEquals(1f, WaveReadiness.armorFactor(20f, 0f), 0.001f)
        assertTrue(WaveReadiness.armorFactor(5f, 50f) > 0f)
    }

    @Test fun waveNumbersMatchTheSpawner() {
        state.rules.spawns = Seq.with(SpawnGroup(UnitTypes.flare).apply { begin = 4; end = 4; unitAmount = 3 })
        assertTrue(WaveReadiness.threats(4).isEmpty)
        assertEquals(3, WaveReadiness.threats(5).first().count) // Spawns while the counter shows 5
    }

    // Ratio calculator

    @Test fun ratiosGoDownToOres() {
        val smelter = Blocks.siliconSmelter as mindustry.world.blocks.production.GenericCrafter
        val perSecond = RatioCalculator.output(smelter, Items.silicon)
        val plan = RatioCalculator.solve(Items.silicon, perSecond * 2f) { if (it == Items.silicon) smelter else RatioCalculator.defaultSource(it) }
        assertEquals(2f, plan.steps.first().count, 0.001f)
        val sand = plan.steps.first { it.item == Items.sand }
        assertEquals(2 * 2 * 60f / smelter.craftTime, sand.rate, 0.001f)
        assertNotNull(sand.block)
        assertTrue(plan.power >= smelter.consPower.usage * 60f * 2f)
    }

    @Test fun everyItemHasAFinitePlan() {
        for (item in content.items()) for (step in RatioCalculator.solve(item, 1f).steps) assertTrue(step.rate.isFinite() && step.count.isFinite(), item.name)
        assertFalse(Items.silicon in RatioCalculator.minable)
        assertTrue(Items.copper in RatioCalculator.minable)
    }

    // Schematic check

    @Test fun schematicFindsWhatIsMissing() {
        val core = place(Blocks.coreShard, 10, 10)
        state.rules.bannedBlocks.add(Blocks.graphitePress)
        val result = SchematicCheck.analyze(listOf(Pair(Blocks.siliconSmelter, null), Pair(Blocks.graphitePress, null), Pair(Blocks.unloader, Items.sand)), core)
        assertTrue(result.missing.contains { it.item == Items.lead })
        assertTrue(result.power < 0f)
        assertEquals(listOf(Blocks.graphitePress), result.banned.toList())
        assertEquals(listOf(Items.coal), result.inputs.toList()) // The unloader brings the sand
        state.rules.infiniteResources = true
        assertTrue(SchematicCheck.analyze(listOf(Pair(Blocks.siliconSmelter, null)), core).missing.isEmpty)
    }

    // Antigrief

    @Test fun countsWithinTheWindowOnly() {
        val count = GriefAlerts.SlidingCount(1000)
        assertEquals(2, count.add(0, 2))
        assertEquals(5, count.add(900, 3))
        assertEquals(4, count.add(1500, 1))
        assertEquals(1, count.add(9000, 1))
    }

    @Test fun seerKeepsATimeline() {
        Core.settings.put("seer-enabled", true)
        try {
            Seer.players.clear()
            val griefer = Player.create()
            repeat(3) { Seer.record(griefer, "config", 2f, 5, 6) }
            Seer.record(griefer, "config", 1f, 9, 9)
            val data = Seer.players.first()
            assertEquals(7f, data.score, 0.001f)
            assertEquals(2, data.events.size) // Repeats on one tile are one entry
            assertEquals(3, data.events.first().count)
            repeat(1000) { Seer.record(griefer, "config", 0f, it, 0) }
            assertTrue(data.events.size <= 300)
        } finally {
            Core.settings.remove("seer-enabled")
            Seer.players.clear()
        }
    }

    @Test fun reactorCountsOnceNotPerBuildStep() {
        Core.settings.put("seer-enabled", true)
        try {
            Seer.players.clear()
            val griefer = Player.create()
            repeat(100) { Seer.thoriumReactor(griefer, 5f) }
            assertEquals(8f, Seer.players.first().score, 0.001f)
        } finally {
            Core.settings.remove("seer-enabled")
            Seer.players.clear()
        }
    }

    // Death report

    @Test fun deathReportSumsSources() {
        val hits = Seq.with(DeathReport.Hit(0, "Duo", 30f), DeathReport.Hit(1, "Lancer", 100f), DeathReport.Hit(2, "Duo", 70f))
        val text = DeathReport.describe("Alpha", 3, 4, hits, listOf("Ripple (1, 2)"))
        assertEquals(1, "Lancer".toRegex().findAll(text).count())
        assertTrue(text.contains("50%"))
        assertTrue(text.contains("Ripple (1, 2)"))
    }

    // Bot zones

    @Test fun zonesSurviveSaving() {
        BotZones.clear()
        BotZones.set(0, BotZone(ZoneRole.FEED, 10, 20, 15))
        BotZones.set(2, BotZone(ZoneRole.GUARD, 1, 2, 3))
        val text = BotZones.encode()
        BotZones.clear()
        BotZones.decode(text)
        assertEquals(text, BotZones.encode())
        BotZones.decode("0,nonsense,1,2,3;99,feed,1,2,3;1,feed,x,2,3;;1,rebuild,4,5,9999")
        assertEquals("1,rebuild,4,5,${BotZones.MAX_RADIUS}", BotZones.encode())
        BotZones.clear()
    }
}
