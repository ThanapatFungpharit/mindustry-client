package mindustry.client.ui;

import arc.*;
import arc.graphics.g2d.*;
import arc.scene.ui.*;
import arc.scene.ui.layout.*;
import arc.util.*;
import mindustry.*;
import mindustry.client.antigrief.*;
import mindustry.core.*;
import mindustry.gen.*;
import mindustry.world.*;


public class TileInfoFragment extends Table {
    public static int[] lastPos = new int[]{-1};

    private static final int displayLogs = 7; // Number of logs to display

    public TileInfoFragment() { // FINISHME: Rewrite this in a non horrible way in kotlin, this is horrendous
        boolean panel = ClientTheme.hud();
        setBackground(panel ? ClientTheme.hudPanel : Tex.wavepane);
        if (!panel) marginRight(6);
        Image img = new Image();
        add(img).size(panel ? 40 : 63).padRight(6);
        Label label = new Label("");
        var cell = add(label);
        if (!panel) cell.height(126); // The panel is only as tall as its logs
        visible(() -> Core.settings.getBool("tilehud"));
        var builder = new StringBuilder();
        update(() -> {
            Tile hovered = Vars.control.input.cursorTile();
            if (hovered == null) {
                img.setDrawable(Icon.none);
                label.setText("");
                return;
            } else if (hovered.block() == null) {
                img.setDrawable(hovered.floor().uiIcon);
                label.setText("");
                return;
            } else if (lastPos[0] == hovered.pos()) {
                return;
            }
            lastPos[0] = hovered.pos();

            TextureRegion icon = hovered.block().uiIcon;
            img.setDrawable(icon.found() ? icon : hovered.floor().uiIcon);
            var record = TileRecords.INSTANCE.get(hovered);
            if (record == null) return;
            var pending = NetworkTileLogs.INSTANCE.logsPending(hovered);
            var logs = record.lastLogs(displayLogs);

            builder.setLength(0);
            for (var item : logs) builder.append(item.toShortString()).append(" (").append(UI.formatMinutesFromMillis(Time.timeSinceMillis(item.getTime().toEpochMilli()))).append(")\n");
            if (pending && logs.size() < displayLogs) builder.append(Core.bundle.get("client.tilelogs.pending")).append("\n"); // Append if the logs aren't already full since these are always older than client logs
            label.setText(builder.length() == 0 ? "" : builder.substring(0, builder.length() - 1)); // This is awful
        });
    }
}
