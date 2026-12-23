package mindustry.client.ui;

import arc.*;
import arc.graphics.*;
import arc.math.*;
import arc.math.geom.*;
import arc.scene.*;
import arc.scene.actions.*;
import arc.scene.event.*;
import arc.scene.ui.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import mindustry.client.*;
import mindustry.client.communication.*;
import mindustry.client.navigation.*;
import mindustry.client.utils.*;
import mindustry.game.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.type.*;
import mindustry.ui.*;
import mindustry.ui.dialogs.*;

import java.util.regex.*;

import static mindustry.Vars.*;

// Inspired by eeve-lyn's schematic-browser mod
// hhh, I hate coding ui.
public class SchematicBrowserDialog extends BaseDialog {
    private static final float tagh = 42f;
    public final SchematicRepositories repositories = new SchematicRepositories(this::checkTags, this::rebuildResults);
    private final SchematicRepositoriesDialog repositoriesDialog = new SchematicRepositoriesDialog(this);
    private Schematic firstSchematic;
    private String nameSearch = "", descSearch = "";
    private TextField nameSearchField, descSearchField;
    private Runnable rebuildPane = () -> {}, rebuildTags = () -> {};
    private final Pattern ignoreSymbols = Pattern.compile("[`~!@#$%^&*()\\-_=+{}|;:'\",<.>/?]");
    private final Seq<String> tags = new Seq<>(), selectedTags = new Seq<>();
    private final ItemSeq reusableItemSeq = new ItemSeq();
    private ScrollPane pane;

    public SchematicBrowserDialog(){
        super("@client.schematic.browser");

        shouldPause = true;
        addCloseButton();
        buttons.button("@schematics", Icon.copy, SchematicBrowserDialog::hideBrowser);
        buttons.button("@client.schematic.browser.repo", Icon.host, repositoriesDialog::show);
        buttons.button("@client.schematic.browser.fetch", Icon.refresh, () -> { repositories.unfetched.addAll(repositories.loaded.keys()); fetch(repositories.links); });
        makeButtonOverlay();

        getSettings();
        repositories.unloaded.addAll(repositories.links);

        shown(this::setup);
        onResize(this::setup);
    }

    @Override
    public void hide() {
        if(!isShown()) return;
        setOrigin(Align.center);
        setClip(false);
        setTransform(true);

        // Nuke previews to save ram FINISHME: Nuke the schematics as well and reload them on dialog open. Ideally, we should do that across all threads similar to how we load saves
        hide(Actions.sequence(Actions.fadeOut(0.4f, Interp.fade), Actions.run(repositories::discardPreviews)));
    }

    void setup(){
        Time.mark();
        repositories.load();
        if(!Core.settings.getBool("schematicuicarryover")){
            if(nameSearchField != null) nameSearchField.selectAll();
            descSearch = "";
        }

        cont.top();
        cont.clear();

        buildSearch();
        buildTags();
        buildResults();

        Log.info("Rebuilt schematic browser (including potential repo loading) in @ms", Time.elapsed());
    }

    void buildSearch() {
        cont.table(t -> {
            t.table(s -> {
                s.setWidth(t.getWidth() / 2);
                s.left();
                s.image(Icon.zoom);
                nameSearchField = s.field(nameSearch, res -> {
                    nameSearch = res;
                    rebuildPane.run();
                }).growX().get();
                nameSearchField.setMessageText("@schematic.search");
                nameSearchField.setSelection(0, nameSearch.length());
            }).growX();
            t.table(s -> {
                s.setWidth(t.getWidth() / 2);
                s.left();
                s.image(Icon.edit);
                descSearchField = s.field(descSearch, res -> {
                    descSearch = res;
                    rebuildPane.run();
                }).growX().get();
                descSearchField.setMessageText("@client.schematic.searchdescription");
            }).growX().padLeft(4);
        }).fillX().padBottom(4);
        cont.row();
    }

