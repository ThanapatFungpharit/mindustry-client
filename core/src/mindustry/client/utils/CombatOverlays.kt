package mindustry.client.utils

import arc.*
import arc.graphics.*
import arc.graphics.g2d.*
import arc.math.*
import arc.math.geom.*
import arc.struct.*
import arc.util.*
import mindustry.Vars.*
import mindustry.core.*
import mindustry.game.EventType.*
import mindustry.gen.*
import mindustry.graphics.*
import mindustry.world.blocks.defense.*

/** Health bars on damaged buildings and an aim indicator for players. Ported from MI2-Utilities' RendererExt. */
object CombatOverlays {
    private const val MAX_AIM_DST = 4800f
    private const val MAX_WEAPON_AIM_DST = 1800f
    private const val BAR_STROKE = 2f
    private const val BAR_LEN = 0.8f
    private val bounds = Rect()
    private val aims = IntMap<Vec2>()
    private val seen = IntSet()

    fun init() {
        Events.on(WorldLoadEvent::class.java) { aims.clear() }
        // Trigger.draw fires before the sorted batch is flushed, so Draw.z layering works here
        Events.run(Trigger.draw) {
            if (!state.isGame) return@run
            Core.camera.bounds(bounds)
            if (Core.settings.getBool("blockhpbars")) drawBlockHealth()
            if (Core.settings.getBool("aimcursor")) drawAimCursors() else aims.clear()
            Draw.reset()
        }
        Events.run(Trigger.uiDrawEnd, ::drawLocalCursor)
    }

    /**
     * The local player's crosshair, drawn in absolute screen pixels at the mouse after the UI, so it is pinned to the
     * real cursor regardless of camera movement or what the unit's synced aim says.
     */
    private fun drawLocalCursor() {
        if (!state.isGame || !Core.settings.getBool("aimcursor") || player.dead()) return
        val unit = player.unit() ?: return
        val scl = Core.graphics.width / Core.camera.width // world units -> screen pixels
        // Normally pin to the mouse; while auto-target is aiming for us, show where it actually aims instead
        val autoAiming = autoAimFrame >= Core.graphics.frameId - 1
        val aim = if (autoAiming) Core.camera.project(Tmp.v3.set(unit.aimX, unit.aimY))
            else Tmp.v3.set(Core.input.mouseX().toFloat(), Core.input.mouseY().toFloat())
        val mx = aim.x
        val my = aim.y

        val oldProj = Tmp.m1.set(Draw.proj())
        Draw.proj(Tmp.m2.setOrtho(0f, 0f, Core.graphics.width.toFloat(), Core.graphics.height.toFloat()))

        Lines.stroke(scl)
        if (unit.isShooting) Draw.color(1f, 0.2f, 0.2f, 0.8f) else Draw.color(1f, 1f, 1f, 0.4f)
        if (unit.mounts.isEmpty()) {
            val u = Core.camera.project(Tmp.v1.set(unit.x, unit.y))
            Lines.dashLine(mx, my, u.x, u.y, 40)
        } else {
            for (m in unit.mounts) {
                val w = m.weapon
                val wp = Core.camera.project(Tmp.v1.trns(unit.rotation - 90f, w.x, w.y).add(unit.x, unit.y))
                if (w.controllable) {
                    Lines.dashLine(mx, my, wp.x, wp.y, 40)
                } else if (m.shoot && Mathf.dst(unit.x, unit.y, m.aimX, m.aimY) < MAX_WEAPON_AIM_DST) {
                    val t = Core.camera.project(Tmp.v2.set(m.aimX, m.aimY))
                    Lines.dashLine(t.x, t.y, wp.x, wp.y, 40)
                }
            }
        }

        Draw.flush()
        Draw.proj(oldProj)
        Draw.reset()
    }

