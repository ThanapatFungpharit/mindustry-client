package mindustry.client.scheme;

import arc.func.*;
import arc.math.geom.*;
import arc.scene.*;
import arc.scene.style.*;
import arc.scene.ui.*;
import arc.scene.ui.ImageButton.*;
import arc.scene.ui.TextField.*;
import arc.scene.ui.layout.*;
import arc.util.*;
import mindustry.client.scheme.tools.*;
import mindustry.client.scheme.tools.BuildingTools.*;
import mindustry.client.scheme.ui.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.ui.*;

import static arc.Core.*;
import static mindustry.Vars.*;
import static mindustry.client.scheme.SchemeVars.*;

/**
 * Scheme Size's HUD (building tools and admin buttons) in the mod's original style,
 * but positioned against the client's own HUD elements every frame instead of the mod's hardcoded offsets:
 * <ul>
 *     <li>building tools hug the left edge of the block placement menu (bottom right)</li>
 *     <li>admin buttons sit under the wave/status block (top left)</li>
 * </ul>
 */
public class SchemeHud {

    public static final ImageButtonStyle style = Styles.clearNonei, check = Styles.clearNoneTogglei;

    public static final FlipButton building = new FlipButton(), admin = new FlipButton();
    private static TextField size;

    /** Kept for callers: whether the full building tools panel is expanded. */
    public static boolean buildingOpen = false;

    // ---------------------------------------------------------------- API used by SchemeInput / keybinds

    public static void toggleBuilding(){
        building.flip();
        buildingOpen = building.fliped;
    }

    public static void sizeChanged(){
        if(size != null && !size.hasKeyboard()) size.setText(String.valueOf(build.size));
    }

    public static void setMode(Mode mode){
        build.setMode(mode);
    }

    public static void clearMode(){
        build.mode = Mode.none;
        build.plan.clear();
    }

    // ---------------------------------------------------------------- anchoring helpers

    private static final Vec2 tmp = new Vec2();

    /** The top-level frame (direct child of a hudGroup fill container) that contains the element with this name. */
    private static @Nullable Element frame(String name){
        Element e = ui.hudGroup.find(name);
        if(e == null) return null;
        while(e.parent != null && e.parent.parent != null && e.parent.parent != ui.hudGroup) e = e.parent;
        return e;
    }

    /** Stage-space bottom-left of an element, or null if it isn't on screen. */
    private static @Nullable Vec2 stagePos(@Nullable Element e){
        if(e == null || !e.visible || e.parent == null || !e.parent.visible) return null;
        return e.localToStageCoordinates(tmp.set(0f, 0f));
    }

    private static boolean shown(){
        return ui.hudfrag.shown && !ui.minimapfrag.shown() && settings.getBool("schemetools", true);
    }

    // ---------------------------------------------------------------- building

    public static void build(Group parent){
        buildingTools(parent);
        adminButtons(parent);
    }

    private static void buildingTools(Group parent){
        parent.fill(cont -> {
            cont.name = "scheme-buildingtools";
            cont.bottom().right();
            cont.visible(() -> shown() && state.isGame() && !control.input.commandMode);

            size = new TextField(String.valueOf(build.size), Styles.nodeField);
            size.setFilter(TextFieldFilter.digitsOnly);
            size.setAlignment(Align.center);
            size.changed(() -> build.resize(size.getText()));

            cont.table(Tex.buttonEdge2, pad -> {
                Runnable fill = () -> fillBuilding(pad);
                building.onFlip = fill;
                fill.run();
            }).update(pad -> {
                buildingOpen = building.fliped;
                // sit flush against the left edge of the block menu, bottom aligned with it
                Vec2 pos = stagePos(frame("inputTable"));
                float right = pos == null ? 0f : pos.x - scene.getWidth();
                float bottom = pos == null ? 0f : pos.y;
                pad.setTranslation(right, bottom);
            });
        });
    }

    private static void fillBuilding(Table pad){
        pad.clearChildren();
        if(building.fliped){
            partitionbt(pad, mode -> {
                mode.button(Icon.cancel, style, () -> {
                    control.input.block = null;
                    build.plan.clear();
                }).visible(build::isPlacing).tooltip("@cancel").row();
                mode.add(size).row();
                mode.button(Icon.up, style, () -> build.resize(1)).row();
                mode.image(Icon.resize).row();
                mode.button(Icon.down, style, () -> build.resize(-1)).row();
            });

            partitionbt(pad, mode -> {
                mode.button(Icon.menu, style, tile::show).tooltip("@select.tile").padTop(46f).row();
                setMode(mode, Icon.pick, Mode.pick);
                setMode(mode, Icon.pencil, Mode.brush);
                setMode(mode, Icon.editor, Mode.edit);
            });

            partitionbt(pad, mode -> {
                mode.button(Icon.redo, style, SchemeInput::flushLastRemoved).tooltip("@keycomb.return").padBottom(46f).row();
                setMode(mode, Icon.fill, Mode.fill);
                setMode(mode, Icon.grid, Mode.square);
                setMode(mode, Icon.commandRally, Mode.circle);
            });
        }

        // always visible column: flip + the "useful" modes
        pad.table(mode -> {
            mode.defaults().size(46f).bottom().right();
            mode.add(building).tooltip("@keycomb.toggle_bt").row();
            setMode(mode, Icon.upload, Mode.drop);
            setMode(mode, Icon.link, Mode.replace);
            setMode(mode, Icon.hammer, Mode.remove);
            setMode(mode, Icon.power, Mode.connect);
        }).bottom();
        pad.pack();
    }

