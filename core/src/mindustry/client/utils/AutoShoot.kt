package mindustry.client.utils

import arc.*
import arc.func.*
import arc.math.*
import arc.struct.*
import mindustry.*
import mindustry.ai.*
import mindustry.client.*
import mindustry.content.*
import mindustry.entities.*
import mindustry.entities.bullet.*
import mindustry.gen.*
import mindustry.gen.Unit
import mindustry.input.*
import mindustry.type.*
import mindustry.world.*
import mindustry.world.blocks.*
import mindustry.world.blocks.defense.*
import mindustry.world.blocks.defense.turrets.*
import mindustry.world.blocks.power.*
import mindustry.world.blocks.sandbox.LiquidSource.*

private var target: Teamc? = null
private var hadTarget = false
/** Frame on which auto-target last took over the aim; used by [CombatOverlays] to draw the real aim instead of the mouse. */
var autoAimFrame = -1L
    private set
/** What auto-target is shooting at right now, or null when it isn't aiming. Helper bots lead this target themselves. */
val autoShootTarget: Teamc? get() = target.takeIf { Core.graphics.frameId - autoAimFrame <= 1 }
/** A new target must score this much better than the current one before we switch, to avoid flicking between targets. */
private const val SWITCH_MARGIN = .2f
/** How far beyond our range we look for approaching enemies to pre-fire at, as a fraction of our range. */
private const val PREFIRE_SEARCH = .6f
private val blockMul = ObjectFloatMap<Block>().putAll(
    Blocks.itemSource, 2f,
    Blocks.liquidSource, 3f, // lower priority because things generally don't need liquid to run

    // likely to be touching a turret or something FINISHME: Erekir blocks, why not just use instanceof
    Blocks.router, 4f,
    Blocks.overflowGate, 4f,
    Blocks.underflowGate, 4f,
    Blocks.sorter, 4f,
    Blocks.invertedSorter, 4f,
    Blocks.liquidRouter, 5f,

    Blocks.mender, 3f, // Can be 1 shot
    Blocks.mendProjector, 6f,
    Blocks.forceProjector, 6f,
)

fun autoShoot() {
    if (!Core.settings.getBool("autotarget") || Vars.state.isMenu || Vars.state.isEditor) return
    val unit = Vars.player.unit()
    if (((unit as? BlockUnitUnit)?.tile() as? ControlBlock)?.shouldAutoTarget() == false) return
    if (unit.activelyBuilding()) return
    if (unit.mining()) return
    val type = unit.type ?: return
    val targetBuild = target as? Building
    val validHealTarget = Vars.player.unit().type.canHeal && targetBuild?.isValid == true && target?.team() == unit.team && targetBuild.damaged() && target?.within(unit, unit.range()) == true

    val bullet = aimBullet(unit)
    val prefire = Core.settings.getBool("autotarget-prefire")
    val stillInReach = (target as? Unit)?.let { !Units.invalidateTarget(it, unit, Float.MAX_VALUE) && inReach(unit, it, bullet, prefire) } ?: false

    if ((hadTarget && target == null || target != null && !stillInReach && Units.invalidateTarget(target, unit, unit.range())) && !validHealTarget) { // Invalidate target
        val desktopInput = Vars.control.input as? DesktopInput
        Vars.player.shooting = Core.input.keyDown(Binding.select) && !Core.scene.hasMouse() && (desktopInput == null || desktopInput.shouldShoot)
        target = null
        hadTarget = false
    }

    if (target == null || Client.timer.get(2, 6f)) { // Acquire target FINISHME: Heal allied units?
        if (type.canAttack) {
            target = bestUnitTarget(unit, bullet, prefire, target as? Unit)
        }
        if (type.canHeal && target == null) {
            target = Units.findDamagedTile(Vars.player.team(), Vars.player.x, Vars.player.y)
            if (target != null && !unit.within(target, if (type.hasWeapons()) unit.range() + 4 + (target as Building).hitSize()/2f else 0f)) target = null
        }

        if (target == null && (type == UnitTypes.block || type.canAttack)) {
            target =
                if (CustomMode.flood()) Units.findEnemyTile(Vars.player.team(), Vars.player.x, Vars.player.y, unit.range()) { type.targetGround } // Shoot buildings in flood because why not
                else Vars.indexer.findEnemyTile(Vars.player.team(), Vars.player.x, Vars.player.y, unit.range(), true) { it is ShockMine.ShockMineBuild }
        }
        if (!CustomMode.flood() && (unit as? BlockUnitc)?.tile()?.block == Blocks.foreshadow) {
            val amount = unit.range() * 2 + 1
            var closestScore = Float.POSITIVE_INFINITY

            circle(Vars.player.tileX(), Vars.player.tileY(), unit.range()) { tile ->
                tile ?: return@circle
                if (tile.team() == Vars.player.team()) return@circle
                val block = tile.block()
                val scoreMul = when {
                    block == Blocks.air -> 10f // Most blocks are air, checking for air first should be slightly faster
                    // do NOT shoot power voided networks
                    (tile.build?.power?.graph?.getPowerBalance() ?: 0f) <= -1e12f -> 1000f
                    // otherwise nodes are good to shoot
                    block == Blocks.powerSource -> 0f
                    block is PowerNode -> if (tile.build.power.status < .9) 2f else 1f

                    block == Blocks.liquidSource && (tile.build as LiquidSourceBuild).config() == Liquids.oil -> 1f

                    block is BaseTurret -> 7f

                    else -> blockMul.get(block, 9f) // Map is faster
                }

                var score = Astar.manhattan.cost(tile.x.toInt(), tile.y.toInt(), Vars.player.tileX(), Vars.player.tileY())
                score += scoreMul * amount * if (tile.build?.proximity?.contains { it is BaseTurret.BaseTurretBuild } == true) 1F else 1.3F

                if (score < closestScore) {
                    target = tile.build
                    closestScore = score
                }
            }
        }
    }

    if (target != null) { // Shoot at target
        val intercept = if (bullet == null || bullet.speed <= 0f || type.weapons.contains { !it.predictTarget }) target!! else Predict.intercept(unit, target, bullet)
        val boosting = unit is Mechc && unit.isFlying()

        Vars.player.mouseX = intercept.x
        Vars.player.mouseY = intercept.y
        Vars.player.shooting = !boosting

        if (type.omniMovement && Vars.player.shooting && type.hasWeapons() && type.faceTarget && !boosting) { // Rotate towards enemy
            unit.lookAt(Vars.player.mouseX, Vars.player.mouseY)
        }

        unit.aim(Vars.player.mouseX, Vars.player.mouseY)
        unit.controlWeapons(true, Vars.player.shooting)
        hadTarget = true
        autoAimFrame = Core.graphics.frameId
    }
}

