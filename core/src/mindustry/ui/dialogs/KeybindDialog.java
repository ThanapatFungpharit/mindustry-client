package mindustry.ui.dialogs;

import arc.*;
import arc.func.*;
import arc.graphics.*;
import arc.input.*;
import arc.input.KeyBind.*;
import arc.scene.event.*;
import arc.scene.ui.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import mindustry.client.ui.ClientTheme;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.input.*;
import mindustry.ui.*;

import java.util.*;

import static arc.Core.*;

public class KeybindDialog extends Dialog{
    protected boolean rebindAxis = false;
    protected boolean rebindMin = true;
    protected KeyCode minKey = null;
    protected Dialog rebindDialog;
    protected Table bindsTable;
    private String searchText = "";
    //Client related: keybind menu QoL (search by key, filters, shared key warnings)
    private @Nullable String searchCombo; //exact combo from "search by key", e.g. "Ctrl + Z"
    private boolean onlyChanged, onlyShared;
    private final ObjectMap<String, Seq<KeyBind>> combos = new ObjectMap<>();
    private long combosFrame = -1;

    public KeybindDialog(){
        super(bundle.get("keybind.title"));
        addCloseButton();
        for(var child : buttons.getChildren()) if(child instanceof TextButton b) ClientTheme.alignToIcon(b); // Client related
        setFillParent(true);
        title.setAlignment(ClientTheme.enabled() ? Align.left : Align.center); // Client related
        titleTable.row();
        titleTable.add(new Image()).growX().height(ClientTheme.enabled() ? 2f : 3f).pad(4f).get().setColor(ClientTheme.rule());
        bindsTable = new Table();
        ScrollPane pane = new ScrollPane(bindsTable);
        pane.setFadeScrollBars(false);

        top();

        cont.table(table -> {
            table.left();
            table.image(Icon.zoom);
            var field = table.field(searchText, res -> {
                searchText = res;
                searchCombo = null;
                rebuildBinds();
            }).growX().get();
            field.setMessageText(bundle.get("client.keybind.searchhint"));

            table.button("@client.keybind.searchkey", Icon.zoom, Styles.flatt, () -> captureCombo(combo -> {
                searchCombo = combo;
                field.setText(searchText = "");
                rebuildBinds();
            })).height(40f).padLeft(6f).margin(8f).with(ClientTheme::alignToIcon);

            table.check("@client.keybind.changed", b -> {
                onlyChanged = b;
                rebuildBinds();
            }).padLeft(10f).update(c -> c.setChecked(onlyChanged));
            table.check("@client.keybind.shared", b -> {
                onlyShared = b;
                rebuildBinds();
            }).padLeft(10f).update(c -> c.setChecked(onlyShared));

            shown(() -> {
                field.setText(searchText = "");
                searchCombo = null;
                rebuildBinds();
                app.post(field::requestKeyboard);
            });
        }).fillX().padBottom(4).top();

        cont.row();
        cont.collapser(t -> {
            t.left();
            t.label(() -> bundle.format("client.keybind.searchingkey", searchCombo)).color(Pal.accent);
            t.button(Icon.cancel, Styles.emptyi, () -> {
                searchCombo = null;
                rebuildBinds();
            }).size(32f).padLeft(4f);
        }, () -> searchCombo != null).fillX();

        cont.row();
        cont.add(pane).grow();

        rebuildBinds();
    }

    @Override
    public void addCloseButton(){
        buttons.button("@back", Icon.left, this::hide).size(210f, 64f);

        keyDown(key -> {
            if(key == KeyCode.escape || key == KeyCode.back) hide();
        });
    }