    private static void fillAdmin(Table pad) {
        pad.clearChildren();
        int[] count = {0};

        partitionmb(pad, mode -> {
            mode.add(admin).tooltip("@scheme.tools");
            Runnable next = () -> {
                if (++count[0] % 6 == 0) mode.row();
            };
            setAction(mode, "blasted", "keycomb.despawn",
                    () -> { if (!admins.isRestricted(DisabledTools.DESPAWN)) admins.despawn(); });
            next.run();
            setAction(mode, "overdrive", "keycomb.teleport",
                    () -> { if (!admins.isRestricted(DisabledTools.TELEPORT)) admins.teleport(true); });
            next.run();
            setAction(mode, Icon.fileText, "keybind.scheme_rule_setter.name",
                    () -> { if (!admins.isRestricted(DisabledTools.RULESETTER) && !admins.unusable()) rulesetter.show(); });
            next.run();
            setAction(mode, Icon.admin, "keybind.adminscfg.name", adminscfg::show);
            next.run();

            if (admin.fliped) {
                setAction(mode, Icon.effect, "keybind.place_core.name",
                        () -> { if (!admins.isRestricted(DisabledTools.CORE)) admins.placeCore(); });
                next.run();
                setAction(mode, "boss", "keybind.manage_team.name",
                        () -> { if (!admins.isRestricted(DisabledTools.TEAM)) admins.manageTeam(); });
                next.run();
                setAction(mode, Icon.logic, "keybind.toggle_ai.name", ai::select);
                next.run();
                setAction(mode, Icon.image, "keybind.rendercfg.name", rendercfg::show);
                next.run();
                setAction(mode, Icon.units, "keybind.manage_unit.name",
                        () -> { if (!admins.isRestricted(DisabledTools.SPAWN)) admins.manageUnit(); });
                next.run();
                setAction(mode, Icon.add, "keycomb.spawn_unit",
                        () -> { if (!admins.isRestricted(DisabledTools.SPAWN)) admins.spawnUnits(); });
                next.run();
                setAction(mode, "corroded", "keybind.manage_effect.name",
                        () -> { if (!admins.isRestricted(DisabledTools.EFFECT)) admins.manageEffect(); });
                next.run();
                setAction(mode, Icon.production, "keybind.manage_item.name",
                        () -> { if (!admins.isRestricted(DisabledTools.ITEM)) admins.manageItem(); });
            }
        });
        pad.pack();
    }

    private static void adminButtons(Group parent){
        parent.fill(cont -> {
            cont.name = "scheme-adminbuttons";
            cont.top().left();
            cont.visible(() -> shown() && state.isGame());

            cont.table(Tex.buttonEdge4, pad -> {
                admin.onFlip = () -> fillAdmin(pad);
                fillAdmin(pad);
            }).margin(0f).update(pad -> {
                // directly below the wave/status block (or the editor block), whichever is showing
                Vec2 pos = stagePos(frame(state.rules.editor ? "editor" : "statustable"));
                float below = pos == null ? 0f : pos.y - scene.getHeight();
                pad.setTranslation(0f, below);
            });
        });
    }

    // ---------------------------------------------------------------- pieces (same structure as the mod's HudFragment)

    private static void partitionbt(Table table, Cons<Table> cons){
        table.table(cont -> {
            cont.defaults().size(46f).bottom().right();
            cons.get(cont);
        }).bottom();
        table.image().color(Pal.gray).growY().width(3f).pad(4f, 2f, 4f, 2f);
    }

    private static Cell<Table> partitionmb(Table table, Cons<Table> cons){
        return table.table(cont -> {
            cont.defaults().size(52f).left();
            cons.get(cont);
        }).left();
    }

    private static void setMode(Table table, Drawable icon, Mode mode){
        table.button(icon, check, () -> build.setMode(mode)).checked(t -> build.mode == mode).tooltip("@tooltip." + mode).row();
    }

    private static void setAction(Table table, Object icon, String tooltipKey, Runnable listener){
        Drawable drawable = icon instanceof String name ? atlas.drawable("status-" + name) : (Drawable)icon;
        table.button(drawable, style, 32f, listener).tooltip(bundle.get(tooltipKey));
    }
}
