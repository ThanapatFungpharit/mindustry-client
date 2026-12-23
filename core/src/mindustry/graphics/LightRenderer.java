package mindustry.graphics;

import arc.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.graphics.gl.*;
import arc.math.*;
import arc.math.geom.*;
import arc.struct.*;
import arc.util.*;

import static mindustry.Vars.*;

/** Renders overlay lights. Client only. */
public class LightRenderer{
    private static final int scaling = 4;

    private final float[] vertices = new float[24 * 3];
    private FrameBuffer buffer = new FrameBuffer();
    private Seq<Runnable> lights = new Seq<>();
    private Seq<CircleLight> circles = new Seq<>(CircleLight.class);
    private int circleIndex = 0;
    private TextureRegion circleRegion, lineEndRegion, lineMidRegion;

    // Client related: region and line lights are pooled like circles, and lights outside of the camera are not drawn
    private final Seq<RegionLight> regions = new Seq<>(RegionLight.class);
    private final Seq<LineLight> lines = new Seq<>(LineLight.class);
    private int regionIndex = 0, lineIndex = 0;
    private final Rect view = new Rect();
    /** Cached value of the "lighting" setting, refreshed every time lights are drawn. */
    private boolean settingEnabled = true;

    public void add(Runnable run){
        if(!enabled()) return;

        lights.add(run);
    }

    public void add(float x, float y, float radius, Color color, float opacity){
        if(radius <= 0f || opacity <= 0f || !enabled()) return;

        float res = Color.toFloatBits(color.r, color.g, color.b, opacity);

        if(circles.size <= circleIndex) circles.add(new CircleLight());

        //pool circles to prevent runaway GC usage from lambda capturing
        var light = circles.items[circleIndex];
        light.set(x, y, res, radius);

        circleIndex ++;
    }
    
    public void add(float x, float y, TextureRegion region, Color color, float opacity){
        add(x, y, region, 0f, color, opacity);
    }

    public void add(float x, float y, TextureRegion region, float rotation, Color color, float opacity){
        if(!enabled()) return;

        if(regions.size <= regionIndex) regions.add(new RegionLight());

        var light = regions.items[regionIndex++];
        light.region = region;
        light.x = x;
        light.y = y;
        light.rotation = rotation;
        light.color = Color.toFloatBits(color.r, color.g, color.b, Mathf.clamp(opacity));
        light.xscl = Draw.xscl;
        light.yscl = Draw.yscl;
        lights.add(light);
    }

    public void line(float x, float y, float x2, float y2, float stroke, Color tint, float alpha){
        if(alpha <= 0f || !enabled()) return;

        if(lines.size <= lineIndex) lines.add(new LineLight());

        var light = lines.items[lineIndex++];
        light.x = x;
        light.y = y;
        light.x2 = x2;
        light.y2 = y2;
        light.stroke = stroke;
        light.color = Color.toFloatBits(tint.r, tint.g, tint.b, Mathf.clamp(alpha));
        lights.add(light);
    }

    private void drawLine(LineLight light){
        float x = light.x, y = light.y, x2 = light.x2, y2 = light.y2, stroke = light.stroke, color = light.color;

        //the caps extend past both ends by the stroke, diagonally in the worst case
        float pad = Math.abs(stroke) * 1.5f;
        if(!view.overlaps(Math.min(x, x2) - pad, Math.min(y, y2) - pad, Math.abs(x2 - x) + pad * 2f, Math.abs(y2 - y) + pad * 2f)) return;

        //vector along the line with the length of the stroke; zero-length lines point to the right
        float len = Mathf.len(x2 - x, y2 - y);
        float dx = len <= 0f ? stroke : (x2 - x) / len * stroke, dy = len <= 0f ? 0f : (y2 - y) / len * stroke;

        float lx1 = x + dy, ly1 = y - dx,
        lx2 = x - dy, ly2 = y + dx,
        lx3 = x2 - dy, ly3 = y2 + dx,
        lx4 = x2 + dy, ly4 = y2 - dx;

        quad(0, lineMidRegion, color, lx1, ly1, lx2, ly2, lx3, ly3, lx4, ly4);
        quad(24, lineEndRegion, color, lx4, ly4, lx3, ly3, lx3 + dx, ly3 + dy, lx4 + dx, ly4 + dy);
        quad(48, lineEndRegion, color, lx2, ly2, lx1, ly1, lx1 - dx, ly1 - dy, lx2 - dx, ly2 - dy);

        Draw.vert(lineEndRegion.texture, vertices, 0, vertices.length);
    }