    private void rebuildBinds(){

        Table table = bindsTable;
        bindsTable.clear();

        table.add().height(10);
        table.row();

        String lastCategory = null, currentCategory = null;
        var tstyle = Styles.grayt;

        float bw = 140f, bh = 40f;
        refreshCombos();
        int shown = 0;

        for(KeyBind keybind : KeyBind.all){
            //only the first bind of each category carries it, the rest inherit it
            if(keybind.category != null) currentCategory = keybind.category;
            String categoryName = currentCategory == null ? "" : bundle.get("category." + currentCategory + ".name", Strings.capitalize(currentCategory));

            if(!matches(keybind, categoryName)) continue;
            shown++;

            if(currentCategory != null && !currentCategory.equals(lastCategory)){
                table.add(categoryName).color(Color.gray).colspan(6).pad(10).padBottom(4).row();
                table.image().color(ClientTheme.enabled() ? ClientTheme.hover : Color.gray).fillX().height(ClientTheme.enabled() ? 2 : 3).pad(6).colspan(6).padTop(0).padBottom(10).row();
                lastCategory = currentCategory;
            }

            if(keybind.defaultValue instanceof Axis a){
                boolean isAxis = a.min != null;
                table.add(bundle.get("keybind." + keybind.name + ".name", Strings.capitalize(keybind.name)), Color.white).left().padRight(40).padLeft(8);

                table.labelWrap(() -> {
                    Axis axis = keybind.value;
                    return Seq.with(keybind.value.modifiers).toString("", m -> m.getModifierName() + " + ") + (axis.key != null ? axis.key.getName() : axis.min.getName() + " [red]/[] " + axis.max.getName());
                }).color(Pal.accent).left().minWidth(90).fillX().padRight(4);
                sharedWarning(table, keybind);

                table.button("@settings.rebind", tstyle, () -> {
                    rebindAxis = isAxis;
                    rebindMin = isAxis;
                    openDialog(keybind);
                }).size(bw, bh);
                table.button("@client.settings.unbind", tstyle, () -> {
                    rebindAxis = isAxis;
                    rebindMin = isAxis;
                    rebind(keybind, KeyCode.unset);
                }).size(bw, bh).padLeft(4f).disabled(isAxis ? t -> keybind.value.min == KeyCode.unset : t -> keybind.value.key == KeyCode.unset);
            }else{
                table.add(bundle.get("keybind." + keybind.name + ".name", Strings.capitalize(keybind.name)), Color.white).left().padRight(40).padLeft(8);
                table.add(keybind.value.key.getName()).update(l -> {
                    l.setText(Seq.with(keybind.value.modifiers).toString("", m -> m.getModifierName() + " + ") + keybind.value.key.getName());
                    l.setColor(keybind.value.key == KeyCode.unset ? Color.darkGray : Pal.accent);
                }).color(Pal.accent).left().minWidth(90).padRight(4);
                sharedWarning(table, keybind);

                table.button("@settings.rebind", tstyle, () -> {
                    rebindAxis = false;
                    rebindMin = false;
                    openDialog(keybind);
                }).size(bw, bh);

                table.button("@client.settings.unbind", tstyle, () -> {
                    rebindAxis = false;
                    rebindMin = false;
                    rebind(keybind, KeyCode.unset);
                }).size(bw, bh).padLeft(4f).disabled(t -> keybind.value.key == KeyCode.unset);
            }
            if(keybind != Binding.menu) table.button("@settings.resetKey", tstyle, keybind::resetToDefault).disabled(t -> keybind.isDefault()).size(bw, bh).pad(2f).padLeft(4f)
                .tooltip(bundle.format("client.keybind.default", describeOrUnset(keybind.defaultValue)));
            else table.add();
            table.row();
        }

        if(shown == 0) table.add("@client.keybind.noresults").color(Color.lightGray).colspan(6).pad(20f).row();

        table.button("@settings.reset", Icon.refresh, tstyle, KeyBind::resetAll).minWidth(200f).colspan(6).padTop(4).margin(10f).height(50f).fill();
    }

    private boolean matches(KeyBind bind, String categoryName){
        if(onlyChanged && bind.isDefault()) return false;
        if(onlyShared && sharedWith(bind).isEmpty()) return false;
        if(searchCombo != null) return comboOf(bind.value) != null && comboOf(bind.value).equalsIgnoreCase(searchCombo);
        if(searchText.isEmpty()) return true;

        String query = searchText.toLowerCase(Locale.ROOT).trim();
        String name = bundle.get("keybind." + bind.name + ".name", bind.name).toLowerCase(Locale.ROOT);
        String keys = Binding.describe(bind).toLowerCase(Locale.ROOT);
        //A query that looks like a key ("z", "ctrl + z", "f5") matches the bound key exactly; anything longer also matches names and categories
        return name.contains(query) || bind.name.contains(query) || categoryName.toLowerCase(Locale.ROOT).contains(query)
            || keys.equals(query) || (query.length() > 1 && keys.contains(query));
    }

