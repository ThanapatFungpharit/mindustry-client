package mindustry.client.ui;

import arc.graphics.*;
import arc.scene.ui.*;
import arc.scene.ui.Label.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import mindustry.graphics.*;
import mindustry.ui.*;

public class StupidMarkupParser {
    private static final LabelStyle headingStyle = new LabelStyle(Fonts.def, ClientTheme.heading());
    private static final LabelStyle itemStyle = new LabelStyle(Fonts.def, Color.lightGray);

    public static Table format(String input) {
        // remove block comments
        input = input.replaceAll("/\\*\\*(.|\\s)*?\\*/", "!!");
        // remove normal comments
        input = input.replaceAll("//.*^$", "");
        // make \n actually function
        input = input.replace("\\n", "\n * ");

        String[] lines = input.split("\n");
        Seq<Label> elements = new Seq<>();
        for (String line : lines) {
            if (line.startsWith("# ")) {
                line = line.replace("# ", "\n");
                elements.add(new Label(line, headingStyle));
            }

            if (line.startsWith(" * ")) {
                Label label = new Label("• " + line.substring(3), itemStyle);
                elements.add(label);
            }
        }
        Table table = new Table().margin(10);
        elements.each(e -> table.add(e).left().growX().wrap().padBottom(4f).getTable().row());
        return table;
    }
}
