package mindustry.client;

import arc.func.*;
import arc.math.*;
import arc.struct.*;
import arc.util.*;
import mindustry.*;
import mindustry.client.antigrief.*;
import mindustry.client.multiclient.*;
import mindustry.client.proxy.*;
import mindustry.client.ui.*;
import mindustry.client.utils.*;
import mindustry.content.*;
import mindustry.core.*;
import mindustry.logic.*;
import mindustry.service.*;
import mindustry.type.*;
import mindustry.ui.*;
import mindustry.ui.dialogs.SettingsMenuDialog.*;
import mindustry.ui.fragments.*;
import mindustry.world.blocks.distribution.*;
import mindustry.world.blocks.power.*;
import mindustry.world.blocks.storage.*;

import static arc.Core.*;
import static mindustry.Vars.*;

/**
 * Every setting the client adds, in one place: its name, its default, and how the settings menu shows it.
 * <p>
 * Defaults are registered before anything reads a setting (see {@link #registerDefaults}), so read them without a fallback:
 * {@code settings.getInt("starvation-delay")}. A fallback at the call site would be a second, possibly different default.
 */
public class ClientSettings{
    /** @param def null if the setting has no default of its own */
    private record Entry(String name, @Nullable Object def, @Nullable Boolp shown, @Nullable Cons<SettingsTable> add){}

    private static final Seq<Entry> client = new Seq<>(), moderation = new Seq<>();
    private static Seq<Entry> page = client;
    /** Condition for the settings being defined to show up in the menu. Their defaults are registered either way. */
    private static @Nullable Boolp shown;
    private static int lastCursedness;

    private static final StringProcessor
        plain = String::valueOf,
        percent = i -> i + "%",
        percentOrOff = i -> i == 0 ? "@off" : i + "%",
        seconds = i -> i + "s",
        unlimitedAtZero = i -> i == 0 ? "Unlimited" : String.valueOf(i),
        warningRange = i -> i == 101 ? "Always" : i == 0 ? "Never" : String.valueOf(i);
    private static final Boolc transferBool = b -> AutoTransfer.loadSettings();
    private static final Intc transferInt = i -> AutoTransfer.loadSettings();

    static{
        defineClient();
        page = moderation;
        defineModeration();
        defineHidden();
    }

    /** Makes every default known to {@link arc.Settings}. Called at launch, before settings are read; doesn't need the UI. */
    public static void registerDefaults(){
        for(Seq<Entry> entries : new Seq[]{client, moderation}){
            for(Entry e : entries) if(e.def != null) settings.defaults(e.name, e.def);
        }
    }

    /** Adds the client settings to their page of the settings menu. */
    public static void build(SettingsTable table){
        lastCursedness = settings.getInt("cursednesslevel");
        build(table, client);
    }

    /** Adds the settings of the moderation page. */
    public static void buildModeration(SettingsTable table){
        build(table, moderation);
    }

    private static void build(SettingsTable table, Seq<Entry> entries){
        for(Entry e : entries) if(e.add != null && (e.shown == null || e.shown.get())) e.add.get(table);
    }

    /** Whether unfinished features are available. */
    public static boolean experimental(){
        return settings.getBool("client-experimentals") || OS.hasProp("policone");
    }

