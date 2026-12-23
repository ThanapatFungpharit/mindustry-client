package mindustry.client.utils

import arc.*
import arc.graphics.*
import arc.graphics.g2d.*
import arc.math.*
import arc.math.geom.*
import arc.scene.ui.layout.*
import arc.struct.*
import arc.util.*
import mindustry.Vars.*
import mindustry.game.EventType.*
import mindustry.gen.*
import mindustry.graphics.*

/**
 * Points at the results of the Find dialog for a while: brackets around the closest match, highlights on all the others,
 * and an arrow with the distance at the edge of the screen when the closest one is out of view.
 * Every match is also marked on the minimap and the full map.
 * Everything is sized in screen pixels so it stays readable at any zoom level.
 */
object FindMarker {
    private const val DURATION = 20_000L // ms
    private const val FADE = 1_500f // ms
    private const val INTRO = 900f // ms, the brackets close in on the building during this time

    private val others = Seq<Building>()
    private var target: Building? = null
    private var start = 0L

    fun init() {
        Events.on(WorldLoadEvent::class.java) { clear() }
    }

    fun show(closest: Building, results: Seq<Building>) {
        others.set(results)
        others.remove(closest, true)
        target = closest
        start = Time.millis()
    }

    fun clear() {
        target = null
        others.clear()
    }

    /** The closest match, moving on to the next one if it was destroyed. Null when there is nothing (left) to show. */
    private fun current(): Building? {
        val build = target ?: return null
        if (Time.timeSinceMillis(start) > DURATION) {
            clear()
            return null
        }
        if (!build.isValid) {
            others.removeAll { !it.isValid }
            target = others.min { it.dst2(player) }
            others.remove(target, true)
        }
        return target
    }

    private fun alpha() = Mathf.clamp((DURATION - Time.timeSinceMillis(start)) / FADE)

    fun draw() {
        val build = current() ?: return
        val elapsed = Time.timeSinceMillis(start)

        val px = Scl.scl(1f) * Core.camera.width / Core.graphics.width // World units per (UI scaled) pixel
        val alpha = alpha()
        val glow = 0.25f + Mathf.absin(elapsed / 1000f * 60f, 8f, 0.2f)
        val bounds = Core.camera.bounds(Tmp.r3)

        others.each {
            if (it.isValid && bounds.overlaps(it.x - it.hitSize() / 2f, it.y - it.hitSize() / 2f, it.hitSize(), it.hitSize())) {
                val half = maxOf(it.hitSize() / 2f, 5f * px) // Keep it visible when zoomed far out
                Draw.color(Pal.accent, alpha * glow)
                Fill.square(it.x, it.y, half)
                outlined(px, 2.5f, Pal.accent, alpha) { Lines.square(it.x, it.y, half) }
            }
        }

        if (bounds.contains(build.x, build.y)) drawBrackets(build, px, alpha, elapsed) else drawEdgeArrow(build, px, alpha)
        Draw.reset()
    }

    /**
     * Marks every match on the minimap or full map. Called with the world -> map transform applied.
     * @param view the visible part of the world
     * @param scale world units per screen pixel
     */
    @JvmStatic
    fun drawMap(view: Rect, scale: Float) {
        val build = current() ?: return
        val px = Scl.scl(scale)
        val alpha = alpha()

        // All borders first, so that they don't cover neighbouring matches
        for (pass in 0..1) {
            Draw.color(if (pass == 0) Color.black else Pal.accent, alpha)
            others.each {
                if (it.isValid && view.contains(it.x, it.y)) Fill.square(it.x, it.y, maxOf(it.hitSize() / 2f, 2.5f * px) + (1 - pass) * 1.5f * px)
            }
        }

        if (view.contains(build.x, build.y)) {
            val half = maxOf(build.hitSize() / 2f, 4f * px)
            Draw.color(Color.white, alpha)
            Fill.square(build.x, build.y, half)
            val ring = half + (4f + Mathf.absin(Time.timeSinceMillis(start) / 1000f * 60f, 8f, 3f)) * px
            outlined(px, 2f, Pal.accent, alpha) { Lines.square(build.x, build.y, ring) }
        }
        Draw.reset()
    }

    private fun drawBrackets(build: Building, px: Float, alpha: Float, elapsed: Long) {
        val intro = 1f - Interp.pow3Out.apply(Mathf.clamp(elapsed / INTRO))
        val pulse = Mathf.sin(elapsed / 150f) * 3f
        val half = maxOf(build.hitSize() / 2f, 12f * px) + (8f + pulse + intro * 250f) * px
        val len = half * 0.6f

        outlined(px, 4f, Pal.accent, alpha) {
            for (sx in -1..1 step 2) for (sy in -1..1 step 2) {
                val x = build.x + half * sx
                val y = build.y + half * sy
                Lines.line(x, y, x - len * sx, y)
                Lines.line(x, y, x, y - len * sy)
            }
        }
    }

    private fun drawEdgeArrow(build: Building, px: Float, alpha: Float) {
        val cam = Core.camera
        val dx = build.x - cam.position.x
        val dy = build.y - cam.position.y
        // Scale the direction down until it hits the edge of the screen, leaving room for the HUD
        val halfW = cam.width / 2f * 0.7f
        val halfH = cam.height / 2f * 0.7f
        val scale = minOf(halfW / maxOf(Math.abs(dx), 0.001f), halfH / maxOf(Math.abs(dy), 0.001f), 1f)
        val x = cam.position.x + dx * scale
        val y = cam.position.y + dy * scale
        val angle = Mathf.angle(dx, dy)
        val size = (26f + Mathf.sin(Time.millis() % 100_000L / 150f) * 3f) * px

        Draw.color(Pal.gray, alpha)
        Fill.poly(x, y, 3, size + 7f * px, angle)
        Draw.color(Pal.accent, alpha)
        Fill.poly(x, y, 3, size, angle)

        // Icon and distance, on the side facing the middle of the screen
        val tx = x - Angles.trnsx(angle, 60f * px)
        val ty = y - Angles.trnsy(angle, 60f * px)
        Draw.color(Color.white, alpha)
        Draw.rect(build.block.uiIcon, tx, ty, 36f * px, 36f * px)
        val from = if (player.dead()) cam.position.dst(build) else player.dst(build)
        label(Core.bundle.format("client.find.distance", (from / tilesize).toInt()), tx, ty - 22f * px, px, alpha)
    }

    /** Draws [shape] with a dark border so that it stands out on any background. */
    private inline fun outlined(px: Float, width: Float, color: Color, alpha: Float, shape: () -> Unit) {
        Lines.stroke((width + 4f) * px)
        Draw.color(Pal.gray, alpha)
        shape()
        Lines.stroke(width * px)
        Draw.color(color, alpha)
        shape()
    }

    private fun label(text: String, x: Float, y: Float, px: Float, alpha: Float) {
        val font = mindustry.ui.Fonts.outline
        val ints = font.usesIntegerPositions()
        val oldX = font.data.scaleX
        val oldY = font.data.scaleY
        font.setUseIntegerPositions(false)
        font.data.setScale(px / Scl.scl(1f)) // The font itself is already generated at UI scale
        font.setColor(1f, 1f, 1f, alpha)
        font.draw(text, x, y, Align.center)
        font.setColor(Color.white)
        font.data.setScale(oldX, oldY)
        font.setUseIntegerPositions(ints)
    }
}
