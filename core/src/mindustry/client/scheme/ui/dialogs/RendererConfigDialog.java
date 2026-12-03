package mindustry.client.scheme.ui.dialogs;

import arc.func.Boolc;
import arc.func.Boolp;
import arc.func.Cons;
import arc.graphics.Color;
import arc.scene.ui.ScrollPane;
import arc.scene.ui.TextButton;
import arc.scene.ui.layout.Table;
import mindustry.ui.dialogs.BaseDialog;

import static arc.Core.*;
import static mindustry.Vars.*;
import static mindustry.client.scheme.SchemeVars.*;

public class RendererConfigDialog extends BaseDialog {

    public RendererConfigDialog() {
        super("@render.name");
        addCloseButton();

        partition("general.name", part -> {
            check(part, "dark",   value -> enableDarkness = value,             () -> enableDarkness);
            check(part, "fog",    value -> state.rules.fog = value,            () -> state.rules.fog);
        });

        cont.button("@keycomb.view_sets", () -> show(true)).width(320f).row();

        partition("add.name", part -> {
            check(part, "grid",   value -> render.grid = value);
            check(part, "ruler",  value -> render.ruler = value);
            check(part, "info",   value -> render.unitInfo = value);
        });

        cont.labelWrap("@render.desc").labelAlign(2, 8).padTop(16f).width(320f).get().getStyle().fontColor = Color.lightGray;
    }

    private void partition(String title, Cons<Table> cons) {
        cont.add("@category." + title).padTop(16f).row();
        cont.table(cons).left().row();
    }

    private void check(Table table, String name, Boolc listener) {
        check(table, name, listener, null);
    }

    private void check(Table table, String name, Boolc listener, Boolp checked) {
        table.check("@render." + name, listener).left().with(check -> {
            if (checked != null) check.update(() -> check.setChecked(checked.get()));
        }).row();
    }

    public void show(boolean graphics) {
        if (graphics) ui.settings.show();
        else show();
    }

}