/**
 * Auto-target for a unit other than the player's (helper bots): the same choice of enemy as [autoShoot], made from the
 * unit's own position, range and weapons. Keeps [current] while it is still the right choice. It doesn't aim or shoot:
 * see [autoAimFor].
 */
fun autoTargetFor(unit: Unit, current: Teamc?): Teamc? {
    val type = unit.type
    if (!type.canAttack) return null
    val prefire = Core.settings.getBool("autotarget-prefire")
    bestUnitTarget(unit, aimBullet(unit), prefire, current as? Unit)?.let { return it }
    if (current is Building && current.isValid && !Units.invalidateTarget(current, unit, unit.range())) return current
    return if (CustomMode.flood()) Units.findEnemyTile(unit.team, unit.x, unit.y, unit.range()) { type.targetGround }
        else Vars.indexer.findEnemyTile(unit.team, unit.x, unit.y, unit.range(), true) { it is ShockMine.ShockMineBuild }
}

/**
 * Repair auto-target for a unit other than the player's (helper bots): the nearest damaged building of its team within its
 * range, like [autoShoot] picks, skipping the ones [taken] says someone else is repairing already, so that several healers
 * spread out. Keeps [current] while it still needs repair and is in range.
 */
fun autoHealTargetFor(unit: Unit, current: Building?, taken: Boolf<Building>): Building? {
    if (!unit.type.canHeal || !unit.hasWeapons()) return null
    val inRange = { b: Building -> unit.within(b, unit.range() + 4f + b.hitSize() / 2f) }
    if (current != null && current.isValid && current.team == unit.team && current.damaged() && inRange(current) && !taken.get(current)) return current
    var best: Building? = null
    var bestDst = Float.MAX_VALUE
    for (b in Vars.indexer.getDamaged(unit.team)) {
        if (!b.isValid || !inRange(b) || taken.get(b)) continue
        val dst = b.dst2(unit)
        if (dst < bestDst) { bestDst = dst; best = b }
    }
    return best
}

