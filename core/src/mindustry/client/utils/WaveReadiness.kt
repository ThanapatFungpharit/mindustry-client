package mindustry.client.utils

import arc.*
import arc.math.*
import arc.math.geom.*
import arc.struct.*
import arc.util.*
import mindustry.Vars.*
import mindustry.ai.*
import mindustry.core.*
import mindustry.entities.*
import mindustry.game.EventType.*
import mindustry.game.*
import mindustry.gen.*
import mindustry.type.*
import mindustry.world.blocks.defense.turrets.*
import mindustry.world.meta.*

/**
 * Compares the coming waves with the turrets along the way. For every route from a spawn to the core it adds up the damage
 * the turrets can deal while a unit walks through their range, and compares that with the wave's health. It's an estimate:
 * it assumes every shot hits and ignores units, walls, healing and losses, so it's best at finding plain gaps in the defense.
 */
object WaveReadiness {
    enum class Gap { NO_AIR, NO_GROUND, WEAK }

    class Threat(@JvmField val group: SpawnGroup, @JvmField val type: UnitType, @JvmField val count: Int, @JvmField val health: Float)
    /** A way from a spawn to the core. [costType] is the [Pathfinder] cost of the units using it, [Pathfinder.costNone] for flying. */
    class Route(@JvmField val spawn: Int, @JvmField val fromCore: Boolean, @JvmField val costType: Int, @JvmField val points: FloatSeq) {
        val flying get() = costType == Pathfinder.costNone
        val x get() = World.toTile(points[0])
        val y get() = World.toTile(points[1])
    }
    class Gun(@JvmField val x: Float, @JvmField val y: Float, @JvmField val range: Float, @JvmField val dps: Float, @JvmField val hit: Float, @JvmField val air: Boolean, @JvmField val ground: Boolean)
    class Warning(@JvmField val wave: Int, @JvmField val route: Route, @JvmField val gap: Gap, @JvmField val load: Float) {
        fun describe(): String = Core.bundle.format("client.waves." + gap.name.lowercase(), wave, route.x, route.y, Strings.autoFixed(load * 100f, 0))
        val key get() = Triple(route.spawn, route.costType, gap)
    }
    class Report(@JvmField val wave: Int, @JvmField val threats: Seq<Threat>, @JvmField val worst: Float, @JvmField val warnings: Seq<Warning>)

    /** Distance between the points of a route. */
    private const val STEP = tilesize * 2f
    private const val INTERVAL = 10 * 60f

    private val timer = Interval()
    private val warned = HashSet<Triple<Int, Int, Gap>>()
    private var current: Warning? = null

    fun init() {
        Events.on(WorldLoadEvent::class.java) { warned.clear(); current = null }
    }

    private fun applies() = state.isGame && player != null && state.rules.waves && state.rules.spawns.any() &&
        player.team() != state.rules.waveTeam && player.team().data().hasCore()

    /** What spawns at each spawn when the wave counter shows [wave]; the spawner counts from 0. */
    fun threats(wave: Int): Seq<Threat> {
        val out = Seq<Threat>()
        for (group in state.rules.spawns) {
            val type = group.type ?: continue
            val count = group.getSpawned(wave - 1)
            if (count <= 0) continue
            val team = group.team ?: state.rules.waveTeam
            val health = type.health * state.rules.unitHealth(team) * (group.effect?.healthMultiplier ?: 1f) + group.getShield(wave - 1)
            out.add(Threat(group, type, count, health))
        }
        return out
    }

    /** Seconds' worth of [gun]'s damage against [armor], as a share of its nominal damage. */
    fun armorFactor(hit: Float, armor: Float) = if (hit <= 0f) 1f else Damage.applyArmor(hit, armor) / hit

    /** The length of [route] inside [gun]'s range, in world units. */
    fun exposure(route: FloatSeq, gun: Gun): Float {
        var n = 0
        for (i in 0 until route.size - 1 step 2) if (Mathf.within(gun.x, gun.y, route[i], route[i + 1], gun.range)) n++
        return n * STEP
    }

    /** The share of the turrets' damage it takes to stop [threats] on [route]: above 1 they get through, infinite when nothing can hit some of them. */
    fun load(route: Route, threats: Seq<Threat>, guns: Seq<Gun>, exposures: FloatArray): Float {
        var sum = 0f
        for (t in threats) {
            val speed = Math.max(t.type.speed * 60f, 1f)
            var damage = 0f
            for (i in 0 until guns.size) {
                val gun = guns[i]
                if (if (route.flying) !gun.air else !gun.ground) continue
                damage += gun.dps * armorFactor(gun.hit, t.type.armor) * exposures[i] / speed
            }
            if (damage <= 0f) return Float.POSITIVE_INFINITY
            sum += t.count * t.health / damage
        }
        return sum
    }

    private fun guns(): Seq<Gun> {
        val out = Seq<Gun>()
        for (b in player.team().data().buildings) {
            if (b !is BaseTurret.BaseTurretBuild) continue
            val dps = b.estimateDps()
            if (dps <= 0f || dps.isNaN()) continue
            val bullet = (b as? Turret.TurretBuild)?.peekAmmo()
            out.add(Gun(b.x, b.y, b.range(), dps, bullet?.let { it.damage + it.splashDamage } ?: 0f, b.targetAir(), b.targetGround()))
        }
        return out
    }

