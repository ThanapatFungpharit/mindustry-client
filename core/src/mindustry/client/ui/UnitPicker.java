package mindustry.client.ui;

import arc.*;
import arc.input.*;
import arc.scene.ui.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import mindustry.ai.types.*;
import mindustry.client.*;
import mindustry.client.navigation.*;
import mindustry.client.utils.*;
import mindustry.content.*;
import mindustry.entities.*;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.type.*;
import mindustry.ui.*;
import mindustry.ui.dialogs.*;

import static mindustry.Vars.*;

// FINISHME: Refactor the event stuff, its horrible
public class UnitPicker extends BaseDialog {
    private static final int maxResults = 10;
    public UnitType type;
    Seq<UnitType> sorted = content.units().copy();

    public UnitPicker(){
        super("@client.unitpicker.title");

        onResize(this::build);
        shown(this::build);
        setup();
        keyDown(KeyCode.enter, () -> pickUnit(sorted.first()));
    }

    void build(){
        cont.clear();
        buttons.clear();
        addCloseButton();

        Table results = new Table();
        TextField searchField = UiPartsKt.searchBar(cont, text -> {
            sorted.sort(b -> ClientUtils.biasedLevenshtein(text, b.localizedName));
            rebuildResults(results);
            return kotlin.Unit.INSTANCE;
        });
        rebuildResults(results);
        cont.pane(results).grow().maxWidth(UiPartsKt.CONTENT_WIDTH).scrollX(false);

        Core.app.post(searchField::requestKeyboard);
    }

    /** Lists the best matches; the first one is what enter picks. */
    private void rebuildResults(Table results){
        results.clear();
        results.top();
        for(int i = 0; i < Math.min(maxResults, sorted.size); i++){
            UnitType unit = sorted.get(i);
            results.button(b -> {
                b.left().margin(6f, 12f, 6f, 12f);
                b.image(unit.uiIcon).size(iconLarge).scaling(Scaling.fit).padRight(12f);
                b.add(unit.localizedName).growX().left();
            }, Styles.grayt, () -> pickUnit(unit)).growX().pad(3f).row();
        }
    }

    /** Called whenever a new unit is added. */
    public void handle(Unit unit){
        if (type != unit.type || unit.team != player.team() || !state.rules.possessionAllowed || Navigation.currentlyFollowing instanceof MinePath mp && mp.getNewGame()) return;

        Call.unitControl(player, unit); // FINISHME: Handle as config due to ratelimit
        type = null;

        Timer.schedule(() -> Core.app.post(() -> {
            if (!announceResult(unit)) Log.err("???"); // This happens sometimes, idk man FINISHME: Cleanup
        }), net.client() ? netClient.getPing() / 1000f + .3f : 0);

    }

    /** Says whether the player got {@code unit}, and keeps looking for another one of its type if not. @return false if nobody controls it */
    private boolean announceResult(Unit unit){
        if(unit.isLocal()){
            Notify.toast("@client.unitpicker.success");
            return true;
        }
        type = unit.type;
        if(!unit.isPlayer()) return false;
        Notify.toast(Core.bundle.format("client.unitpicker.alreadyinuse", unit.type, unit.getPlayer().name));
        return true;
    }

    public boolean pickUnit(UnitType type){
        return pickUnit(type, player.x, player.y, false);
    }
    public boolean pickUnit(UnitType type, float x, float y, boolean fast) {
        hide();
        if (type == null || !state.rules.possessionAllowed) return false; // FINISHME: Message when possession not allowed
        var found = findUnit(type, x, y, fast);

        if (found != null) {
            Call.unitControl(player, found); // Switch to unit FINISHME: Handle as config due to ratelimit
            Notify.toast("@client.unitpicker.success");
            this.type = null;
        } else {
            Notify.toast(Core.bundle.format("client.unitpicker.notfound", type));
            this.type = type;
        }
        return found != null;
    }

    public Unit findUnit(UnitType type) {
        return findUnit(type, player.x, player.y);
    }
    public Unit findUnit(UnitType type, float x, float y) { // FINISHME: These functions are a mess, the params aren't even used half o the time, fix this
        Unit found = Units.closest(player.team(), player.x, player.y, u -> !u.isPlayer() && u.type == type && !u.dead && !(u.controller() instanceof LogicAI)); // Non logic units
        if (found == null) found = Units.closest(player.team(), player.x, player.y, u -> !u.isPlayer() && u.type == type && !u.dead); // All units

        return found;
    }
    public Unit findUnit(UnitType type, float x, float y, boolean fast) {
        if(!fast) return findUnit(type, x, y);
        return Units.closest(player.team(), x, y, u -> !u.isPlayer() && u.type == type && !u.dead);
    }

    private void setup(){
        Events.on(EventType.UnitChangeEventClient.class, event -> {
            if (type == null || event.oldUnit == null || event.oldUnit.dead || event.oldUnit.type != type || event.oldUnit.team != player.team() || event.player.isLocal() || !state.rules.possessionAllowed || Navigation.currentlyFollowing instanceof MinePath mp && mp.getNewGame()) return;
            type = null;
            Timer.schedule(() -> Core.app.post(() -> {
                Call.unitControl(player, event.oldUnit); // FINISHME: Handle as config due to ratelimit
                Timer.schedule(() -> Core.app.post(() -> { // Delay by a frame + ping so the unit is actually unloaded in time.
                    announceResult(event.oldUnit);
                }), net.client() ? netClient.getPing()/1000f + .3f: 0);
            }), net.client() ? netClient.getPing()/1000f + .3f: 0);
        });

        Events.on(EventType.WorldLoadEvent.class, event -> {
            if (!ClientVars.syncing) {
                type = null;
                // FINISHME v8: This should try again once a second until the player unit is non null as they may take a bit to spawn.
                Time.run(120, () -> pickUnit(Core.settings.getBool("automega") && state.isGame() && (player.unit() == null || player.unit().type == null || player.unit().type != UnitTypes.mega) ? UnitTypes.mega : null));
            }
        });
    }
}
