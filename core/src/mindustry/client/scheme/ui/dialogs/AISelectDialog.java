package mindustry.client.scheme.ui.dialogs;

import arc.Events;
import arc.graphics.Color;
import arc.graphics.g2d.TextureRegion;
import arc.struct.Seq;
import mindustry.ai.types.*;
import mindustry.client.scheme.ui.List;
import mindustry.content.UnitTypes;
import mindustry.entities.units.AIController;
import mindustry.game.EventType.*;
import mindustry.gen.Icon;
import mindustry.graphics.Pal;
import mindustry.type.UnitType;
import mindustry.ui.dialogs.BaseDialog;

import static mindustry.Vars.*;

/**
 * Lets the player's unit be driven by one of the vanilla unit AIs.
 * Mining, building, repairing and player assist are left to the client's own
 * auto mine / auto build / auto repair / assist paths, so those AIs aren't offered here.
 */
public class AISelectDialog extends BaseDialog {

    public AIController ai;
    public List<UnitAI> list;

    public AISelectDialog() {
        super("@select.ai");
        addCloseButton();

        hidden(() -> {
            if (ai instanceof MissileAI missile) missile.shooter = player.unit();
        });

        Events.run(WorldLoadEvent.class, this::deselect);

        Seq<UnitAI> units = Seq.with(
                new UnitAI(null, null),
                new UnitAI(UnitTypes.oct, new DefenderAI()),
                new UnitAI(UnitTypes.crawler, new SuicideAI()),
                new UnitAI(UnitTypes.dagger, new GroundAI()),
                new UnitAI(UnitTypes.flare, new FlyingAI()),
                new UnitAI(UnitTypes.renale, new HugAI()),
                new UnitAI(content.unit("scathe-missile"), new MissileAI()));
        units.removeAll(u -> u.type == null && u.ai != null); // e.g. scathe-missile missing in this version

        list = new List<>(units::each, UnitAI::name, UnitAI::icon, unit -> Pal.accent);
        list.build(cont);
        list.onChanged = unit -> ai = unit.ai;
        cont.row();

        cont.labelWrap("@select.ai.tooltip").labelAlign(2, 8).padTop(16f).width(400f).get().getStyle().fontColor = Color.lightGray;
        shown(list::rebuild);
    }

    public void update() {
        ai.unit(player.unit());
        ai.updateUnit();
        player.shooting = player.unit().isShooting;
    }

    public void select() {
        show();
    }

    public void deselect() {
        ai = null;
    }

    public static class UnitAI {
        public final UnitType type;
        public final AIController ai;

        public UnitAI(UnitType type, AIController ai) {
            this.type = type;
            this.ai = ai;
        }

        public String name() {
            return type != null ? type.localizedName : "@keycomb.reset_ai";
        }

        public TextureRegion icon() {
            return type != null ? type.uiIcon : Icon.none.getRegion();
        }
    }
}