    void buildTags() {
        cont.table(in -> {
            in.left();
            in.add("@schematic.tags").padRight(4);

            //tags (no scroll pane visible)
            in.pane(Styles.noBarPane, t -> {
                rebuildTags = () -> {
                    t.clearChildren();
                    t.left();

                    t.defaults().pad(2).height(tagh);
                    for(var tag : tags){
                        t.button(tag, Styles.togglet, () -> {
                            if(selectedTags.contains(tag)){
                                selectedTags.remove(tag);
                            }else{
                                selectedTags.add(tag);
                            }
                            rebuildPane.run();
                        }).checked(selectedTags.contains(tag)).with(c -> c.getLabel().setWrap(false));
                    }
                };
                rebuildTags.run();
            }).fillX().height(tagh).scrollY(false);

            in.button(Icon.pencilSmall, this::showAllTags).size(tagh).pad(2).tooltip("@schematic.edittags");
        }).height(tagh).fillX();
        cont.row();
    }

    void buildResults() {
        Table[] t = {null}; // Peak java
        t[0] = new Table() {
            /** Custom cullingArea fix, propagates the culling size of the ScrollPane to all children. */
            @Override
            public void setCullingArea(Rect cullingArea) {
                super.setCullingArea(cullingArea);
                t[0].getChildren().<Table>each(c -> c instanceof Table, c -> {
                    var area = t[0].getCullingArea();
                    c.getCullingArea().setSize(area.width, area.height) // Set the size (NOT scaled to child coordinates which it should be if either scale isn't 1)
                        .setPosition(c.parentToLocalCoordinates(area.getPosition(Tmp.v1))); // Set the position (scaled correctly)
                });
            }
        };
        t[0].top();
        rebuildPane = () -> {
            t[0].clear();
            firstSchematic = null;
            String filteredNameSearch = ignoreSymbols.matcher(nameSearch.toLowerCase()).replaceAll("");
            String filteredDescSearch = ignoreSymbols.matcher(descSearch.toLowerCase()).replaceAll("");
            for (String repo : repositories.links) {
                if (!repositories.loaded.containsKey(repo)) continue;
                if (repositories.hidden.contains(repo)) continue;
                buildRepo(t[0], repo, filteredNameSearch, filteredDescSearch);
            }
        };
        rebuildPane.run();
        var pane = cont.pane(t[0]).grow().scrollX(false).get();
        if(Core.settings.getBool("schematicuicarryover") && this.pane != null){
            float scroll = this.pane.getVisualScrollY();
            pane.invalidate();
            pane.setScrollYForce(scroll);
            pane.updateVisualScroll();
        }
        this.pane = pane;
    }

