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
    private const val HP_SCAN_FRAMES = 8
    private const val HP_SCAN_MARGIN = 4f * tilesize
    private val hpCandidates = Seq<Building>(false)
    private val hpScanBounds = Rect()
    private var hpScanFrame = -1L

    fun init() {
        Events.on(WorldLoadEvent::class.java) {
            aims.clear()
            hpCandidates.clear()
            hpScanFrame = -1L
        }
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
        Draw.draw(Layer.overlayUI) {
            if (!state.isGame || !Core.settings.getBool("aimcursor") || player.dead()) return@draw

            val unit = player.unit() ?: return@draw
            val scl = Core.graphics.width / Core.camera.width
            val autoAiming = autoAimFrame >= Core.graphics.frameId - 1

            val aim = if (autoAiming) {
                Core.camera.project(Tmp.v3.set(unit.aimX, unit.aimY))
            } else {
                Tmp.v3.set(Core.input.mouseX().toFloat(), Core.input.mouseY().toFloat())
            }

            val mx = aim.x
            val my = aim.y

            Lines.stroke(scl)
            if (unit.isShooting) {
                Draw.color(1f, 0.2f, 0.2f, 0.8f)
            } else {
                Draw.color(1f, 1f, 1f, 0.4f)
            }

            if (unit.mounts.isEmpty()) {
                val u = Core.camera.project(Tmp.v1.set(unit.x, unit.y))
                Lines.dashLine(mx, my, u.x, u.y, 40)
            } else {
                for (m in unit.mounts) {
                    val w = m.weapon
                    val wp = Core.camera.project(
                        Tmp.v1.trns(unit.rotation - 90f, w.x, w.y).add(unit.x, unit.y)
                    )

                    if (w.controllable) {
                        Lines.dashLine(mx, my, wp.x, wp.y, 40)
                    } else if (m.shoot && Mathf.dst(unit.x, unit.y, m.aimX, m.aimY) < MAX_WEAPON_AIM_DST) {
                        val t = Core.camera.project(Tmp.v2.set(m.aimX, m.aimY))
                        Lines.dashLine(t.x, t.y, wp.x, wp.y, 40)
                    }
                }
            }
        }
    }

    /**
     * Scanning every building in view is expensive when zoomed out, so the buildings that may need a bar are collected every
     * [HP_SCAN_FRAMES] frames from a slightly larger area, and only those are checked each frame.
     */
    private fun scanBlockHealth() {
        hpCandidates.clear()
        hpScanBounds.set(bounds).grow(HP_SCAN_MARGIN * 2f)
        for (data in state.teams.present) {
            data.buildingTree?.intersect(hpScanBounds) { build ->
                if (build.health < build.maxHealth || (build is ShieldWall.ShieldWallBuild && !build.broken())) hpCandidates.add(build)
            }
        }
        hpScanFrame = Core.graphics.frameId
    }

    /** [Draw.draw] that counts toward [PerfCounter.clientDraw]. */
    private fun drawTimed(z: Float, draw: Runnable) = Draw.draw(z) {
        PerfCounter.clientDraw.beginPart()
        draw.run()
        PerfCounter.clientDraw.endPart()
    }

    private fun drawBlockHealth() {
        drawTimed(Layer.overlayUI) {
            if (Core.graphics.frameId - hpScanFrame >= HP_SCAN_FRAMES || !hpScanBounds.contains(bounds)) {
                scanBlockHealth()
            }

            for (build in hpCandidates) {
                if (!build.isValid) continue

                val shield = build is ShieldWall.ShieldWallBuild && !build.broken()
                val damaged = build.health < build.maxHealth
                if (!damaged && !shield) continue

                val half = build.block.size * tilesize / 2f
                val width = half * 2f * BAR_LEN
                var top = build.y + half

                if (damaged) {
                    drawBar(
                        build.x, top, width,
                        Mathf.clamp(build.health / build.maxHealth),
                        if (build.health > 0f) Pal.health else Color.gray
                    )
                    top += BAR_STROKE
                }

                if (shield) {
                    val sw = build as ShieldWall.ShieldWallBuild
                    drawBar(
                        build.x, top, width,
                        Mathf.clamp(sw.shield / (sw.block as ShieldWall).shieldHealth),
                        Pal.shield
                    )
                }
            }
        }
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
        drawTimed(Layer.flyingUnit + 2f) {
            seen.clear()

            for (p in Groups.player) {
                if (p.dead() || p.isLocal) continue // the local player's cursor is drawn in screen space, see drawLocalCursor

                val unit = p.unit() ?: continue
                if (mindustry.client.ClientVars.isHidden(unit)) continue
                if (Mathf.dst(unit.x, unit.y, unit.aimX, unit.aimY) > MAX_AIM_DST) continue

                seen.add(p.id)

                // Smooth remote aim to avoid network-rate jitter.
                val v = aims.get(p.id) ?: Vec2(unit.aimX, unit.aimY).also {
                    aims.put(p.id, it)
                }
                v.lerp(unit.aimX, unit.aimY, Mathf.clamp(0.5f * Time.delta))

                if (!bounds.contains(v) && !bounds.contains(unit.x, unit.y)) continue

                Lines.stroke(1f)
                if (unit.isShooting) {
                    Draw.color(1f, 0.2f, 0.2f, 0.8f)
                } else {
                    Draw.color(1f, 1f, 1f, 0.4f)
                }

                if (unit.mounts.isEmpty()) {
                    Lines.dashLine(v.x, v.y, unit.x, unit.y, 40)
                } else {
                    for (m in unit.mounts) {
                        val w = m.weapon

                        // Rotate weapon offsets relative to unit facing.
                        Tmp.v1.trns(unit.rotation - 90f, w.x, w.y).add(unit.x, unit.y)

                        val tx = if (w.controllable) v.x else m.aimX
                        val ty = if (w.controllable) v.y else m.aimY

                        if (!w.controllable && (!m.shoot || Mathf.dst(Tmp.v1.x, Tmp.v1.y, tx, ty) > MAX_WEAPON_AIM_DST)) continue

                        Lines.dashLine(tx, ty, Tmp.v1.x, Tmp.v1.y, 40)
                    }
                }
            }

            val keys = aims.keys()
            while (keys.hasNext) {
                if (!seen.contains(keys.next())) keys.remove()
            }

            Draw.color()
        }
    }
}
