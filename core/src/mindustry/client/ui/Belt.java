package mindustry.client.ui;

import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.math.*;
import arc.scene.style.*;
import arc.util.*;

/**
 * The open main menu entry: solid accent that breaks up into the checker of a missing texture on the side of the submenu.
 * The checker runs toward the submenu when the entry is opened, then coasts to a stop.
 */
public class Belt extends BaseDrawable{
    /** Distance the checker runs, in cells. Even, so it comes to rest on whole cells. */
    private static final float travel = 10f;
    private static final float coastSeconds = 0.45f;
    private static final int rows = 4, columns = 6;

    private long started = Time.millis();

    /** Sets the belt in motion. */
    public void run(){
        started = Time.millis();
    }

    @Override
    public void draw(float x, float y, float width, float height){
        Color parent = Draw.getColor();
        float previous = parent.toFloatBits(), alpha = parent.a;

        Draw.color(ClientTheme.accent, alpha);
        Fill.crect(x, y, width, height);

        float seconds = Time.timeSinceMillis(started) / 1000f;
        float moved = travel * (1f - (float)Math.exp(-seconds / coastSeconds));
        float cell = height / rows, right = x + width, left = Math.max(x, right - cell * columns);
        float shift = Mathf.mod(moved, 2f); // The checker repeats every two cells

        for(int column = -2; column < columns; column++){
            // Cells are cut off at both ends instead of popping in and out
            float from = Math.max(left, right - cell * (columns - column - shift)), to = Math.min(right, right - cell * (columns - column - shift - 1f));
            if(to <= from) continue;
            float fade = Mathf.clamp(((from + to) / 2f - left) / (right - left) * 1.2f);
            Draw.color(ClientTheme.surface, alpha * fade);
            for(int row = Mathf.mod(column, 2); row < rows; row += 2){
                Fill.crect(from, y + row * cell, to - from, cell);
            }
        }
        Draw.color(previous);
    }
}