    private fun routes(costTypes: IntSet): Seq<Route> {
        val out = Seq<Route>()
        val spawns = spawner.spawns
        val iterator = costTypes.iterator()
        while (iterator.hasNext) {
            val cost = iterator.next()
            var index = 0
            if (cost == Pathfinder.costNone) spawner.eachFlyerSpawn { x, y ->
                val i = index++
                val target = Geometry.findClosest(x, y, indexer.getEnemy(state.rules.waveTeam, BlockFlag.core)) ?: return@eachFlyerSpawn
                val points = FloatSeq()
                val steps = Math.max(Mathf.ceil(Mathf.dst(x, y, target.x, target.y) / STEP), 1)
                for (s in 0..steps) points.add(Mathf.lerp(x, target.x, s / steps.toFloat()), Mathf.lerp(y, target.y, s / steps.toFloat()))
                out.add(Route(if (i < spawns.size) spawns[i].pos() else -1, i >= spawns.size, cost, points))
            } else spawner.eachGroundSpawn { x, y ->
                val i = index++
                val tile = world.tile(x, y) ?: return@eachGroundSpawn
                groundRoute(tile, cost)?.let { out.add(Route(tile.pos(), i >= spawns.size, cost, it)) }
            }
        }
        return out
    }

    /** Follows the flow field the enemies follow. @return null when it doesn't lead to a core (yet: fields are computed in the background) */
    private fun groundRoute(start: mindustry.world.Tile, cost: Int): FloatSeq? {
        val field = pathfinder.getField(state.rules.waveTeam, cost, Pathfinder.fieldCore)
        if (!field.hasCompleteWeights()) return null
        val points = FloatSeq()
        var tile = start
        var steps = 0
        val max = world.width() * world.height()
        while (steps < max) {
            if (steps++ % 2 == 0) points.add(tile.worldx(), tile.worldy()) // One point every STEP, about
            val next = pathfinder.getTargetTile(tile, field) ?: break
            if (next === tile) break
            tile = next
        }
        val core = Geometry.findClosest(tile.worldx(), tile.worldy(), indexer.getEnemy(state.rules.waveTeam, BlockFlag.core)) ?: return null
        return points.takeIf { tile.within(core, core.hitSize() / 2f + tilesize * 4f) }
    }

    /** Checks the next [count] waves. */
    fun analyze(count: Int): Seq<Report> {
        val out = Seq<Report>()
        if (!applies()) return out
        val first = Math.max(state.wave, 1)
        val waves = (first until first + count).map { it to threats(it) }
        val costs = IntSet()
        for ((_, threats) in waves) for (t in threats) costs.add(t.type.flowfieldPathType)
        val routes = routes(costs)
        val guns = guns()
        val exposures = Array(routes.size) { r -> FloatArray(guns.size) { exposure(routes[r].points, guns[it]) } }
        for ((wave, threats) in waves) {
            val warnings = Seq<Warning>()
            var worst = 0f
            for (r in 0 until routes.size) {
                val route = routes[r]
                val on = threats.select { it.type.flowfieldPathType == route.costType && (it.group.spawn == -1 || it.group.spawn == route.spawn ||
                    (route.fromCore && !spawner.spawns.contains { s -> s.pos() == it.group.spawn })) }
                if (on.isEmpty) continue
                val load = load(route, on, guns, exposures[r])
                worst = Math.max(worst, load)
                if (load > 1f) warnings.add(Warning(wave, route, if (!load.isInfinite()) Gap.WEAK else if (route.flying) Gap.NO_AIR else Gap.NO_GROUND, load))
            }
            out.add(Report(wave, threats, worst, warnings))
        }
        return out
    }

    fun update() {
        if (!Core.settings.getBool("wavewarnings") || !applies() || state.rules.pvp) {
            current = null
            return
        }
        if (!timer.get(INTERVAL)) return
        val found = analyze(Core.settings.getInt("wavewarnings-ahead", 10)).flatMap { it.warnings }
        current = found.firstOrNull()
        val keys = found.map { it.key }.toSet()
        warned.retainAll(keys) // A gap that was closed and opens again is worth another warning
        val new = found.firstOrNull { it.key !in warned } ?: return
        warned.addAll(keys)
        ui.chatfrag.addMsg(new.describe()).findCoords()
    }

    /** The most urgent warning, for the HUD. */
    fun hudLine() = current?.describe()

    /** The table for `!waves`. */
    fun describe(count: Int): String {
        val reports = analyze(count)
        if (reports.isEmpty) return Core.bundle.get("client.waves.none")
        return buildString {
            append(Core.bundle.get("client.waves.header"))
            for (r in reports) {
                append("\n[accent]").append(r.wave).append("[]: ")
                if (r.threats.isEmpty) { append("[lightgray]-[]"); continue }
                val counts = OrderedMap<UnitType, Int>()
                for (t in r.threats) counts.put(t.type, counts.get(t.type, 0) + t.count)
                for (e in counts) append(e.value).append(if (e.key.hasEmoji()) e.key.emoji() else " " + e.key.localizedName).append(' ')
                append("[lightgray](").append(mindustry.core.UI.formatAmount(r.threats.sumOf { (it.health * it.count).toDouble() }.toLong())).append(" hp)[] ")
                append(if (r.warnings.isEmpty) "[lime]${Strings.autoFixed(r.worst * 100f, 0)}%[]" else r.warnings.first().let { if (it.gap == Gap.WEAK) "[scarlet]${Strings.autoFixed(it.load * 100f, 0)}%[]" else Core.bundle.get("client.waves.short." + it.gap.name.lowercase()) })
            }
        }
    }
}
