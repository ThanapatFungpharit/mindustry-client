package mindustry.client.ui;

import arc.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.math.*;
import arc.scene.style.*;
import arc.scene.ui.Button.*;
import arc.scene.ui.ScrollPane.*;
import arc.scene.ui.ImageButton.*;
import arc.scene.ui.TextButton.*;
import arc.scene.ui.TextField.*;
import arc.scene.ui.TreeElement.*;
import arc.scene.ui.layout.*;
import arc.util.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.ui.*;

import java.lang.reflect.*;
import java.util.*;

/**
 * Flat, modern restyling of the shared UI. Applied once, right after {@link Styles#load()}, before any widget exists.
 * <p>
 * The 9-patch drawables are swapped by identity: every flat replacement is registered in a map from the original
 * drawable, and then every style field in {@link Styles} that references an original is rewritten. This reaches styles
 * that were created earlier and styles added by future upstream merges, not just the ones listed here.
 * <p>
 * Gated behind the {@link #setting} setting; disabling it restores the vanilla look after a restart.
 */
public class ClientTheme{
    /** Base surface for panels and the dialog backdrop. */
    public static final Color surface = Color.valueOf("16181f"),
    /** Slightly lighter surface for raised controls. */
    raised = Color.valueOf("262a35"),
    /** Hovered controls. */
    hover = Color.valueOf("323846"),
    /** Pressed controls. */
    pressed = Color.valueOf("3b4252"),
    /** Disabled controls. */
    disabled = Color.valueOf("1d2028"),
    /** Accent for the title rule and active state; keeps the game's accent colour. */
    accent = Pal.accent,
    /** Muted text for secondary labels. */
    muted = Color.valueOf("9aa3b5"),
    /** Invalid input and destructive actions. */
    danger = Color.valueOf("e5534b");

    public static final String setting = "clientmodernui";

    private static Drawable tint(Color c){
        return ((TextureRegionDrawable)Tex.whiteui).tint(c);
    }

    /** A flat tinted replacement that keeps the original's insets and minimum size, so layouts do not shift. */
    private static Drawable flat(Drawable base, Color c){
        Drawable d = tint(c);
        d.setLeftWidth(base.getLeftWidth());
        d.setRightWidth(base.getRightWidth());
        d.setTopHeight(base.getTopHeight());
        d.setBottomHeight(base.getBottomHeight());
        d.setMinWidth(base.getMinWidth());
        d.setMinHeight(base.getMinHeight());
        return d;
    }

    /** Fill with a 2px line along the bottom edge; used for text fields and underlined buttons. */
    private static Drawable underlined(Color fill, Color line){
        Drawable bg = tint(fill), ln = tint(line);
        BaseDrawable d = new BaseDrawable(){
            @Override
            public void draw(float x, float y, float width, float height){
                float color = Draw.getColor().toFloatBits();
                bg.draw(x, y, width, height);
                Draw.color(color); // Tinted drawables leave their tint set, which would darken the line
                ln.draw(x, y, width, Scl.scl(2f));
                Draw.color(color);
            }
        };
        d.setLeftWidth(6f);
        d.setRightWidth(6f);
        d.setTopHeight(4f);
        d.setBottomHeight(6f);
        d.setMinWidth(0f);
        d.setMinHeight(0f);
        return d;
    }

    private static Drawable navItem(Color fill, Color bar){
        Drawable bg = tint(fill), ln = tint(bar);
        BaseDrawable d = new BaseDrawable(){
            @Override
            public void draw(float x, float y, float width, float height){
                float color = Draw.getColor().toFloatBits();
                bg.draw(x, y, width, height);
                Draw.color(color); // Tinted drawables leave their tint set, which would darken the line
                ln.draw(x, y, Scl.scl(3f), height);
                Draw.color(color);
            }
        };
        return d;
    }

    /** Registers a flat replacement for the {@link Tex} drawable called {@code name}, if it exists. */
    private static void swapByName(IdentityHashMap<Object, Object> swap, String name, Color c){
        try{
            Object base = Tex.class.getField(name).get(null);
            if(base instanceof Drawable d) swap.put(base, flat(d, c));
        }catch(ReflectiveOperationException ignored){}
    }

