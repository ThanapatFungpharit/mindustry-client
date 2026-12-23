package mindustry.client.ui;

import arc.*;
import arc.math.*;
import arc.scene.actions.*;
import arc.scene.ui.layout.*;
import arc.util.*;
import mindustry.gen.*;

import static mindustry.Vars.*;

/** An info toast that pops down from the top of the screen. Toasts shown at the same time are stacked. For plain text, use {@link Notify}. */
public class Toast extends Table {
    /** Holds every visible toast. */
    private static @Nullable Table holder;

    private ToastState state = ToastState.FADING_IN;
    /** When it was last reset, and how long after that it fades, in ms. */
    private long lastReset, fadeAfter;

    /** @param fadeAfter begins fading after this many seconds
     * @param fadeDuration fades over this many seconds */
    public Toast(float fadeAfter, float fadeDuration) {
        super(Tex.button);
        setFadeAfter(fadeAfter);
        holder().add(this).row();
        setTranslation(0f, getPrefHeight());
        color.a = 0f;
        addAction(Actions.sequence(Actions.parallel(Actions.translateBy(0f, -getPrefHeight(), fadeDuration, Interp.fade), Actions.fadeIn(fadeDuration, Interp.pow4)), Actions.run(() -> state = ToastState.NORMAL)));
        setOrigin(Align.bottom);
        update(() -> {
            if (state == ToastState.NORMAL && Time.timeSinceMillis(lastReset) >= this.fadeAfter) {
                state = ToastState.FADING_OUT;
                addAction(Actions.sequence(Actions.parallel(Actions.translateBy(0f, getPrefHeight(), fadeDuration, Interp.fade),
                        Actions.fadeOut(fadeDuration, Interp.pow4)), Actions.remove()));
            }
        });
    }

    /** Creates a {@link #Toast(float, float)} with a {@code fadeDuration} of 1s */
    public Toast(float fadeAfter){
        this(fadeAfter, 1f);
    }

    private static Table holder() {
        if (holder == null || holder.parent == null) holder = Core.scene.table().top();
        var visible = holder.getChildren().copy(); // Toasts that are gone leave an empty row behind: start over with the others
        holder.clearChildren();
        for (var toast : visible) holder.add(toast).row();
        var info = Core.scene.find("coreinfo");
        holder.marginTop(info == null ? 0f : info.getPrefHeight() / Scl.scl() / 2);
        holder.toFront(); // Above dialogs opened since
        return holder;
    }

    /** Hides this together with the HUD, and drops it when leaving the game. */
    public Toast hudOnly() {
        visible(() -> {
            if (mindustry.Vars.state.isMenu()) Core.app.post(this::remove);
            return ui.hudfrag.shown;
        });
        return this;
    }

    /** Number of seconds until it fades. */
    public void setFadeAfter(float fadeTime) {
        this.fadeAfter = (long)(fadeTime * 1000);
        lastReset = Time.millis();
    }

    private enum ToastState { FADING_IN, NORMAL, FADING_OUT }
}