/** Where [unit] should aim to hit [target]: ahead of a moving target with the unit's main bullet, like [autoShoot] does. */
fun autoAimFor(unit: Unit, target: Teamc): arc.math.geom.Position {
    val bullet = aimBullet(unit)
    return if (bullet == null || bullet.speed <= 0f || unit.type.weapons.contains { !it.predictTarget }) target
        else Predict.intercept(unit, target, bullet)
}

/** The bullet our main gun fires: the controlled turret's current ammo, or the highest dps weapon's bullet. */
private fun aimBullet(unit: Unit): BulletType? {
    val turret = (unit as? BlockUnitc)?.tile() as? Turret.TurretBuild
    if (turret != null) return turret.peekAmmo()
    var best: Weapon? = null
    for (w in unit.type.weapons) if (!w.noAttack && (best == null || w.dps() > best.dps())) best = w
    return best?.bullet
}

private fun targetsAir(unit: Unit) = ((unit as? BlockUnitc)?.tile() as? BaseTurret.BaseTurretBuild)?.targetAir() ?: unit.type.targetAir
private fun targetsGround(unit: Unit) = ((unit as? BlockUnitc)?.tile() as? BaseTurret.BaseTurretBuild)?.targetGround() ?: unit.type.targetGround

private fun inRange(unit: Unit, x: Float, y: Float, enemy: Unit) = unit.within(x, y, unit.range() + enemy.hitSize / 2f)

/** Whether [enemy] can be hit now, or (with pre-fire) will have walked into range by the time a bullet fired now arrives. */
private fun inReach(unit: Unit, enemy: Unit, bullet: BulletType?, prefire: Boolean): Boolean {
    if (inRange(unit, enemy.x, enemy.y, enemy)) return true
    if (!prefire || bullet == null || bullet.speed <= 0f || !unit.within(enemy, unit.range() * (1f + PREFIRE_SEARCH))) return false
    val at = Predict.intercept(unit, enemy, bullet)
    // Only pre-fire at enemies moving toward us, and only if the bullet meets them inside our range
    return at.dst2(unit) < enemy.dst2(unit) && inRange(unit, at.x, at.y, enemy)
}

/** Lower is better. Prefers enemies that are close, quick to kill and dangerous to us; pre-fire targets come last among equals. */
private fun score(unit: Unit, enemy: Unit, ourDps: Float): Float {
    val range = unit.range().coerceAtLeast(1f)
    val distance = (unit.dst(enemy) - enemy.hitSize / 2f).coerceAtLeast(0f) / range
    val timeToKill = (enemy.health + enemy.shield) / ourDps // seconds
    val kill = Mathf.clamp(timeToKill / 6f)

    val canHitUs = enemy.type.canAttack && if (unit.isFlying) enemy.type.targetAir else enemy.type.targetGround
    val threat = if (!canHitUs) 0f else {
        val ourEhp = (unit.health + unit.shield).coerceAtLeast(1f)
        val severity = Mathf.clamp(enemy.type.estimateDps() * 8f / ourEhp) // 1 = would kill us within 8 seconds
        severity * if (enemy.within(unit, enemy.range() + unit.hitSize / 2f)) 1f else .5f
    }
    val outOfRange = if (inRange(unit, enemy.x, enemy.y, enemy)) 0f else .35f
    return distance + kill * .8f - threat * .9f + outOfRange
}

private fun bestUnitTarget(unit: Unit, bullet: BulletType?, prefire: Boolean, current: Unit?): Unit? {
    val ignoreDisarmed = Server.io() && !CustomMode.defense()
    val air = targetsAir(unit)
    val ground = targetsGround(unit)
    val typeDps = unit.type.estimateDps()
    val ourDps: Float = (if (typeDps > 0f) typeDps else bullet?.estimateDPS() ?: 1f).coerceAtLeast(1f)
    val search = unit.range() * if (prefire) 1f + PREFIRE_SEARCH else 1f
    val valid = Boolf<Unit> { u -> !(ignoreDisarmed && u.disarmed) && u.checkTarget(air, ground) && inReach(unit, u, bullet, prefire) }

    val best = Units.bestEnemy(unit.team, unit.x, unit.y, search, valid) { u, _, _ -> score(unit, u, ourDps) } ?: return null
    // Stick with the current target unless the new one is clearly better (or more important to the game)
    if (current != null && current != best && current.isValid && current.team != unit.team && valid.get(current) &&
        current.type.targetPriority >= best.type.targetPriority &&
        score(unit, current, ourDps) <= score(unit, best, ourDps) + SWITCH_MARGIN) return current
    return best
}
