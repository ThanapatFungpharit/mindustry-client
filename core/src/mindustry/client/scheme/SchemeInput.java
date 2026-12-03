package mindustry.client.scheme;

import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.math.*;
import arc.math.geom.*;
import arc.scene.ui.layout.*;
import mindustry.client.scheme.tools.*;
import mindustry.client.scheme.tools.BuildingTools.*;
import mindustry.content.*;
import mindustry.core.*;
import mindustry.graphics.*;
import mindustry.input.*;
import mindustry.input.Placement.*;
import mindustry.world.blocks.power.*;

import static arc.Core.*;
import static mindustry.Vars.*;
import static mindustry.client.scheme.SchemeVars.*;

/**
 * Desktop input for the scheme tools. Replaces the mod's ModedDesktopInput with hooks called from
 * {@link DesktopInput}: {@link #update}, {@link #updateAI}, {@link #drawTop}, {@link #drawBottom} and
 * {@link #capturesPlacement}.
 */
public class SchemeInput {
    private static boolean using;
    private static int buildX, buildY, lastX, lastY, lastSize = 8;
    private static float savedMinZoom = -1f, savedMaxZoom = -1f;

    private static boolean active(){
        return loaded && state.isGame() && player != null;
    }

    /** Whether a building tool mode is selected, so vanilla placement should not start on click. */
    public static boolean capturesPlacement(){
        return active() && build.mode != Mode.none;
    }

    /**
     * Runs the selected AI instead of the normal movement when the player is not steering.
     * @return true if the AI handled movement this frame.
     */
    public static boolean updateAI(boolean ignoreKeys){
        if(!active() || ai.ai == null || player.dead() || state.isPaused()) return false;
        boolean steering = !ignoreKeys && (input.axis(Binding.moveX) != 0 || input.axis(Binding.moveY) != 0
            || input.keyDown(Binding.mouseMove) || input.keyDown(Binding.select));
        if(steering) return false;
        try{
            ai.update();
        }catch(Throwable e){
            arc.util.Log.err("[Scheme] AI update failed, deselecting", e);
            ai.deselect();
        }
        return true;
    }

    /** Called at the end of DesktopInput.update(). */
    public static void update(){
        if(!active()) return;
        if(scene.hasKeyboard() || control.input.locked()){
            if(using) stopUsing();
            return;
        }

        // Only immediate / cursor actions have keys; everything else is on the scheme HUD buttons.
        if(input.keyTap(Binding.schemeReturnRemoved)) flushLastRemoved();
        if(input.keyTap(Binding.schemeDeletePlayer) && !admins.isRestricted(DisabledTools.TEAM | DisabledTools.DESPAWN)) admins.deletePlayer();

        buildInput();
    }

    private static void buildInput(){
        // like the mod: collapsing the panel drops the hidden modes (drop/replace/remove/connect stay, they're always visible)
        if(!SchemeHud.building.fliped) build.setMode(Mode.none);
        if(build.mode == Mode.none){
            if(using) stopUsing();
            return;
        }

        int cursorX = tileX();
        int cursorY = tileY();

        if(lastX != cursorX || lastY != cursorY || lastSize != build.size) build.plan.clear();

        if(using){
            InputHandler handler = control.input;
            if(build.mode == Mode.drop) build.drop(cursorX, cursorY);
            if(build.mode == Mode.replace) build.replace(cursorX, cursorY);
            if(build.mode == Mode.remove) build.remove(cursorX, cursorY);
            if(build.mode == Mode.connect){
                if(!(handler.block instanceof PowerNode)) handler.block = Blocks.powerNode;
                build.connect(cursorX, cursorY, (x, y) -> {
                    handler.updateLine(x, y);
                    build.plan.addAll(handler.linePlans);
                    if(build.plan.any()) build.plan.remove(0);
                });
            }

            if(build.mode == Mode.fill) build.fill(buildX, buildY, cursorX, cursorY, maxSchematicSize);
            if(build.mode == Mode.circle) build.circle(cursorX, cursorY);
            if(build.mode == Mode.square) build.square(cursorX, cursorY, (x1, y1, x2, y2) -> {
                handler.updateLine(x1, y1, x2, y2);
                build.plan.addAll(handler.linePlans);
            });

            if(build.mode == Mode.brush && !admins.isRestricted(DisabledTools.BRUSH)) admins.brush(cursorX, cursorY, build.size);

            lastX = cursorX;
            lastY = cursorY;
            lastSize = build.size;
            handler.linePlans.clear();

            if(input.keyRelease(Binding.select)){
                flushBuildingTools();

                if(build.mode == Mode.pick) tile.select(cursorX, cursorY);
                if(build.mode == Mode.edit){
                    NormalizeResult result = Placement.normalizeArea(buildX, buildY, cursorX, cursorY, 0, false, maxSchematicSize);
                    if(!admins.isRestricted(DisabledTools.FILL)) admins.fill(result.x, result.y, result.x2, result.y2);
                }
            }else build.resize(input.axis(Binding.zoom));
        }

        if(input.keyTap(Binding.select) && !scene.hasMouse()){
            buildX = cursorX;
            buildY = cursorY;
            using = true;

            // lock camera zoom so the scroll wheel resizes the tool instead
            savedMinZoom = renderer.minZoom;
            savedMaxZoom = renderer.maxZoom;
            float scl = renderer.getScale() == Scl.scl(renderer.minZoom) ? renderer.getScale() : Mathf.round(renderer.getScale(), 0.5f);
            renderer.minZoom = renderer.maxZoom = scl / Scl.scl();
        }

        // right click (or deselect) while not dragging leaves the mode
        if(!using && input.keyTap(Binding.deselect) && !scene.hasMouse()){
            SchemeHud.clearMode();
            return;
        }

        if(input.keyRelease(Binding.select) || input.keyTap(Binding.deselect) || input.keyTap(Binding.breakBlock)){
            stopUsing();
        }
    }