    private static void swapByName(IdentityHashMap<Object, Object> swap, String name, Drawable replacement){
        try{
            Object base = Tex.class.getField(name).get(null);
            if(base instanceof Drawable) swap.put(base, replacement);
        }catch(ReflectiveOperationException ignored){}
    }

    /** Hover, press, checked, focus and disabled feedback on the shared styles. */
    private static void feedback(){
        Drawable checked = tint(accent.cpy().a(0.28f)), checkedSolid = tint(accent.cpy().mul(0.55f));
        try{
            for(Field f : Styles.class.getFields()){
                if(!Modifier.isStatic(f.getModifiers())) continue;
                Object v = f.get(null);
                if(v instanceof TextButtonStyle t){
                    if(t.font == Fonts.def){
                        t.overFontColor = accent.cpy().lerp(Color.white, 0.4f);
                        t.downFontColor = accent;
                        t.checkedFontColor = accent;
                    }
                    t.disabledFontColor = muted.cpy().mul(0.7f);
                    if(t.checked != null && f.getName().toLowerCase().contains("toggle")) t.checked = checked;
                }else if(v instanceof ImageButtonStyle i){
                    if(i.checked != null && f.getName().toLowerCase().contains("toggle")) i.checked = checked;
                }else if(v instanceof TextFieldStyle tf){
                    tf.messageFontColor = muted.cpy().mul(0.8f);
                }
            }
        }catch(ReflectiveOperationException e){
            Log.err("Client theme feedback states could not be applied.", e);
        }
        Styles.logicTogglet.checked = checkedSolid;

        // Sidebar style selection: tinted fill with an accent bar on the left edge
        Drawable nav = navItem(accent.cpy().a(0.18f), accent);
        Styles.flatToggleMenut.checked = nav;
        Styles.flatToggleMenut.down = nav;
        Styles.clearTogglet.checked = nav;

        // Text fields: filled box, underline lights up on focus and turns red when invalid. Scoped to the field styles only.
        for(TextFieldStyle tf : new TextFieldStyle[]{Styles.defaultField, Styles.nodeField, Styles.areaField, Styles.nodeArea}){
            tf.background = underlined(raised, hover);
            tf.focusedBackground = underlined(raised, accent);
            tf.disabledBackground = underlined(disabled, disabled);
            if(tf.invalidBackground != null) tf.invalidBackground = underlined(raised, danger);
            tf.messageFontColor = muted.cpy().mul(0.8f);
        }

        // Scrollbars: thin, muted knobs
        Drawable knob = tint(muted.cpy().a(0.5f));
        knob.setMinWidth(8f);
        knob.setMinHeight(8f);
        for(ScrollPaneStyle sp : new ScrollPaneStyle[]{Styles.defaultPane, Styles.horizontalPane, Styles.smallPane}){
            if(sp.vScrollKnob != null) sp.vScrollKnob = knob;
            if(sp.hScrollKnob != null) sp.hScrollKnob = knob;
        }
    }

    public static boolean enabled(){
        return Core.settings.getBool(setting, true);
    }

    /** Width in scaled units of the usable screen, leaving room for a dialog's own padding. */
    public static float availableWidth(float margin){
        return Core.graphics.getWidth() / Scl.scl(1f) - margin;
    }

    /** Clamps a count of columns of {@code cellWidth} to what fits on screen. */
    public static int fitColumns(float cellWidth, int min, int max){
        return Mathf.clamp((int)(availableWidth(60f) / cellWidth), min, max);
    }