    void buildRepo(Table table, String repo, String nameSearchString, String descSearchString){
        int cols = Math.max((int)(Core.graphics.getWidth() / Scl.scl(230)), 1);

        table.add(repo).center().color(ClientTheme.heading());
        table.row();
        table.image().growX().padTop(10).height(3).color(ClientTheme.rule()).center();
        table.row();
        table.add(new Table(t -> {
            t.setCullingArea(new Rect()); // Make sure this isn't null for later

            int[] i = {0};
            final int max = Core.settings.getInt("maxschematicslisted");
            for(Schematic s : repositories.loaded.get(repo)){
                if(max != 0 && i[0] > max) break; // Avoid meltdown on large repositories

                if(selectedTags.any() && !s.labels.containsAll(selectedTags)) continue;  // Tags
                if((!nameSearchString.isEmpty() || !descSearchString.isEmpty()) &&
                        (nameSearchString.isEmpty() || !ignoreSymbols.matcher(s.name().toLowerCase()).replaceAll("").contains(nameSearchString)) &&
                        (descSearchString.isEmpty() || !ignoreSymbols.matcher(s.description().toLowerCase()).replaceAll("").contains(descSearchString))
                ) continue; // Search
                if(firstSchematic == null) firstSchematic = s;

                Button[] sel = {null};
                sel[0] = t.button(b -> {
                    b.top();
                    b.margin(0f);
                    b.table(buttons -> {
                        buttons.center();
                        buttons.defaults().size(50f);

                        ImageButton.ImageButtonStyle style = Styles.emptyi;

                        buttons.button(Icon.info, style, () -> ui.schematics.showInfo(s)).tooltip("@info.title");
                        buttons.button(Icon.upload, style, () -> showExport(s)).tooltip("@editor.export");
                        buttons.button(Icon.download, style, () -> {
                            Notify.toast("@schematic.saved");
                            if (Core.settings.getBool("schematicbrowserimporttags")) schematics.add(s); // FINISHME: Why is this not an option that we can just choose here? Press shift to invert or smth
                            else {
                                Schematic cpy = new Schematic(s.tiles, s.tags, s.width, s.height);
                                cpy.labels.clear();
                                schematics.add(cpy);
                            }
                            Reflect.invoke(ui.schematics, "checkTags", new Object[]{s}, Schematic.class); // Vars.ui.schematics.checkTags(s)
                        }).tooltip("@client.schematic.browser.download");
                    }).growX().height(50f);
                    b.row();
                    b.stack(new SchematicsDialog.SchematicImage(s).setScaling(Scaling.fit), new Table(n -> {
                        n.top();
                        n.table(Styles.black3, c -> {
                            Label label = c.add(new Label("[#dd5656]" + s.name()){
                                @Override
                                public void draw() { // Update the name in the draw method as update() is called even when culled
                                    var txt = getText(); // Update the stringBuilder directly
                                    var len = text.length();
                                    txt.setLength(0);
                                    if (!player.team().rules().infiniteResources && !state.rules.infiniteResources && player.core() != null && !player.core().items.has(s.requirements(reusableItemSeq))) txt.append("[#dd5656]");
                                    txt.append(s.name());
                                    reusableItemSeq.clear();
                                    if (txt.length() != len) invalidate();
                                    super.draw();
                                }
                            }).style(Styles.outlineLabel).top().growX().maxWidth(200f - 8f).get();
                            label.setEllipsis(true);
                            label.setAlignment(Align.center);
                        }).growX().margin(1).pad(4).maxWidth(Scl.scl(200f - 8f)).padBottom(0);
                    })).size(200f);
                }, () -> {
                    if(sel[0].childrenPressed()) return;
                    if(state.isMenu()){
                        ui.schematics.showInfo(s);
                    }else{
                        if(!(state.rules.schematicsAllowed || Core.settings.getBool("forceallowschematics"))){
                            ui.showInfo("@schematic.disabled");
                        }else{
                            control.input.useSchematic(s);
                            hide();
                        }
                    }
                }).pad(4).style(Styles.flati).get();

                sel[0].getStyle().up = Tex.pane;

                if(++i[0] % cols == 0){
                    t.row();
                }
            }

            if(i[0]==0){
                if(!nameSearchString.isEmpty() || selectedTags.any()){
                    t.add("@none.found");
                }else{
                    t.add("@none").color(Color.lightGray);
                }
            }
        }){
            /** Custom hit implementation that respects the cullingArea. Allows for significantly larger schem repos without lag */
            @Override
            public Element hit(float x, float y, boolean touchable){
//                if(cullingArea == null) return super.hit(x, y, touchable); // Fallback to vanilla behavior if cullingArea is null

                float cullLeft = cullingArea.x;
                float cullRight = cullLeft + cullingArea.width;
                float cullBottom = cullingArea.y;
                float cullTop = cullBottom + cullingArea.height;
                if(x > cullRight || y > cullTop || x + getWidth() < cullLeft || y + getHeight() < cullBottom) return null; // Whole table is outside of culling bounds.

                Vec2 point = Tmp.v5;
                Element[] childrenArray = children.items;
                for(int i = children.size - 1; i >= 0; i--){
                    Element child = childrenArray[i];
                    if(!child.visible || (child.x > cullRight || child.y > cullTop || child.x + child.getWidth() < cullLeft || child.y + child.getHeight() < cullBottom) && child.cullable) continue;
                    child.parentToLocalCoordinates(point.set(x, y));
                    Element hit = child.hit(point.x, point.y, touchable);
                    if(hit != null) return hit;
                }

                // Element.hit pasted (to check if the table was the thing hit)
                if(touchable && this.touchable != Touchable.enabled) return null;
                Element e = this;
                return x >= e.translation.x && x < width + e.translation.x && y >= e.translation.y && y < height + e.translation.y ? this : null;
            }
        });
        table.row();
    }

