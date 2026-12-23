package mindustry.client.scheme.ui;

import arc.scene.ui.*;
import mindustry.gen.*;
import mindustry.ui.*;

/** Collapse/expand toggle used by the scheme HUD panels (from Scheme Size). */
public class FlipButton extends ImageButton {

    public boolean fliped = true;
    /** Called after every flip. */
    public Runnable onFlip = () -> {};

    public FlipButton() {
        super(Icon.downOpen, new ImageButtonStyle(Styles.clearNonei));
        clicked(this::flip);
        resizeImage(Icon.downOpen.imageSize());
    }

    public void flip() {
        setChecked(fliped = !fliped);
        getStyle().imageUp = fliped ? Icon.upOpen : Icon.downOpen;
        onFlip.run();
    }

    public void set(boolean value) {
        if (fliped != value) flip();
    }
}
