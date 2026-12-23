package mindustry.client.ui;

import arc.*;
import arc.func.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.math.*;
import arc.scene.*;
import arc.scene.style.*;
import arc.scene.ui.*;
import arc.scene.ui.Button.*;
import arc.scene.ui.ScrollPane.*;
import arc.scene.ui.ImageButton.*;
import arc.scene.ui.TextButton.*;
import arc.scene.ui.TextField.*;
import arc.scene.ui.TreeElement.*;
import arc.scene.ui.layout.*;
import arc.util.*;
import mindustry.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.ui.*;

import java.lang.reflect.*;
import java.util.*;

/**
 * Restyles the shared UI after the client's name: the magenta and black that games show in place of a missing texture. Plates are a
 * violet black and whatever is active is solid magenta; the checker itself only appears on the {@link Belt}. Applied once, right after {@link Styles#load()}, before any widget exists.
 * <p>
 * The 9-patch drawables are swapped by identity: every replacement is registered in a map from the original
 * drawable, and then every style field in {@link Styles} that references an original is rewritten. This reaches styles
 * that were created earlier and styles added by future upstream merges, not just the ones listed here.
 * <p>
 * Gated behind the {@link #setting} setting; disabling it restores the vanilla look after a restart.
 */
public class ClientTheme{
    /** Base surface for panels and the dialog backdrop. */
    public static final Color surface = Color.valueOf("120d18"),
    /** Slightly lighter surface for raised controls. */
    raised = Color.valueOf("2b2138"),
    /** Hovered controls. */
    hover = Color.valueOf("45335a"),
    /** Pressed controls. */
    pressed = Color.valueOf("1a1322"),
    /** Disabled controls. */
    disabled = Color.valueOf("17121d"),
    /** Active state and the main action only. Magenta, which cannot be mistaken for the amber the game marks its own information with. */
    accent = Color.valueOf("f45ee6"),
    /** Muted text for secondary labels. */
    muted = Color.valueOf("ada2bd"),
    /** Section headings: a pale relative of the accent, so that they do not look active. */
    heading = Color.valueOf("e3b5ff"),
    /** The second color of the loading screen, next to the accent. */
    loadingSecondary = Color.valueOf("6a3fb0"),
    /** Invalid input and destructive actions. Leans to orange to stay apart from the accent. */
    danger = Color.valueOf("ff7a52");

    public static final String setting = "clientmodernui";

    /** Entries of the main menu and of page lists. The open main menu entry is drawn as a {@link Belt}. */
    public static TextButtonStyle menuEntry, navEntry;
    /** The button that carries out what a dialog is about. */
    public static TextButtonStyle primary;
    public static final Belt belt = new Belt();
    /** Distance of HUD panels from the edges of the screen, and between each other. */
    public static final float hudInset = 6f, hudGap = 4f;
    /** Background of the panels of the HUD: see-through enough to notice what moves behind them. */
    public static Drawable hudPanel;
    /** Background of a HUD toggle that is on. */
    public static Drawable hudActive;
    /** Tabs and tools of the HUD. The selected one is filled with the accent. */
    public static ImageButtonStyle hudTab;

    private static Drawable tint(Color c){
        return ((TextureRegionDrawable)Tex.whiteui).tint(c);
    }