    public void showExport(Schematic s){
        BaseDialog dialog = new BaseDialog("@editor.export");
        dialog.cont.pane(p -> {
            p.margin(10f);
            p.table(Tex.button, t -> {
                TextButton.TextButtonStyle style = Styles.flatt;
                t.defaults().size(Math.min(280f, ClientTheme.availableWidth(80f)), 60f).left();
                if(steam && !s.hasSteamID()){
                    t.button("@workshop.share", Icon.book, style,
                            () -> platform.publish(s)).marginLeft(12f);
                    t.row();
                    dialog.hide();
                }
                t.button("@import.clipboard", Icon.copy, style, () -> {
                    dialog.hide();
                    Notify.copy(schematics.writeBase64(s, Core.settings.getBool("schematicmenuexporttags")));
                }).marginLeft(12f);
                t.row();
                t.button("@export.file", Icon.export, style, () -> {
                    dialog.hide();
                    FileChooser.export(s.name(), schematicExtension, file -> Schematics.write(s, file));
                }).marginLeft(12f);
                t.row();
                t.button("@client.schematic.chatshare", Icon.bookOpen, style, () -> {
                    if (!state.isPlaying()) return;
                    dialog.hide();
                    clientThread.post(() -> Main.INSTANCE.send(new SchematicTransmission(s), () -> Core.app.post(() ->
                        Notify.toast(Core.bundle.get("client.finisheduploading"), 2f)
                    )));
                }).marginLeft(12f).get().setDisabled(() -> !state.isPlaying());
            });
        });

        dialog.addCloseButton();
        dialog.show();
    }

    void checkTags(Schematic s){
        for(var tag : s.labels){
            tags.addUnique(tag);
        }
    }

    public void rebuildResults(){
        selectedTags.clear();
        for (var repo : repositories.loaded.keys()){
            if (repositories.hidden.contains(repo)) continue;
            for (Schematic s : repositories.loaded.get(repo)) {
                checkTags(s);
            }
        }
        Core.settings.putJson("schematic-browser-tags", String.class, tags);

        rebuildTags.run();
        rebuildPane.run();
    }

    void tagsChanged(){
        rebuildTags.run();
        if(selectedTags.any()){
            rebuildPane.run();
        }

        Core.settings.putJson("schematic-tags", String.class, tags);
    }

    public void pruneTags() {
        selectedTags.clear();
        tags.removeAll(t -> { // Remove tags not attached to any schematics
            for (var ss: repositories.loaded.values()) {
                if (ss.find(s -> s.labels.contains(t)) != null) return false;
            }
            return true;
        });
        tagsChanged();
    }

