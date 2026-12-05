package mindustry.client.multiclient

import arc.math.geom.*
import arc.struct.*
import mindustry.Vars.*
import mindustry.client.navigation.*
import mindustry.game.*
import mindustry.gen.*
import mindustry.type.*
import mindustry.world.blocks.defense.turrets.BaseTurret.*

/**
 * Where enemies can hit a bot, as circles of their fire range. Built from the main client's world, once per re-plan and
 * per bot unit type, since what is dangerous depends on the bot: a turret that only targets air is no threat to a ground
 * unit, and weak enemies are ignored by sturdy units (the same rule the client's navigation uses).
 */
object BotThreats {
    /** Kept between a bot and the edge of a threat's range. */
    private const val MARGIN = 2f * tilesize
    /** Extra room around enemy units, which move. */
    private const val UNIT_MARGIN = 3f * tilesize

    private val byType = IntMap<Seq<Circle>>()
    private val tmpBuilds = Seq<Building>()

    /** Forget the cached threats; called on every re-plan, as enemies move and turrets run out of ammo. */
    fun refresh() = byType.clear()

    /** Whether a unit of [type] counts as flying for enemy targeting. Mechs hover while traveling, so they do too. */
    fun flies(type: UnitType) = type.flying || type.canBoost

    fun get(type: UnitType): Seq<Circle> {
        val air = flies(type)
        val key = type.id * 2 + if (air) 1 else 0
        byType.get(key)?.let { return it }
        val out = Seq<Circle>()
        val pad = type.hitSize / 2f + MARGIN

        for (data in state.teams.present) {
            if (data.team === player.team() || data.team === Team.derelict) continue
            tmpBuilds.clear()
            data.turretTree?.getObjects(tmpBuilds)
            for (b in tmpBuilds) {
                if (b !is BaseTurretBuild || !b.canShoot()) continue
                if (if (air) b.targetAir() else b.targetGround()) out.add(Circle(b.x, b.y, b.range() + pad))
            }
            for (u in data.units) {
                if (u.dead || !u.canShoot() || TurretPathfindingEntity.ignoreDamageSource(type, u)) continue
                var range = 0f
                for (w in u.type.weapons) {
                    if (if (air) w.bullet.collidesAir else w.bullet.collidesGround) range = Math.max(range, w.bullet.range)
                }
                if (range > 0f) out.add(Circle(u.x, u.y, Math.max(24f, range) + pad + UNIT_MARGIN))
            }
        }
        // Enemy drop zones kill units that stand in them when a wave spawns
        if (state.rules.waves && state.hasSpawns()) {
            spawner.spawns.each { out.add(Circle(it.worldx(), it.worldy(), state.rules.dropZoneRadius + pad)) }
        }
        byType.put(key, out)
        return out
    }

    /** The threat covering ([x], [y]), if any. */
    fun at(threats: Seq<Circle>, x: Float, y: Float): Circle? = threats.find { it.contains(x, y) }
}
