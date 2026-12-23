package mindustry.client.utils

import arc.*
import arc.graphics.*
import arc.graphics.g2d.*
import arc.math.geom.*
import arc.util.*
import mindustry.Vars.*
import mindustry.client.ClientVars.*
import mindustry.client.navigation.Navigation.getAllyTree
import mindustry.client.navigation.Navigation.getTree
import mindustry.game.*
import mindustry.gen.*
import mindustry.graphics.*
import mindustry.world.blocks.defense.turrets.*

/** Range circles: turrets and units, the player's item transfer reach, and overdrive projectors. */
object RangeOverlay {
    fun draw() {
        val bounds = Core.camera.bounds(Tmp.r3).grow(tilesizeF)
        drawTurrets(bounds)
        drawControlledTurret()
        drawTransferRange()
        drawOverdrives(bounds)
    }

    private fun drawTurrets(bounds: Rect) {
        if (showingTurrets || showingInvTurrets || showingAllyTurrets) {
            if (showingTurrets || showingInvTurrets) {
                val enemyunits = Core.settings.getBool("enemyunitranges")
                val showall = Core.settings.getBool("showallturrets")
                val flying = player.unit()?.isFlying == true
                val mousev = Core.input.mouseWorld()
                val mouseBuild = world.buildWorld(mousev.x, mousev.y)
                getTree().use {
                    intersect(bounds) {
                        if (!(showall || fogControl.isDiscovered(player.team(), it.entity.tileX(), it.entity.tileY()))) return@intersect
                        if ((enemyunits || it.turret) && it.canShoot() && (it.targetAir || it.targetGround) && it.entity != mouseBuild) {//circles.add(it to if (it.canHitPlayer()) it.entity.team().color else Team.derelict.color)
                            val valid = (flying && it.targetAir) || (!flying && it.targetGround)
                            val validInv = (!flying && it.targetAir) || (flying && it.targetGround)
                            Drawf.dashCircle(
                                it.entity.x, it.entity.y, it.range(),
                                if ((valid && showingTurrets) || (validInv && showingInvTurrets)) it.entity.team().color else Team.derelict.color)
                        }
                    }
                }
            }
            if (showingAllyTurrets) {
                val allyunits = Core.settings.getBool("allyunitranges")
                getAllyTree().use {
                    intersect(bounds) {
                        if ((allyunits || it.turret) && it.canShoot() && (it.targetAir || it.targetGround)) {
                            Drawf.dashCircle(it.entity.x, it.entity.y, it.range(), it.entity.team().color)
                        }
                    }
                }
            }
        }
    }

    private fun drawControlledTurret() {
        if ((player.unit() as? BlockUnitUnit)?.tile() is BaseTurret.BaseTurretBuild) {
            Drawf.dashCircle(player.x, player.y, player.unit().range(), player.team().color, Color.lightGray)
        }
    }

    // FINISHME: Setting, bundle, do the same for build range(?)
    private fun drawTransferRange() {
        val transferOpacity = Core.settings.getInt("transferrangeopacity") / 100F
        if (transferOpacity > 0) {
            Lines.stroke(3f)
            Draw.color(Pal.gray, transferOpacity)
            Lines.circle(player.x, player.y, itemTransferRange)
            Lines.stroke(1f)
            Draw.color(player.team().color, transferOpacity)
            Lines.circle(player.x, player.y, itemTransferRange)
            Draw.reset()
        }
    }

    private fun drawOverdrives(bounds: Rect) {
        if (showingOverdrives) {
            val team = player.team()
            overdrives.forEach { b ->
                if (b.team != team) return@forEach
                val range = b.realRange()
                if (bounds.overlaps(b.x - range, b.y - range, range * 2, range * 2)) b.drawSelect()
            }
        }
    }
}