    private fun drawBlockHealth() {
        val z = Draw.z()
        Draw.z(Layer.overlayUI)
        val x0 = World.toTile(bounds.x) - 2
        val y0 = World.toTile(bounds.y) - 2
        val x1 = World.toTile(bounds.x + bounds.width) + 2
        val y1 = World.toTile(bounds.y + bounds.height) + 2
        for (x in x0..x1) for (y in y0..y1) {
            val build = world.build(x, y) ?: continue
            if (build.tile.x.toInt() != x || build.tile.y.toInt() != y) continue // once per building, from its center tile
            val shield = build is ShieldWall.ShieldWallBuild && !build.broken()
            val damaged = build.health < build.maxHealth
            if (!damaged && !shield) continue

            val half = build.block.size * tilesize / 2f
            val width = half * 2 * BAR_LEN
            var top = build.y + half
            if (damaged) {
                drawBar(build.x, top, width, Mathf.clamp(build.health / build.maxHealth), if (build.health > 0) Pal.health else Color.gray)
                top += BAR_STROKE
            }
            if (shield) {
                val sw = build as ShieldWall.ShieldWallBuild
                drawBar(build.x, top, width, Mathf.clamp(sw.shield / (sw.block as ShieldWall).shieldHealth), Pal.shield)
            }
        }
        Draw.z(z)
    }

    /** Bar whose top edge sits at [top]. */
    private fun drawBar(cx: Float, top: Float, width: Float, frac: Float, color: Color) {
        val x = cx - width / 2f
        val y = top - BAR_STROKE
        Draw.color(Pal.darkerGray, 0.6f)
        Fill.rect(x + width / 2f, y + BAR_STROKE / 2f, width, BAR_STROKE)
        Draw.color(color, 0.8f)
        Fill.rect(x + width * frac / 2f, y + BAR_STROKE / 2f, width * frac, BAR_STROKE)
    }

    private fun drawAimCursors() {
        val z = Draw.z()
        seen.clear()
        for (p in Groups.player) {
            if (p.dead() || p.isLocal) continue // the local player's cursor is drawn in screen space, see drawLocalCursor
            val unit = p.unit() ?: continue
            if (mindustry.client.ClientVars.isHidden(unit)) continue
            if (Mathf.dst(unit.x, unit.y, unit.aimX, unit.aimY) > MAX_AIM_DST) continue
            seen.add(p.id)
            // Remote aim arrives at the network rate, so smooth it to avoid jitter
            val v = aims.get(p.id) ?: Vec2(unit.aimX, unit.aimY).also { aims.put(p.id, it) }
            v.lerp(unit.aimX, unit.aimY, Mathf.clamp(0.5f * Time.delta))

            if (!bounds.contains(v) && !bounds.contains(unit.x, unit.y)) continue
            Draw.z(Layer.flyingUnit + 2f)
            Lines.stroke(1f)
            if (unit.isShooting) Draw.color(1f, 0.2f, 0.2f, 0.8f) else Draw.color(1f, 1f, 1f, 0.4f)
            if (unit.mounts.isEmpty()) {
                Lines.dashLine(v.x, v.y, unit.x, unit.y, 40)
            } else {
                for (m in unit.mounts) {
                    val w = m.weapon
                    // Weapon offsets are relative to the unit facing up, so rotate them by (rotation - 90)
                    Tmp.v1.trns(unit.rotation - 90f, w.x, w.y).add(unit.x, unit.y)
                    // Controllable weapons follow the player's aim; the rest (point defense, auto turrets) pick their own targets
                    val tx = if (w.controllable) v.x else m.aimX
                    val ty = if (w.controllable) v.y else m.aimY
                    if (!w.controllable && (!m.shoot || Mathf.dst(Tmp.v1.x, Tmp.v1.y, tx, ty) > MAX_WEAPON_AIM_DST)) continue
                    Lines.dashLine(tx, ty, Tmp.v1.x, Tmp.v1.y, 40)
                }
            }
        }
        val keys = aims.keys()
        while (keys.hasNext) if (!seen.contains(keys.next())) keys.remove()
        Draw.z(z)
    }
}