    /** Exact combo string used to detect shared keys, or null for unbound/two-key axis binds. */
    private static @Nullable String comboOf(Axis value){
        if(value.key == null || value.key == KeyCode.unset) return null;
        if(value.modifiers.length < 2) return Binding.describe(value);
        //Ctrl + Shift + X and Shift + Ctrl + X are the same combo
        Axis sorted = new Axis(value.key);
        sorted.modifiers = value.modifiers.clone();
        Arrays.sort(sorted.modifiers, Comparator.comparing(KeyCode::getModifierName));
        return Binding.describe(sorted);
    }

    private static String describeOrUnset(KeybindValue value){
        String out = Binding.describe(value);
        return out.isEmpty() || (value instanceof Axis a && a.key == KeyCode.unset) || value == KeyCode.unset ? bundle.get("client.keybind.none") : out;
    }

    private void refreshCombos(){
        long frame = graphics == null ? 0 : graphics.getFrameId();
        if(frame == combosFrame && combosFrame != -1) return;
        combosFrame = frame;
        combos.each((k, v) -> v.clear());
        for(KeyBind bind : KeyBind.all){
            String combo = comboOf(bind.value);
            if(combo != null) combos.get(combo, Seq::new).add(bind);
        }
    }

    private Seq<KeyBind> sharedWith(KeyBind bind){
        refreshCombos();
        String combo = comboOf(bind.value);
        Seq<KeyBind> out = new Seq<>();
        if(combo == null) return out;
        for(KeyBind other : combos.get(combo, Seq::new)) if(other != bind) out.add(other);
        return out;
    }

    /** A warning icon next to the key when another bind uses the exact same combo. Many overlaps are intentional (contextual), so this only informs. */
    private void sharedWarning(Table table, KeyBind bind){
        table.image(Icon.warning).color(Pal.accent).size(20f).padRight(16f)
            .update(i -> i.visible = sharedWith(bind).any())
            .tooltip(t -> t.background(Styles.black6).margin(6f).label(() -> bundle.format("client.keybind.sharedwith",
                sharedWith(bind).toString(", ", o -> bundle.get("keybind." + o.name + ".name", Strings.capitalize(o.name))))));
    }

