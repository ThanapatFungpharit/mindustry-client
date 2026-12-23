package mindustry.client.ui;

import arc.graphics.*;
import arc.scene.ui.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import mindustry.client.utils.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.ui.dialogs.*;

import java.util.function.*;
import java.util.regex.*;

/** Adds, removes, orders and hides the repositories of the schematic browser. */
class SchematicRepositoriesDialog extends BaseDialog {
    public Table repoTable = new Table();
    private final Pattern pattern = Pattern.compile("(?:https?://)?github\\.com/");
    private final SchematicBrowserDialog browser;
    private final SchematicRepositories repositories;
    private boolean refetch = false;
    private boolean rebuild = false;

    static final ImageButton.ImageButtonStyle repositorySettingsStyle = new ImageButton.ImageButtonStyle(){{
        imageDisabledColor = Color.darkGray;
        imageOverColor = Color.white;
        imageDownColor = Pal.accent;
        imageUpColor = Color.gray;
    }};

    SchematicRepositoriesDialog(SchematicBrowserDialog browser){
        super("@client.schematic.browser.repo");
        this.browser = browser;
        repositories = browser.repositories;

        buttons.defaults().size(width, 64f);
        buttons.button("@client.schematic.browser.add", Icon.add, this::addRepo);
        makeButtonOverlay();
        addCloseButton();
        shown(this::setup);
        hidden(this::close);
        onResize(this::setup);
    }

    void setup(){
        rebuild();
        cont.pane( t -> {
           t.defaults().pad(5f);
           t.pane(p -> p.add(repoTable)).growX();
        });
    }

    void rebuild(){
        repoTable.clear();
        repoTable.defaults().pad(5f).left();
        for (var i = 0; i < repositories.links.size; i++) {
            final String link = repositories.links.get(i);
            Table table = new Table();
            int finalI = i;
            table.button(Icon.upOpen, repositorySettingsStyle, 16f, () -> {
                if (finalI < 1) return;
                var links = repositories.links;
                String temp = links.get(finalI);
                links.set(finalI, links.get(finalI - 1));
                links.set(finalI - 1, temp);
                rebuild();
                browser.rebuildResults();
            }).padRight(20f).tooltip("@editor.moveup").get().setDisabled(i == 0);
            table.button(Icon.downOpen, repositorySettingsStyle, 16f, () -> {
                if (finalI >= repositories.links.size - 1) return;
                var links = repositories.links;
                String temp = links.get(finalI);
                links.set(finalI, links.get(finalI + 1));
                links.set(finalI + 1, temp);
                rebuild();
                browser.rebuildResults();
            }).padRight(20f).tooltip("@editor.movedown").get().setDisabled(i == repositories.links.size - 1);
            table.button(Icon.cancel, repositorySettingsStyle, 16f, () -> {
                repositories.links.remove(link);
                repositories.loaded.remove(link);
                repositories.hidden.remove(link);
                repositories.unfetched.remove(link);
                rebuild = true;
                rebuild();
            }).padRight(20f).tooltip("@save.delete");
            table.button(Icon.edit, repositorySettingsStyle, 16f, () -> editRepo(link, l -> {
                repositories.links.set(finalI, l);
                repositories.loaded.remove(link);
                repositories.hidden.remove(link);
                repositories.unfetched.add(l);
                refetch = true;
            })).padRight(20f).tooltip("@client.schematic.browser.edit");
            table.button(Icon.refreshSmall, repositorySettingsStyle, 16f, () -> {
                repositories.unfetched.add(link);
                browser.fetch(Seq.with(link));
            }).padRight(20f).tooltip("@client.schematic.browser.fetch");
            table.button(repositories.hidden.contains(link) ? Icon.eyeOffSmall : Icon.eyeSmall, repositorySettingsStyle, 16f, () -> {
                if (!repositories.hidden.contains(link)) { // hide, unload to save memory
                    repositories.loaded.remove(link);
                    repositories.hidden.add(link);
                } else { // unhide, fetch and load
                    repositories.hidden.remove(link);
                    repositories.unloaded.add(link);
                    repositories.unfetched.add(link);
                    refetch = true;
                }
                rebuild = true;
                rebuild();
            }).padRight(20f).tooltip("@client.schematic.browser.togglevisibility");
            table.add(new Label(link)).right();
            repoTable.add(table);
            repoTable.row();
        }
    }

    void editRepo(String link, Consumer<String> onClose){
        BaseDialog dialog = new BaseDialog("@client.schematic.browser.edit");
        TextField linkInput = new TextField(link);
        linkInput.setMessageText("author/repository");
        linkInput.setValidator( l -> !l.isEmpty());
        dialog.addCloseListener();
        dialog.cont.add(linkInput).width(ClientTheme.fitWidth(400f));
        dialog.cont.row();
        dialog.cont.table(t -> {
            t.defaults().width(Math.min(194f, ClientTheme.availableWidth(60f) / 2 - 6f)).pad(3f);
            t.button("@close", dialog::hide);
            t.button("@client.schematic.browser.add", () -> {
                String text = pattern.matcher(linkInput.getText().toLowerCase()).replaceAll("");
                if (!text.equalsIgnoreCase(link)) {
                    onClose.accept(text);
                }
                rebuild();
                dialog.hide();
            });
        });
        dialog.show();
    }

    void addRepo(){
        editRepo("", l -> {
            if (repositories.links.addUnique(l)) { // FINISHME: Added this to prevent dupes, is this okay?
                repositories.unloaded.add(l);
                repositories.unfetched.add(l);
                refetch = true;
                rebuild = true;
            }
        });
    }

    void close(){
        repositories.saveSettings();

        if (rebuild) {
            repositories.load();
            browser.rebuildResults();
            rebuild = false;
        }
        if (refetch) {
            browser.fetch(repositories.unfetched);
            refetch = false;
        }
    }
}