    private void quad(int i, TextureRegion region, float color, float x1, float y1, float x2, float y2, float x3, float y3, float x4, float y4){
        float u = region.u, v = region.v2, u2 = region.u2, v2 = region.v;
        vertex(i, x1, y1, color, u, v);
        vertex(i + 6, x2, y2, color, u, v2);
        vertex(i + 12, x3, y3, color, u2, v2);
        vertex(i + 18, x4, y4, color, u2, v);
    }

    private void vertex(int i, float x, float y, float color, float u, float v){
        //the last component (mix color) is always 0
        vertices[i] = x;
        vertices[i + 1] = y;
        vertices[i + 2] = color;
        vertices[i + 3] = u;
        vertices[i + 4] = v;
    }

    private void drawRegion(RegionLight light){
        var region = light.region;
        light.region = null;

        //half of width + height is always at least as large as half of the diagonal, so this works for any rotation
        float size = Math.abs(region.width * region.scl() * light.xscl) + Math.abs(region.height * region.scl() * light.yscl);
        if(!view.overlaps(light.x - size / 2f, light.y - size / 2f, size, size)) return;

        Draw.color(light.color);
        Draw.scl(light.xscl, light.yscl);
        Draw.rect(region, light.x, light.y, light.rotation);
        Draw.scl();
    }

    private void clear(){
        lights.clear();
        circleIndex = regionIndex = lineIndex = 0;
    }

    public boolean enabled(){
        return settingEnabled && enableLight && state.rules.lighting && state.rules.ambientLight.a > 0.0001f && renderer.drawLight;
    }

    public void draw(){
        settingEnabled = Core.settings.getBool("lighting");
        if(!settingEnabled || !enableLight){
            clear();
            return;
        }

        if(circleRegion == null){
            circleRegion = Core.atlas.find("circle-shadow");
            lineEndRegion = Core.atlas.find("circle-end");
            lineMidRegion = Core.atlas.find("circle-mid");
        }

        Core.camera.bounds(view);

        buffer.resize(Core.graphics.getWidth()/scaling, Core.graphics.getHeight()/scaling);

        Draw.color();
        buffer.begin(Color.clear);
        Draw.sort(false);
        Gl.blendEquationSeparate(Gl.funcAdd, Gl.max);
        //apparently necessary
        Blending.normal.apply();

        for(Runnable run : lights){
            run.run();
        }
        for(int i = 0; i < circleIndex; i++){
            var cir = circles.items[i];
            if(!view.overlaps(cir.x - cir.radius, cir.y - cir.radius, cir.radius * 2, cir.radius * 2)) continue;
            Draw.color(cir.color);
            Draw.rect(circleRegion, cir.x, cir.y, cir.radius * 2, cir.radius * 2);
        }
        Draw.reset();
        Draw.sort(true);
        buffer.end();
        Gl.blendEquationSeparate(Gl.funcAdd, Gl.funcAdd);

        Draw.color();
        Shaders.light.ambient.set(state.rules.ambientLight);
        buffer.blit(Shaders.light);

        clear();
    }

    class RegionLight implements Runnable{
        TextureRegion region;
        float x, y, rotation, color, xscl, yscl;

        @Override
        public void run(){
            drawRegion(this);
        }
    }

    class LineLight implements Runnable{
        float x, y, x2, y2, stroke, color;

        @Override
        public void run(){
            drawLine(this);
        }
    }

    static class CircleLight{
        float x, y, color, radius;

        public void set(float x, float y, float color, float radius){
            this.x = x;
            this.y = y;
            this.color = color;
            this.radius = radius;
        }
    }
}
