package mindustry.client.mindcode.ui;

import arc.graphics.*;
import arc.scene.style.*;
import arc.scene.ui.TextButton.*;
import mindustry.gen.*;
import mindustry.ui.*;

/** VS Code "Dark+" inspired palette and widget styles shared by the Mindcode editor widgets. */
final class MindcodeTheme{
    static final Color
        bg = Color.valueOf("1e1e1e"),
        chrome = Color.valueOf("252526"),      //toolbar, tab strip, popups
        border = Color.valueOf("3c3c3c"),
        hover = Color.valueOf("2a2d2e"),
        pressed = Color.valueOf("37373d"),
        selectedRow = Color.valueOf("04395e"),
        statusBar = Color.valueOf("007acc"),
        primary = Color.valueOf("0e639c"),
        primaryHover = Color.valueOf("1177bb"),
        text = Color.valueOf("d4d4d4"),
        dim = Color.valueOf("858585"),
        bright = Color.valueOf("ffffff"),
        error = Color.valueOf("f48771"),
        warning = Color.valueOf("cca700"),
        info = Color.valueOf("75beff"),
        ok = Color.valueOf("89d185");

    private static TextButtonStyle ghost, primaryButton, toggle;

    private MindcodeTheme(){
    }

    static Drawable solid(Color color){
        return ((TextureRegionDrawable)Tex.whiteui).tint(color);
    }

    /** Transparent button with a subtle hover background. */
    static TextButtonStyle ghost(){
        if(ghost == null){
            ghost = new TextButtonStyle(Styles.flatt);
            ghost.up = Styles.none;
            ghost.over = solid(hover);
            ghost.down = solid(pressed);
            ghost.disabled = Styles.none;
            ghost.fontColor = text;
            ghost.overFontColor = bright;
            ghost.downFontColor = bright;
            ghost.disabledFontColor = dim;
        }
        return ghost;
    }

    /** The accented call-to-action button. */
    static TextButtonStyle primary(){
        if(primaryButton == null){
            primaryButton = new TextButtonStyle(ghost());
            primaryButton.up = solid(primary);
            primaryButton.over = solid(primaryHover);
            primaryButton.down = solid(primary);
            primaryButton.disabled = solid(primary.cpy().mul(0.6f));
            primaryButton.fontColor = bright;
            primaryButton.overFontColor = bright;
            primaryButton.downFontColor = bright;
            primaryButton.disabledFontColor = text;
        }
        return primaryButton;
    }

    /** Ghost button that stays highlighted while checked. */
    static TextButtonStyle toggle(){
        if(toggle == null){
            toggle = new TextButtonStyle(ghost());
            toggle.checked = solid(pressed);
            toggle.checkedOver = solid(pressed);
            toggle.checkedFontColor = bright;
        }
        return toggle;
    }
}