    // Organized exactly the same as bundle.properties: text first, sliders second, checked boxes third, unchecked boxes last
    private static void defineClient(){
        category("antigrief");
        slider("reactorwarningdistance", 40, 0, 101, warningRange);
        slider("reactorsounddistance", 25, 0, 101, warningRange);
        slider("incineratorwarningdistance", 5, 0, 101, warningRange);
        slider("incineratorsounddistance", 3, 0, 101, warningRange);
        slider("slagwarningdistance", 10, 0, 101, warningRange);
        slider("slagsounddistance", 5, 0, 101, warningRange);
        check("breakwarnings", true); // Warnings for removal of certain sandbox stuff (mostly sources)
        check("powersplitwarnings", true); // FINISHME: Add a minimum building requirement and a setting for it
        check("viruswarnings", true, b -> LExecutor.virusWarnings = b);
        check("removecorenukes", false);
        check("griefalerts", true);
        slider("griefalerts-break", 25, 5, 100, 5, plain);
        slider("griefalerts-power", 8, 1, 50, 1, plain);
        slider("griefalerts-config", 25, 5, 100, 5, plain);
        check("seer-enabled", false);

        category("chat");
        slider("serverdialoglimit", 3, 1, PopupLimiter.UNLIMITED, s -> s == PopupLimiter.UNLIMITED ? "Unlimited" : String.valueOf(s));
        slider("serverpopuplimit", 10, 1, PopupLimiter.UNLIMITED, s -> s == PopupLimiter.UNLIMITED ? "Unlimited" : String.valueOf(s));
        check("clearchatonleave", true);
        check("logmsgstoconsole", true);
        check("clientjoinleave", true);
        check("showidinjoin", false);
        check("showidinjoinleave", false);
        check("highlightcryptomsg", true);
        check("highlightclientmsg", false);
        check("mentionalert", true);
        check("showclientmsgsendername", true);
        check("displayasuser", true);
        check("showuserid", false);
        check("hideserversbydefault", false); // Inverts behavior of server hiding
        check("enablechatlimit", false);
        slider("shownmessagescount", 10, 1, 25, 1, s -> {
            ChatFragment.setShownMessages();
            return String.valueOf(s);
        });

        category("controls");
        check("blockreplace", true);
        check("instantturn", true);
        check("autoboost", false);
        check("unitboosthold", true);
        check("autotarget-prefire", true);
        check("autobreakboulders", true);
        check("assumeunstrict", false);
        check("returnonmove", false);
        check("nostrafepenalty", false);
        check("decreasedrift", false);
        slider("multiclient-max", 4, 1, MultiClient.MAX_BOTS, plain); // Helper bots
        check("multiclient-rebuild", true);
        check("multiclient-debug", false);
        check("autotransfer-fromcores", true, transferBool);
        check("autotransfer-fromcontainers", true, transferBool);
        slider("autotransfer-mincoreitems", 100, 0, 2000, 50, plain, transferInt);
        slider("autotransfer-mintransfertotal", 10, 1, 100, plain, transferInt);
        slider("autotransfer-mintransfer", 2, 1, 20, plain, transferInt);
        slider("autotransfer-satisfiedpercent", 60, 0, 100, 5, percent, transferInt);
        slider("autotransfer-transferdelay", 10, 1, 60, i -> Strings.fixed(i / 60f, 2) + "s", transferInt);
        check("autotransfer-drain", false, transferBool);
        check("autotransfer-draintocontainers", false, transferBool);
        check("zerodrift", false);
        check("fastrespawn", false);

        category("graphics");
        slider("minzoom", 0, 0, 100, s -> Strings.fixed(Mathf.pow(10, 0.0217f * s) / 100f, 2) + "x");
        slider("weatheropacity", 50, 0, 100, percent);
        slider("beamdrillopacity", 100, 0, 100, 1, percent);
        slider("junctionview", 0, -1, 1, 1, s -> { Junction.setBaseOffset(s); return s == -1 ? "@client.left" : s == 1 ? "@client.right" : "Do not show"; });
        slider("spawntime", 5, -1, 60, s -> { ClientVars.spawnTime = 60 * s; if (Vars.pathfinder.thread == null) Vars.pathfinder.start(); return s == -1 ? "Solid Line" : s == 0 ? "@off" : String.valueOf(s); });
        slider("traveltime", 10, 0, 60, s -> { ClientVars.travelTime = 60f / s; return s == 0 ? "@off" : String.valueOf(s); });
        slider("formationopacity", 30, 10, 100, 5, s -> { UnitType.formationAlpha = s / 100f; return s + "%"; });
        slider("hitboxopacity", 0, 0, 100, 5, s -> { UnitType.hitboxAlpha = s / 100f; return s == 0 ? "@off" : s + "%"; });
        slider("transferrangeopacity", 0, 0, 100, 5, percentOrOff);
        check(ClientTheme.setting, true); // Flat modern theme, applies on restart
        check("tilehud", true);
        check("lighting", true);
        check("placementfragmentsearch", true);
        check("junctionflowratedirection", false, s -> Junction.flowRateByDirection = s);
        check("drawwrecks", true);
        check("drawallitems", true, i -> UnitType.drawAllItems = i);
        check("drawpath", true);
        check("selectionsizeoncursor", true);
        check("drawselectionvanilla", false);
        check("drawcursors", false);
        check("drawdisplayborder", false);
        check("tracelogicunits", false);
        check("enemyunitranges", false);
        check("allyunitranges", false);
        check("highlightselectedgraph", true, i -> content.blocks().<BeamNode>each(b -> b instanceof BeamNode, b -> b.configurable = i));
        check("highlighthoveredgraph", false);
        check("mobileui", false, i -> mobile = !mobile);
        check("showreactors", false);
        check("showdomes", false);
        check("allowinvturrets", true);
        check("showtoasts", true);
        check("unloaderview", false, i -> Unloader.drawUnloaderItems = i);
        check("customnullunloader", false, i -> Unloader.customNullLoader = i);
        slider("cursednesslevel", 1, 0, 4, s -> CursednessLevel.fromInteger(s).name(), s -> {
            if(Vars.ui.menufrag.renderer != null && Vars.state.isMenu() && s != lastCursedness){
                Vars.ui.menufrag.renderer.refresh();
                lastCursedness = s;
            }
        });
        check("logiclinkorder", false);
        check("showcutscenes", true);
        check("powerinfo", true);
        check("activemodesdisplay", true);
        check("useiconslogs", false);
        check("colorizelogs", false);
        check("showmassdriverdistance", false);
        check("blockhpbars", true);
        check("aimcursor", true);
        check("overloadalarm", true);
        check("overloadalarm-notify", true);
        slider("overloadalarm-delay", 5, 1, 30, 1, seconds);
        check("deathmarker", true);
        check("deathreport", true);
        check("starvation", true);
        check("starvation-notify", false);
        slider("starvation-delay", 10, 1, 60, 1, seconds);
        check("coreforecast", true);
        check("queueforecast", true);
        check("ammooverlay", true);
        slider("ammooverlay-threshold", 25, 5, 70, 5, percent);
        check("wavewarnings", true);
        slider("wavewarnings-ahead", 10, 1, 30, 1, plain);
        check("schematiccheck", true);
        check("alwaysfullnumbers", false);
        check("enableunderwaterenv", true);
        check("alwaysshowteams", false);
        check("playerliststyle", true);

        category("autodrill");
        slider("autodrill-mechanical-max-tiles", 200, 25, 500, 25, plain);
        slider("autodrill-mechanical-min-ores", 1, 1, 4, 1, plain);
        slider("autodrill-pneumatic-max-tiles", 150, 25, 500, 25, plain);
        slider("autodrill-pneumatic-min-ores", 2, 1, 4, 1, plain);
        slider("autodrill-laser-max-tiles", 100, 25, 500, 25, plain);
        slider("autodrill-laser-min-ores", 5, 1, 9, 1, plain);
        slider("autodrill-airblast-max-tiles", 100, 25, 500, 25, plain);
        slider("autodrill-airblast-min-ores", 9, 1, 16, 1, plain);
        slider("autodrill-optimization-quality", 2, 1, 10, 1, plain);
        check("autodrill-place-water-extractors", true);
        check("autodrill-multiple-outlets", true);
        check("autodrill-link-existing-bridges", false);
        slider("autodrill-tile-max-tiles", 300, 25, 1000, 25, plain);
        slider("autodrill-tile-min-efficiency", 50, 0, 100, 5, percent);
        check("autodrill-tile-power-nodes", true);

        category("mindcode");
        check("mindcode-autocomplete", true);
        check("mindcode-autoopen", true);
        slider("mindcode-tabsize", 4, 2, 8, 1, plain);

        category("scheme");
        check("schemetools", true);

        category("proxy");
        check("proxy-enabled", false);
        text("proxy-address", "");
        text("proxy-port", String.valueOf(ConnectionProxy.DEFAULT_PORT));
        text("proxy-user", "");
        custom("proxy-password", "", ProxySettings::password);
        custom("proxy-test", null, ProxySettings::test);

        category("misc");
        custom("updateurl", null, SettingsTable::updatePref);
        text("keybind1shiftcommand", "");
        text("keybind1ctrlcommand", "");
        text("keybind1altcommand", "");
        text("keybind1command", "");
        slider("minepathcap", 5000, -100, 5000, 100, s -> s == 0 ? "Unlimited" : s == -100 ? "Never" : String.valueOf(s));
        slider("defaultbuildpathradius", 0, 0, 250, 5, unlimitedAtZero);
        slider("modautoupdate", 1, 0, 2, s -> s == 0 ? "@off" : s == 1 ? "In Background" : "Restart Game");
        slider("processorstatementscale", 80, 10, 100, 1, s -> String.format("%.2fx", s/100f)); // This is the most scuffed setting you have ever seen
        slider("automapvote", 0, 0, 4, s -> s == 0 ? "Never" : s == 4 ? "Random vote" : "Always " + new String[]{"downvote", "novote", "upvote"}[--s]);
        slider("pingexecutorthreads", OS.isWindows && !OS.is64Bit ? 5 : 65, 5, 105, 5, s -> s > 100 ? "Unlimited" : String.valueOf(s));
        slider("maxschematicslisted", 300, 0, 3000, 150, unlimitedAtZero);
        text("defaultbuildpathargs", "self"); // Keep it to just self. Skill issue players going afk make this too problematic otherwise. FINISHME: Add an afk detection system and revert this once we can reliably detect afk players and allow others to stop their pathing
        text("defaultminepathargs", "all");
        text("gamejointext", "");
        text("gamewintext", "");
        text("gamelosetext", "");
        check("autoupdate", true, i -> becontrol.checkUpdates = i);
        check("discordrpc", true, i -> platform.toggleDiscord(i));
        check("confirmexit", true, i -> Vars.confirmExit = i);
        check("pathnav", true);
        check("nyduspadpatch", true);
        check("forceallowschematics", true);
        check("blockfishannoyances", true);
        check("autorestart", true);
        check("realautorestart", !OS.hasProp("running-under-external-launcher"));
        check("onjoinfixcode", true);
        check("downloadmusic", true);
        check("downloadsound", true);
        check("schematicmenuexporttags", true);
        check("schematicbrowserimporttags", true);
        check("schematicuicarryover", false);
        check("uselocalizedname", true);
        check("hidebannedblocks", false);
        check("allowjoinany", false);
        check("debug", false, i -> Log.level = i ? Log.LogLevel.debug : Log.LogLevel.info); // Sets the log level to debug
        when(() -> steam, () -> check("unlockallachievements", false, i -> { Structs.each(Achievement::complete, Achievement.all); settings.remove("unlockallachievements"); }));
        check("automega", false, i -> ui.unitPicker.type = i ? UnitTypes.mega : ui.unitPicker.type);
        check("processorconfigs", false);
        check("attemwarfare", false);
        check("removeatteminsteadoffixing", false);
        check("circleassist", false);
        check("ignoremodminversion", false);
        check("betterenemyblocktapping", false);
        check("autoohno", false);
        check("client-experimentals", false);

        when(ClientSettings::experimental, () -> {
            category("experimental");
            check("trackcoreitems", false, i -> CoreItemsDisplay.trackItems = i && !net.server());
            check("modiconloadingoptimization", false);

            check("seer-warnings", false);
            check("seer-scoring", false);
            check("seer-autokick", false);
            slider("seer-warnthreshold", 10, 0, 50, plain);
            slider("seer-autokickthreshold", 20, 0, 50, plain);
            slider("seer-scoredecayinterval", 1, 0, 10, i -> i * 30 + "s");
            slider("seer-scoredecay", 5, 0, 20, plain);
            slider("seer-reactorscore", 8, 0, 10, plain);
            slider("seer-reactordistance", 5, 0, 20, plain);
            slider("seer-configscore", 3, 0, 50, i -> String.valueOf(i / 5f)); // 0.60
            slider("seer-configdistance", 20, 0, 100, plain);
            slider("seer-proclinkthreshold", 20, 0, 80, plain);
            slider("seer-proclinkscore", 10, 0, 50, plain);
        });
    }