    /** Restyles the shared UI. Must run after {@link Styles#load()} and {@link Tex#loadStyles()}, before any UI is built. */
    public static void apply(){
        if(!enabled()) return;

        IdentityHashMap<Object, Object> swap = new IdentityHashMap<>();
        swap.put(Tex.button, flat(Tex.button, raised));
        swap.put(Tex.buttonOver, flat(Tex.buttonOver, hover));
        swap.put(Tex.buttonDown, flat(Tex.buttonDown, pressed));
        swap.put(Tex.buttonDisabled, flat(Tex.buttonDisabled, disabled));
        swap.put(Styles.black, flat(Styles.black, surface));
        swap.put(Styles.grayPanel, flat(Styles.grayPanel, raised));
        swap.put(Styles.grayPanelDark, flat(Styles.grayPanelDark, surface));
        swap.put(Styles.flatOver, flat(Styles.flatOver, hover));
        swap.put(Styles.flatDown, flat(Styles.flatDown, pressed));
        swap.put(Tex.pane, flat(Tex.pane, surface));

        // Translucent panels keep their alpha so HUD overlays do not cover the world
        swap.put(Styles.black6, flat(Styles.black6, surface.cpy().a(0.6f)));
        swap.put(Styles.black8, flat(Styles.black8, surface.cpy().a(0.8f)));
        swap.put(Styles.black9, flat(Styles.black9, surface.cpy().a(0.9f)));

        // Other panel and edge shapes, looked up by name so a missing upstream drawable cannot break the theme
        Color panel = surface.cpy().a(0.92f);
        for(String n : new String[]{"pane2", "paneTop", "paneLeft", "paneRight", "paneSolid", "wavepane", "inventory", "buttonTrans", "buttonEdge1", "buttonEdge2", "buttonEdge3", "buttonEdge4", "buttonSideLeft", "buttonSideRight"}){
            swapByName(swap, n, panel);
        }
        swapByName(swap, "buttonSideLeftOver", hover);
        swapByName(swap, "buttonSideRightOver", hover);
        swapByName(swap, "buttonSideLeftDown", pressed);
        swapByName(swap, "buttonSideRightDown", pressed);
        swapByName(swap, "bar", raised);
        swapByName(swap, "barTop", Color.white);
        swapByName(swap, "buttonSelect", accent.cpy().a(0.35f));


        try{
            sweep(swap);
        }catch(ReflectiveOperationException e){
            Log.err("Client theme could not be applied; using the vanilla look.", e);
            return;
        }

        feedback();
        // Dialog and slider colours, which are not plain drawable swaps. Titles are white so the accent is left for active state
        Styles.defaultDialog.titleFontColor = Color.white;
        Styles.defaultDialog.stageBackground = tint(surface.cpy().a(0.93f)); // Nearly opaque so whatever is behind does not compete with the text
        // Slider: a visible track, the filled part in a translucent accent and a solid handle. Sizes are explicit because tinted drawables have none.
        Drawable track = tint(raised.cpy().lerp(Color.white, 0.08f)), fill = tint(accent.cpy().a(0.45f));
        Drawable handle = tint(accent), handleOver = tint(accent.cpy().lerp(Color.white, 0.3f));
        for(Drawable d : new Drawable[]{track, fill}){
            d.setMinHeight(34f);
        }
        handle.setMinWidth(8f);
        handle.setMinHeight(34f);
        handleOver.setMinWidth(8f);
        handleOver.setMinHeight(34f);
        Styles.defaultSlider.background = track;
        Styles.defaultSlider.knobBefore = fill;
        Styles.defaultSlider.knob = handle;
        Styles.defaultSlider.knobOver = handleOver;
        Styles.defaultSlider.knobDown = handleOver;
    }

    /** Rewrites every drawable reference in {@link Styles} (static fields and style objects) found in {@code swap}. */
    private static void sweep(IdentityHashMap<Object, Object> swap) throws ReflectiveOperationException{
        // Vanilla code reads Tex statics directly at build time, so they are rewritten as well
        for(Field f : Tex.class.getFields()){
            if(!Modifier.isStatic(f.getModifiers()) || Modifier.isFinal(f.getModifiers()) || !Drawable.class.isAssignableFrom(f.getType())) continue;
            Object r = swap.get(f.get(null));
            if(r != null) f.set(null, r);
        }

        for(Field f : Styles.class.getFields()){
            if(!Modifier.isStatic(f.getModifiers())) continue;
            Object v = f.get(null);
            if(v == null) continue;

            if(v instanceof Drawable){
                Object r = swap.get(v);
                if(r != null) f.set(null, r);
            }else if(v instanceof Style || v instanceof TreeStyle){
                for(Field sf : v.getClass().getFields()){
                    if(Modifier.isStatic(sf.getModifiers()) || !Drawable.class.isAssignableFrom(sf.getType())) continue;
                    Object r = swap.get(sf.get(v));
                    if(r != null) sf.set(v, r);
                }
            }
        }
    }
}
