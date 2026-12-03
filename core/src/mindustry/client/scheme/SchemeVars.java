package mindustry.client.scheme;

import arc.*;
import arc.util.*;
import mindustry.client.scheme.tools.*;
import mindustry.client.scheme.tools.admins.*;
import mindustry.client.scheme.ui.*;
import mindustry.client.scheme.ui.dialogs.*;
import mindustry.game.*;
import mindustry.type.*;

import static arc.Core.*;
import static mindustry.Vars.*;

/**
 * Admin, building, renderer and AI tools ported from the Scheme Size Port mod
 * (original by xzxADIxzx, port by 00SunRay00 & RE2b2m22).
 * The mod's replacement input handler, HUD, player list, console and schematics loader are not ported;
 * the client hooks into its own versions instead (see {@link SchemeInput} and {@link SchemeHud}).
 */
public class SchemeVars {

    public static boolean loaded;

    public static RuleSetterDialog rulesetter;
    public static AdminsTools admins;
    public static RendererTools render;
    public static BuildingTools build;
    public static UnitsCache units;

    public static AdminsConfigDialog adminscfg;
    public static RendererConfigDialog rendercfg;

    public static AISelectDialog ai;
    public static TeamSelectDialog team;
    public static TileSelectDialog tile;

    public static ContentSelectDialog<UnitType> unit;
    public static ContentSelectDialog<StatusEffect> effect;
    public static ContentSelectDialog<Item> item;

    public static ImageParserDialog parser;
    public static ServerUtils serverUtils;

    /** Called from Client.initialize(), before content and UI exist. */
    public static void init(){
        Events.on(EventType.ClientLoadEvent.class, e -> {
            try{
                load();
            }catch(Throwable t){
                Log.err("[Scheme] Failed to load scheme tools", t);
            }
        });
    }

    private static void load(){
        ServerIntegration.load();
        MessageQueue.load();
        RainbowTeam.load();

        Events.on(EventType.WorldLoadEndEvent.class, event -> {
            // the save or server may apply content patches before the map ends loading,
            // so the content lists are rebuilt for the patched content
            updateContent();
            if(settings.getInt("adminsway", 0) == 3) admins = AdminsConfigDialog.detectTools();
        });

        rulesetter = new RuleSetterDialog();
        admins = AdminsConfigDialog.getTools();
        render = new RendererTools();
        build = new BuildingTools();
        adminscfg = new AdminsConfigDialog();
        rendercfg = new RendererConfigDialog();

        units = new UnitsCache();

        ai = new AISelectDialog();
        team = new TeamSelectDialog();
        tile = new TileSelectDialog();

        parser = new ImageParserDialog();
        serverUtils = new ServerUtils();
        serverUtils.init();

        units.load();
        updateContent();

        renderer.addEnvRenderer(0, render::draw);
        SchemeHud.build(ui.hudGroup);

        loaded = true;
    }

    private static void updateContent(){
        units.refresh();

        // the number itself is in the editable field next to the label, so the label keeps only the unit
        unit = new ContentSelectDialog<>("@select.unit", content.units(), 0, 100, 1, value -> value == 0 ? "@select.unit.clear" : unitName("select.units"));
        effect = new ContentSelectDialog<>("@select.effect", content.statusEffects(), 0, 500 * 3600, 60, value -> value == 0 ? "@select.effect.clear" : unitName("select.seconds"));
        effect.inputScale = 60f; // the slider holds ticks, the input is in seconds
        effect.inputFloor = 0f; // 0 clears effects, negative durations make no sense
        item = new ContentSelectDialog<>("@select.item", content.items(), -1000000, 1000000, 500, value -> value == 0 ? "@select.item.clear" : unitName("select.items"));
    }

    /** "{0} seconds" -> "seconds": the existing keys, translated in every bundle, without the number. */
    private static String unitName(String key){
        return bundle.format(key, "").trim();
    }
}