    private static void defineModeration(){
        check("modenabled", true, b -> Client.INSTANCE.setLeaves(b ? new Moderation() : null));
        slider("leavecount", 100, 5, 1000, 10, plain);
    }

    /** Settings without an entry in the menu: changed by commands, hotkeys and dialogs of their own. */
    private static void defineHidden(){
        // Commands
        hidden("fooprefix", "!");
        hidden("assistdistance", 5f);
        hidden("circleassistspeed", 0.25f);
        hidden("commpicquality", 0.5f);
        hidden("multiclient-mode", "auto");
        hidden("multiclient-prefix", "Helper");
        hidden("mentionkeywords", "");
        hidden("showallturrets", false);
        hidden("autostats", false);
        hidden("logplayerdata", false);
        hidden("logntp", false);
        // Toggles and dialogs
        hidden("autotransfer", false);
        hidden("autoresearch", false);
        hidden("savemaponend", false);
        hidden("schematicrepositories", "MindustryDesignIt/design-it");
        hidden("hiddenschematicrepositories", "");
        hidden("adminsenabled", false);
        hidden("adminsalways", false);
        hidden("adminsstrict", false);
        hidden("adminsway", 0);
        // Internal
        hidden("maxsyncbackgroundtaskduration", 15);
        hidden("changeHash", 0);
        hidden("lastfloodcompatupdate", 0L);
    }

