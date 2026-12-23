package mindustry.client.utils

import mindustry.Vars.*
import mindustry.game.*
import mindustry.game.Teams.*
import mindustry.world.blocks.defense.turrets.BaseTurret.*

/** Runs [block] for every team present that fights [team]; derelicts don't. */
inline fun eachEnemyTeam(team: Team, block: (TeamData) -> Unit) {
    for (data in state.teams.present) if (data.team !== team && data.team !== Team.derelict) block(data)
}

/** Whether this turret is able to fire at something that is in the [air], or on the ground. */
fun BaseTurretBuild.canHit(air: Boolean) = canShoot() && if (air) targetAir() else targetGround()