    /** Opens a small dialog that captures one key combination (modifiers + key, or a mouse button) and passes its description on. */
    private void captureCombo(Cons<String> done){
        Seq<KeyCode> pressed = new Seq<>(3);
        Dialog dialog = new Dialog("@client.keybind.searchkey");
        dialog.cont.label(() -> pressed.any() ? "[accent]" + pressed.toString(" + ", KeyCode::getModifierName) : bundle.get("keybind.press")).pad(40f);
        dialog.buttons.button("@back", Icon.left, dialog::hide).size(210f, 64f).get().addListener(new InputListener(){
            @Override
            public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                event.cancel();
                return true;
            }
        });
        Runnable finish = () -> {
            dialog.hide();
            if(pressed.isEmpty()) return;
            KeyCode main = pressed.pop();
            Axis axis = new Axis(main);
            axis.modifiers = pressed.toArray(KeyCode.class);
            done.get(comboOf(axis));
        };
        dialog.addListener(new InputListener(){
            @Override
            public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                if(Core.app.isAndroid() || (event.targetActor != null && event.targetActor.isDescendantOf(dialog.buttons))) return false;
                pressed.add(button);
                finish.run();
                return false;
            }

            @Override
            public boolean keyDown(InputEvent event, KeyCode keycode){
                if(keycode == KeyCode.escape || keycode == KeyCode.back){
                    pressed.clear();
                    dialog.hide();
                }else if(!pressed.contains(keycode)){
                    pressed.add(keycode);
                }
                return false;
            }

            @Override
            public boolean keyUp(InputEvent event, KeyCode keycode){
                if(pressed.contains(keycode)) finish.run();
                return false;
            }

            @Override
            public boolean scrolled(InputEvent event, float x, float y, float amountX, float amountY){
                pressed.add(KeyCode.scroll);
                finish.run();
                return false;
            }
        });
        dialog.show();
        Time.runTask(1f, () -> getScene().setScrollFocus(dialog));
    }

    void rebind(KeyBind bind, KeyCode newKey){
        rebind(bind, new Seq(0), newKey);
    }
    void rebind(KeyBind bind, Seq<KeyCode> pressedKeys){
        //The last one pressed is always the main key
        KeyCode main = pressedKeys.pop(() -> KeyCode.unset);
        rebind(bind, pressedKeys, main);
    }
    
    void rebind(KeyBind bind, Seq<KeyCode> modifiers, KeyCode newKey){
        if(rebindDialog != null) rebindDialog.hide();
        boolean isAxis = bind.defaultValue instanceof Axis axis && axis.min != null;
        Axis previous = bind.value;

        if(isAxis){
            if(newKey.axis || !rebindMin){
                if(newKey == minKey) newKey = KeyCode.unset; //if the user enters the same key for both sides of the axis, set the up side to unset. this keeps the same behavior as previous but stores more sensible data.
                bind.value = newKey.axis ? new Axis(newKey) : new Axis(minKey, newKey);
            }
        }else{
            bind.value = new Axis(newKey);
        }
        //The first key of an axis doesn't change the value yet. The old value may be the default itself, so it must not be modified
        if(bind.value != previous) bind.value.modifiers = modifiers.toArray(KeyCode.class);

        bind.save();

        if(rebindAxis && isAxis && rebindMin && !newKey.axis){
            rebindMin = false;
            minKey = newKey;
            if (newKey == KeyCode.unset) rebind(bind, newKey); // unbind the axis
            else openDialog(bind);
        }else{
            rebindAxis = false;
        }
    }

    private void openDialog(KeyBind keyBind){
        Seq<KeyCode> pressedKeys = new Seq<>(3);

        InputListener blocker = new InputListener(){
            @Override
            public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                event.cancel();
                return true;
            }
        };

        float bw = 210f, bh = 64f;
        rebindDialog = new Dialog(bundle.get("keybind." + keyBind.name + ".name", Strings.capitalize(keyBind.name))){{
            title.setAlignment(Align.center);
            cont.label(() -> pressedKeys.any() ?
                "\n[accent]" + pressedKeys.toString(" + ", KeyCode::getModifierName)
                : (rebindAxis ? bundle.get("keybind.press.axis") : bundle.get("keybind.press"))).pad(40f);

            buttons.button("@back", Icon.left, this::hide).size(bw, bh).get().addListener(blocker);
            buttons.button("@settings.unbindKey", Icon.cancel, () -> {
                keyBind.unset();
                keyBind.save();
                hide();
            }).size(bw, bh).get().addListener(blocker);
        }};

        rebindDialog.titleTable.getCells().first().pad(4);
        rebindDialog.addListener(new InputListener(){
            @Override
            public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                if(Core.app.isAndroid()) return false;
                rebindDialog.hide();
                pressedKeys.add(button);
                rebind(keyBind, pressedKeys);
                return false;
            }

            @Override
            public boolean keyUp(InputEvent event, KeyCode keycode){
                //Doesn't matter which key was released as long as it's one of the pressed keys
                if(pressedKeys.contains(keycode)){
                    rebindDialog.hide();
                    rebind(keyBind, pressedKeys);
                }
                return false;
            }

            @Override
            public boolean keyDown(InputEvent event, KeyCode keycode){
                //Escape cancels, except for the menu bind which uses it by default
                if(keyBind != Binding.menu && (keycode == KeyCode.escape || keycode == KeyCode.back)){
                    rebindDialog.hide();
                    return false;
                }
                if(!pressedKeys.contains(keycode)) pressedKeys.add(keycode);
                return false;
            }

            @Override
            public boolean scrolled(InputEvent event, float x, float y, float amountX, float amountY){
                if(!rebindAxis) return false;
                rebindDialog.hide();
                pressedKeys.add(KeyCode.scroll);
                rebind(keyBind, pressedKeys);
                return false;
            }
        });

        rebindDialog.show();
        Time.runTask(1f, () -> getScene().setScrollFocus(rebindDialog));
    }
}