    void showAllTags(){
        var dialog = new BaseDialog("@schematic.edittags");
        dialog.addCloseButton();
        Runnable[] rebuild = {null};
        dialog.cont.pane(p -> {
            rebuild[0] = () -> {
                p.clearChildren();
                p.margin(12f).defaults().fillX().left();
                p.table(t -> {
                    t.left().defaults().fillX().height(tagh).pad(2);
                    t.button("@client.schematic.cleartags", Icon.refresh, selectedTags::clear).wrapLabel(false).get().getLabelCell().padLeft(5);
                    t.button("@client.schematic.prunetags", Icon.trash, this::pruneTags).wrapLabel(false).get().getLabelCell().padLeft(5);
                });
                p.row();

                float sum = 0f;
                Table current = new Table().left();

                for(var tag : tags){

                    var next = new Table(n -> {
                        n.table(Tex.pane, move -> {
                            move.margin(2);

                            //move up
                            move.button(Icon.upOpen, Styles.emptyi, () -> {
                                int idx = tags.indexOf(tag);
                                if(idx > 0){
                                    if(Core.input.shift()){
                                        tags.insert(0, tags.remove(idx));
                                    } else {
                                        tags.swap(idx, idx - 1);
                                    }
                                    tagsChanged();
                                    rebuild[0].run();
                                }
                            }).tooltip("@editor.moveup").row();
                            //move down
                            move.button(Icon.downOpen, Styles.emptyi, () -> {
                                int idx = tags.indexOf(tag);
                                if(idx < tags.size - 1){
                                    if(Core.input.shift()){
                                        tags.insert(tags.size - 1, tags.remove(idx));
                                    } else {
                                        tags.swap(idx, idx + 1);
                                    }
                                    tagsChanged();
                                    rebuild[0].run();
                                }
                            }).tooltip("@editor.movedown");
                        }).fillY().margin(6f);

                        n.table(Tex.whiteui, t -> {
                            t.setColor(Pal.gray);
                            t.add(tag).left().row();
                            var count = 0;
                            var totalCount = 0;
                            for (var link : repositories.loaded.keys()) {
                                var c = repositories.loaded.get(link).count(s -> s.labels.contains(tag));
                                totalCount += c;
                                if (!repositories.hidden.contains(link)) count += c;
                            }
                            int finalTotalCount = totalCount;
                            t.add(Core.bundle.format("client.schematic.browser.tagged", count, totalCount)).left()
                            .update(b -> b.setColor(b.hasMouse() ? Pal.accent : selectedTags.contains(tag) ? Color.lime : finalTotalCount == 0 ? Color.red : Color.lightGray))
                            .get().clicked(() -> {
                                if (!selectedTags.contains(tag)) selectedTags.add(tag);
                                else selectedTags.remove(tag);
                                rebuildTags.run();
                                rebuildPane.run();
                            });
                        }).growX().fillY().margin(8f);

                        n.table(Tex.pane, b -> {
                            b.margin(2);

                            //delete tag
                            b.button(Icon.trash, Styles.emptyi, () -> { // FINISHME: Figure out what to do when tags get deleted. This feels scufffed for some reason.
                                for (var schematics : repositories.loaded.values()) { // Only delete when no schematics (globally) are tagged
                                    if (schematics.contains(s -> s.labels.contains(tag))) return;
                                }
                                ui.showConfirm("@schematic.tagdelconfirm", () -> {
                                    selectedTags.remove(tag);
                                    tags.remove(tag);
                                    tagsChanged();
                                    rebuildPane.run();
                                    rebuild[0].run();
                                });
                            }).tooltip("@save.delete");
                        }).fillY().margin(6f);
                    });

                    next.pack();
                    float w = next.getPrefWidth() + Scl.scl(6f);

                    if(w + sum >= Core.graphics.getWidth() * (Core.graphics.isPortrait() ? 1f : 0.8f)){
                        p.add(current).row();
                        current = new Table();
                        current.left();
                        current.add(next).minWidth(240).pad(4);
                        sum = 0;
                    }else{
                        current.add(next).minWidth(240).pad(4);
                    }

                    sum += w;
                }

                if(sum > 0){
                    p.add(current).row();
                }
            };

            resized(true, rebuild[0]);
        }).scrollX(false);
        dialog.show();
    }

    void fetch(Seq<String> links){
        getSettings(); // Refresh settings while at it
        repositories.fetch(links);
    }

    void getSettings(){
        repositories.readSettings();
        tags.set(Core.settings.getJson("schematic-browser-tags", Seq.class, String.class, Seq::new));
    }

    public static void showBrowser(){
        ui.schematicBrowser.show();
        ui.schematics.hide();
    }

    public static void hideBrowser(){
        ui.schematics.show();
        ui.schematicBrowser.hide();
    }

    @Override
    public Dialog show() {
        super.show();

        if (Core.app.isDesktop() && nameSearchField != null) {
            Core.scene.setKeyboardFocus(nameSearchField);
        }

        return this;
    }
}