    /** Like {@link #tint}, but puts the previous color back, for parts that are drawn right after each other. */
    private static Drawable part(Color c){
        Drawable fill = tint(c);
        return new BaseDrawable(){
            @Override
            public void draw(float x, float y, float width, float height){
                float previous = Draw.getColor().toFloatBits();
                fill.draw(x, y, width, height);
                Draw.color(previous);
            }
        };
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
                        t.checkedFontColor = Color.white;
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

    /** Whether the HUD uses the client's layout of separate panels. The touch layout is kept as it is. */
    public static boolean hud(){
        return enabled() && !Vars.mobile;
    }

    /** Whether there is too little room for every HUD panel at its full size. */
    public static boolean hudNarrow(){
        return availableWidth(0f) < 1300f;
    }

    /** Width in scaled units of the usable screen, leaving room for a dialog's own padding. */
    public static float availableWidth(float margin){
        return Core.graphics.getWidth() / Scl.scl(1f) - margin;
    }

    /** {@code width}, or as much of it as fits on screen. */
    public static float fitWidth(float width){
        return Math.min(width, availableWidth(60f));
    }

    /** Clamps a count of columns of {@code cellWidth} to what fits on screen. */
    public static int fitColumns(float cellWidth, int min, int max){
        return Mathf.clamp((int)(availableWidth(60f) / cellWidth), min, max);
    }

    /** Color of labels that divide a long list, which are read less often than its content. */
    public static Color subheading(){
        return enabled() ? muted : Pal.gray;
    }

    /** A square socket, filled while checked: the still version of {@link ToggleSwitch}. */
    private static class CheckMark extends BaseDrawable{
        private final Color color;
        private final boolean on;

        CheckMark(Color color, boolean on){
            this.color = color;
            this.on = on;
        }

        CheckMark metrics(Drawable base){
            setMinWidth(base.getMinWidth());
            setMinHeight(base.getMinHeight());
            return this;
        }

        @Override
        public void draw(float x, float y, float width, float height){
            float previous = Draw.getColor().toFloatBits(), alpha = Draw.getColor().a;
            float cx = x + width / 2f, cy = y + height / 2f, half = Math.min(width, height) * 0.34f, stroke = Scl.scl(2f);
            Draw.color(color.r, color.g, color.b, color.a * alpha);
            Fill.square(cx, cy, half);
            Draw.color(surface.r, surface.g, surface.b, alpha);
            Fill.square(cx, cy, half - stroke);
            if(on){
                Draw.color(color.r, color.g, color.b, color.a * alpha);
                Fill.square(cx, cy, half - stroke * 2.5f);
            }
            Draw.color(previous);
        }
    }

    /** Restyles the shared UI. Must run after {@link Styles#load()} and {@link Tex#loadStyles()}, before any UI is built. */
    public static void apply(){
        if(!enabled()) return;

        IdentityHashMap<Object, Object> swap = new IdentityHashMap<>();
        swap.put(Tex.button, new Plate(raised, true).metrics(Tex.button));
        swap.put(Tex.buttonOver, new Plate(hover, true).metrics(Tex.buttonOver));
        swap.put(Tex.buttonDown, new Plate(pressed, false).metrics(Tex.buttonDown));
        swap.put(Tex.buttonDisabled, new Plate(disabled, false).metrics(Tex.buttonDisabled));
        swap.put(Styles.black, flat(Styles.black, surface));
        swap.put(Styles.grayPanel, flat(Styles.grayPanel, raised));
        swap.put(Styles.grayPanelDark, flat(Styles.grayPanelDark, surface));
        swap.put(Styles.flatOver, flat(Styles.flatOver, hover));
        swap.put(Styles.flatDown, flat(Styles.flatDown, pressed));
        swap.put(Tex.pane, flat(Tex.pane, surface));

        // Translucent panels keep their alpha so HUD overlays do not cover the world
        // The lighter ones only ever back short notes and popups over the world, which need more than a tint to be read on snow or sand
        swap.put(Styles.black3, new Plate(surface.cpy().a(0.85f), false));
        swap.put(Styles.black5, new Plate(surface.cpy().a(0.85f), false));
        swap.put(Styles.black6, new Plate(surface.cpy().a(0.9f), false));
        swap.put(Styles.black8, flat(Styles.black8, surface.cpy().a(0.8f)));
        swap.put(Styles.black9, flat(Styles.black9, surface.cpy().a(0.9f)));

        // Other panel and edge shapes, looked up by name so a missing upstream drawable cannot break the theme
        Color panel = surface.cpy().a(0.92f);
        for(String n : new String[]{"pane2", "paneTop", "paneLeft", "paneRight", "paneSolid", "wavepane", "buttonEdge1", "buttonEdge2", "buttonEdge3", "buttonEdge4", "buttonSideLeft", "buttonSideRight"}){
            swapByName(swap, n, panel);
        }
        swap.put(Tex.inventory, new Plate(panel, false).metrics(Tex.inventory));
        swap.put(Tex.buttonTrans, new Plate(panel, false).metrics(Tex.buttonTrans));
        swap.put(Tex.buttonRed, new Plate(surface, false).outline(danger.cpy().mul(0.7f, 0.7f, 0.7f, 1f)).metrics(Tex.buttonRed));
        swap.put(Tex.checkOff, new CheckMark(muted, false).metrics(Tex.checkOff));
        swap.put(Tex.checkOver, new CheckMark(accent, false).metrics(Tex.checkOver));
        swap.put(Tex.checkOn, new CheckMark(accent, true).metrics(Tex.checkOn));
        swap.put(Tex.checkOnOver, new CheckMark(Color.white, true).metrics(Tex.checkOnOver));
        swap.put(Tex.checkDisabled, new CheckMark(hover, false).metrics(Tex.checkDisabled));
        swap.put(Tex.checkOnDisabled, new CheckMark(hover, true).metrics(Tex.checkOnDisabled));
        swapByName(swap, "buttonSideLeftOver", hover);
        swapByName(swap, "buttonSideRightOver", hover);
        swapByName(swap, "buttonSideLeftDown", pressed);
        swapByName(swap, "buttonSideRightDown", pressed);
        swapByName(swap, "bar", raised);
        swapByName(swap, "barTop", Color.white);
        swapByName(swap, "buttonSelect", accent.cpy().a(0.45f));


        try{
            sweep(swap);
        }catch(ReflectiveOperationException e){
            Log.err("Client theme could not be applied; using the vanilla look.", e);
            return;
        }

        feedback();
        createStyles();
        // Dialog and slider colours, which are not plain drawable swaps. Titles are white so the accent is left for active state
        Styles.defaultDialog.titleFontColor = Color.white;
        Styles.defaultDialog.titleFont = Styles.fullDialog.titleFont = Fonts.title;
        Styles.defaultDialog.stageBackground = tint(Color.black.cpy().a(0.5f));
        Styles.defaultDialog.background = dialogBackground();
        // Slider: a visible track, the filled part in a translucent accent and a solid handle. Sizes are explicit because tinted drawables have none.
        Drawable track = part(raised.cpy().lerp(Color.white, 0.08f)), fill = part(accent.cpy().a(0.45f));
        Drawable handle = part(accent), handleOver = part(accent.cpy().lerp(Color.white, 0.3f));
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

    private static void createStyles(){
        Drawable row = tint(surface.cpy().a(0.88f)), over = tint(hover), down = tint(pressed);

        menuEntry = new TextButtonStyle(){{
            font = Fonts.def;
            fontColor = Color.white;
            checkedFontColor = surface;
            disabledFontColor = muted.cpy().mul(0.7f);
            up = disabled = row;
            this.over = over;
            this.down = down;
            checked = belt;
        }};
        navEntry = new TextButtonStyle(menuEntry);
        navEntry.up = Styles.none;
        navEntry.checked = new Plate(accent, false);

        hudPanel = new Plate(surface.cpy().a(0.9f), false).insets(6f);
        hudActive = underlined(hover, accent);
        hudTab = new ImageButtonStyle(){{
            up = Styles.none;
            this.over = over;
            this.down = down;
            checked = new Plate(accent, false);
            imageUpColor = Color.white;
            imageCheckedColor = surface;
            imageDisabledColor = muted;
        }};

        primary = new TextButtonStyle(Styles.defaultt);
        primary.up = new Plate(accent, true).metrics(Tex.button);
        primary.over = new Plate(accent.cpy().lerp(Color.white, 0.35f), true).metrics(Tex.button);
        primary.down = new Plate(accent.cpy().mul(0.85f, 0.85f, 0.85f, 1f), false).metrics(Tex.button);
        primary.fontColor = primary.overFontColor = primary.downFontColor = surface;
    }

    /** Full screen dialogs get a nearly opaque sheet, so what is behind does not compete with the text. Smaller ones are a plate. */
    private static Drawable dialogBackground(){
        Drawable sheet = tint(surface.cpy().a(0.98f));
        Plate plate = new Plate(surface, false).outline(hover);
        BaseDrawable d = new BaseDrawable(){
            @Override
            public void draw(float x, float y, float width, float height){
                boolean full = width >= Core.scene.getWidth() - Core.scene.marginLeft - Core.scene.marginRight - 1f;
                (full ? sheet : plate).draw(x, y, width, height);
            }
        };
        float inset = Scl.scl(16f);
        d.setLeftWidth(inset);
        d.setRightWidth(inset);
        d.setTopHeight(inset);
        d.setBottomHeight(inset);
        return d;
    }

    /** Alignment of the text in small dialogs: below their title. */
    public static int messageAlign(){
        return enabled() ? Align.left : Align.center;
    }

    /** Color of the rule below the title of dialogs that draw their own. */
    public static Color rule(){
        return enabled() ? hover : Pal.accent;
    }

    /** Color of section headings. Amber is left to values the game itself highlights. */
    public static Color heading(){
        return enabled() ? heading : Pal.accent;
    }

    /** Color of {@link Tex#whiteui} behind the title of a card in a list. */
    public static Color card(){
        return enabled() ? raised : Pal.gray;
    }

    /** Gives a label the look of a dialog title, for screens that have no title bar. */
    public static void makeTitle(Label label){
        if(!enabled()) return;
        label.setStyle(new Label.LabelStyle(Fonts.title, Color.white));
    }

    /** Puts the text of a button next to its icon instead of centering it in what is left of the button. */
    public static void alignToIcon(TextButton button){
        if(!enabled() || button.getChildren().size < 2 || (button.getLabel().getLabelAlign() & Align.left) != 0) return;
        button.getLabel().setAlignment(Align.left);
        button.getLabelCell().padLeft(10f);
        button.invalidateHierarchy();
    }

    /** Aligns an entry of {@link #menuEntry} or {@link #navEntry}, and keeps its icon readable on the accent. */
    public static void entry(TextButton button){
        if(!enabled()) return;
        alignToIcon(button);
        for(Element child : button.getChildren()){
            if(child instanceof Image icon){ // Icons differ in width, which would push the texts out of line
                icon.setScaling(Scaling.fit);
                button.getCell(icon).size(32f);
            }
        }
        darken(button, () -> button.isChecked() && !button.isPressed());
    }

    /** Marks the button that carries out what a dialog is about. */
    public static void makePrimary(TextButton button){
        if(!enabled()) return;
        button.setStyle(primary);
        darken(button, () -> !button.isDisabled());
    }

    /** Keeps the icon and text readable while the button is drawn in the accent color. */
    private static void darken(TextButton button, Boolp onAccent){
        Label label = button.getLabel();
        label.update(() -> { // The shadow of the default font smears dark text
            Font font = onAccent.get() ? Fonts.flat : Fonts.def;
            if(label.getStyle().font == font) return;
            label.getStyle().font = font;
            label.setStyle(label.getStyle());
        });
        for(Element child : button.getChildren()){
            if(child instanceof Image icon) icon.update(() -> icon.setColor(onAccent.get() ? surface : Color.white));
        }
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