    private static void add(String name, @Nullable Object def, @Nullable Cons<SettingsTable> add){
        page.add(new Entry(name, def, shown, add));
    }

    /** Shows the settings defined in {@code settings} only if {@code condition} holds when the menu is built. */
    private static void when(Boolp condition, Runnable settings){
        shown = condition;
        settings.run();
        shown = null;
    }

    private static void hidden(String name, Object def){
        add(name, def, null);
    }

    private static void custom(String name, @Nullable Object def, Cons<SettingsTable> add){
        add(name, def, add);
    }

    private static void category(String name){
        add(name, null, t -> t.category(name));
    }

    private static void check(String name, boolean def){
        check(name, def, null);
    }

    private static void check(String name, boolean def, @Nullable Boolc changed){
        add(name, def, t -> t.checkPref(name, def, changed));
    }

    private static void text(String name, String def){
        add(name, def, t -> t.textPref(name, def));
    }

    private static void slider(String name, int def, int min, int max, StringProcessor s){
        slider(name, def, min, max, 1, s, null);
    }

    private static void slider(String name, int def, int min, int max, int step, StringProcessor s){
        slider(name, def, min, max, step, s, null);
    }

    private static void slider(String name, int def, int min, int max, StringProcessor s, Intc changed){
        slider(name, def, min, max, 1, s, changed);
    }

    private static void slider(String name, int def, int min, int max, int step, StringProcessor s, @Nullable Intc changed){
        add(name, def, t -> t.sliderPref(name, def, min, max, step, s, changed));
    }
}
