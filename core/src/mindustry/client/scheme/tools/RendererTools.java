package mindustry.client.scheme.tools;

import arc.graphics.Color;
import arc.graphics.g2d.Draw;
import arc.graphics.g2d.Fill;
import arc.graphics.g2d.Lines;
import arc.math.Mathf;
import arc.math.geom.Rect;
import arc.struct.Seq;
import arc.util.Tmp;
import mindustry.gen.Groups;
import mindustry.gen.Unit;
import mindustry.graphics.Layer;
import mindustry.graphics.Pal;

import static arc.Core.*;
import static mindustry.Vars.*;

public class RendererTools {

    private static final float half = tilesize / 2f, tick = 2f;

    /** Camera bounds. Kept as a field instead of Tmp.r1, which gets overwritten before the deferred draws run. */
    public final Rect bounds = new Rect();
    public boolean grid = false, ruler = true, unitInfo = false;

    public void draw() {
        camera.bounds(bounds);

        // Snapshot the bounds, since the lambdas below run later in the frame
        final float left = bounds.x, bottom = bounds.y;
        final float right = left + bounds.width, top = bottom + bounds.height;

        if (grid) Draw.draw(Layer.blockUnder, () -> drawGrid(left, bottom, right, top));
        if (ruler) Draw.draw(Layer.legUnit, () -> drawRuler(left, bottom, right, top));
        if (unitInfo) Draw.draw(Layer.overlayUI, () -> drawUnitInfo(left, bottom, right - left, top - bottom));
    }

    /** Small crosses on every tile corner. */
    private void drawGrid(float left, float bottom, float right, float top) {
        Lines.stroke(1f, Pal.darkMetal);

        float sx = cornerBelow(left), sy = cornerBelow(bottom);
        for (float x = sx; x < right; x += tilesize) {
            for (float y = sy; y < top; y += tilesize) {
                Lines.line(x, y - tick, x, y + tick);
                Lines.line(x - tick, y, x + tick, y);
            }
        }

        Draw.reset();
    }

    /** Highlights the row and column of the tile under the cursor. */
    private void drawRuler(float left, float bottom, float right, float top) {
        Lines.stroke(1f, Pal.accent);
        float x = Mathf.round(input.mouseWorldX() / tilesize) * tilesize - half;
        float y = Mathf.round(input.mouseWorldY() / tilesize) * tilesize - half;

        Lines.line(x, bottom, x, top);
        Lines.line(x + tilesize, bottom, x + tilesize, top);
        Lines.line(left, y, right, y);
        Lines.line(left, y + tilesize, right, y + tilesize);

        Draw.reset();
    }

    private void drawUnitInfo(float x, float y, float width, float height) {
        // Query here: Groups.unit.intersect reuses a shared Seq that may be modified before a deferred draw runs
        Seq<Unit> units = Groups.unit.intersect(x, y, width, height);
        Unit self = player.unit();

        units.each(unit -> unit != self, unit -> {
            if (unit.isPlayer()) {
                Tmp.v1.set(unit.aimX, unit.aimY).sub(unit).setLength(unit.hitSize);
                Lines.stroke(2f, unit.team.color);
                Lines.line(unit.x + Tmp.v1.x, unit.y + Tmp.v1.y, unit.aimX, unit.aimY);
            }

            float shield = unit.maxHealth > 0f ? Mathf.clamp(unit.shield / unit.maxHealth) : 0f;

            drawBar(unit, 3f, Pal.darkishGray, 1f);
            drawBar(unit, 3f, Pal.health, unit.healthf());

            drawBar(unit, -3f, Pal.accent, 1f);
            drawBar(unit, -3f, Pal.darkishGray, 1f - shield);
        });

        Draw.reset();
    }

    private void drawBar(Unit unit, float size, Color color, float fract) {
        if (fract <= 0f) return;

        Draw.color(color);

        size = Mathf.sqrt(unit.hitSize) * size;
        float x = unit.x - size / 2f, y = unit.y - size;

        float height = size * 2f, stroke = size * -.35f, xs = x - size;
        float f1 = Math.min(fract * 2f, 1f), f2 = (fract - .5f) * 2f;

        float bo = -(1f - f1) * (-size - stroke);
        Fill.quad(
                x, y,
                x + stroke, y,
                xs + bo, y + size * f1,
                xs - stroke + bo, y + size * f1);

        if (f2 < 0f) return;

        float bx = (1f - f2) * (-size - stroke) + x;
        Fill.quad(
                xs, y + size,
                xs - stroke, y + size,
                bx, y + height * fract,
                bx + stroke, y + height * fract);
    }

    /** The largest tile corner (tile edge) that is at or below {@code value}. */
    private static float cornerBelow(float value) {
        return Mathf.floor((value + half) / tilesize) * tilesize - half;
    }
}