    private static void stopUsing(){
        using = false;
        build.plan.clear();
        if(savedMinZoom >= 0f){
            renderer.minZoom = savedMinZoom;
            renderer.maxZoom = savedMaxZoom;
            savedMinZoom = savedMaxZoom = -1f;
        }
    }

    public static void flushLastRemoved(){
        if(!active()) return;
        control.input.flushPlans(build.removed);
        build.removed.clear();
    }

    private static void flushBuildingTools(){
        if(build.mode != Mode.remove) control.input.flushPlans(build.plan);
        else if(player.unit() != null) build.plan.each(player.unit()::addBuild);
        build.plan.clear();
    }

    /** Draws building tool plans and the gamma AI target's plans. @return true if vanilla bottom drawing should be skipped. */
    public static boolean drawBottom(){
        if(!active()) return false;
        if(!build.isPlacing()) return false;

        build.plan.each(plan -> {
            plan.animScale = 1f;
            if(build.mode != Mode.remove) control.input.drawPlan(plan);
            else control.input.drawBreaking(plan);
        });
        return true;
    }

    public static void drawTop(){
        if(!active()) return;
        int cursorX = tileX(), cursorY = tileY();

        if(using){
            if(build.mode == Mode.edit) drawEditSelection(buildX, buildY, cursorX, cursorY, maxSchematicSize);
            if(build.mode == Mode.connect && build.isPlacing())
                drawEditSelection(cursorX - build.size, cursorY - build.size, cursorX + build.size, cursorY + build.size, maxSchematicSize);
        }
        if(build.mode == Mode.brush) drawEditSelection(cursorX, cursorY, build.size);
        Draw.reset();
    }

    private static int tileX(){
        return World.toTile(input.mouseWorldX());
    }

    private static int tileY(){
        return World.toTile(input.mouseWorldY());
    }

    private static void drawEditSelection(int x1, int y1, int x2, int y2, int maxLength){
        NormalizeDrawResult result = Placement.normalizeDrawArea(Blocks.air, x1, y1, x2, y2, false, maxLength, 1f);

        Lines.stroke(2f);
        Draw.color(Pal.darkerMetal);
        Lines.rect(result.x, result.y - 1, result.x2 - result.x, result.y2 - result.y);
        Draw.color(Pal.darkMetal);
        Lines.rect(result.x, result.y, result.x2 - result.x, result.y2 - result.y);
    }

    private static void drawEditSelection(int x, int y, int radius){
        Vec2[] polygons = Geometry.pixelCircle(radius, (index, cx, cy) -> Mathf.dst(cx, cy, index, index) < index);
        Lines.stroke(2f);
        Draw.color(Pal.darkerMetal);
        Lines.poly(polygons, x * tilesize - 4, y * tilesize - 5, tilesize);
        Draw.color(Pal.darkMetal);
        Lines.poly(polygons, x * tilesize - 4, y * tilesize - 4, tilesize);
        Draw.color(Color.white);
    }
}
