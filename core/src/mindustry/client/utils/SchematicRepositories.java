package mindustry.client.utils;

import arc.*;
import arc.files.*;
import arc.func.*;
import arc.graphics.gl.*;
import arc.struct.*;
import arc.util.*;
import arc.util.serialization.*;
import mindustry.client.*;
import mindustry.client.ui.*;
import mindustry.content.*;
import mindustry.game.*;

import java.util.concurrent.*;

import static mindustry.Vars.*;

/**
 * The GitHub repositories the schematic browser shows: which ones there are, downloading them, and reading their schematics.
 * They are stored as zips in {@link mindustry.Vars#schematicRepoDirectory}.
 */
public class SchematicRepositories {
    /** "author/repository" of each. The unloaded ones have a zip to (re)read, the unfetched ones are being downloaded. */
    public final Seq<String> links = new Seq<>(), hidden = new Seq<>(), unloaded = new Seq<>(), unfetched = new Seq<>();
    public final ObjectMap<String, Seq<Schematic>> loaded = new ObjectMap<>();
    private final Cons<Schematic> onSchematic;
    private final Runnable onFetched;

    /**
     * @param onSchematic called for every schematic that gets loaded
     * @param onFetched called when the last of the downloads has finished and is loaded
     */
    public SchematicRepositories(Cons<Schematic> onSchematic, Runnable onFetched){
        this.onSchematic = onSchematic;
        this.onFetched = onFetched;

        runMigrations();
    }

    public void readSettings(){
        links.clear();
        links.add(Core.settings.getString("schematicrepositories").split(";"));

        if (!Core.settings.getString("hiddenschematicrepositories").isEmpty()) {
            hidden.clear();
            hidden.addAll(Core.settings.getString("hiddenschematicrepositories").split(";"));
        }
    }

    public void saveSettings(){
        Core.settings.put("schematicrepositories", links.toString(";"));
        Core.settings.put("hiddenschematicrepositories", hidden.toString(";"));
    }

    /** Reads the {@link #unloaded} repositories, except for hidden ones. */
    public void load(){ // FINISHME: Should we add a setting such as "largest repo to load on demand" and unload all repos smaller than that when the dialog is closed? Now that this is threaded it loads relatively fast and the memory leak is gone now as well
        if(unloaded.isEmpty()) return;
        Time.mark();
        var previews = schematics.previews();
        var removed = new Queue<FrameBuffer>();
        for (String link : unloaded) {
            Time.mark();
            if (hidden.contains(link)) continue; // Skip loading
            Fi filePath = zipFile(link);
            if (!filePath.exists() || filePath.length() == 0) continue;
            ZipFi zip;
            try {
                zip = new ZipFi(filePath);
            } catch (Throwable e) {
                Log.err("Error parsing repository zip " + filePath.name(), e);
                continue;
            }
            Seq<Schematic> schems = new Seq<>();
            var ecs = new ExecutorCompletionService<Schematic>(mainExecutor);
            int[] count = {0};
            Time.mark();
            zip.walk(f -> { // Threaded schem loading FINISHME: We should load all the repos at once for maximum speed (though it will be super insignificant)
                count[0]++;
                ecs.submit(() -> {
                    if (f.extEquals("msch")) {
                        try {
                            return Schematics.read(f);
                        } catch (Throwable e) {
                            Log.err("Error parsing schematic " + link + " " + f.name(), e);
                            return null;
//                            ui.showErrorMessage(Core.bundle.format("client.schematic.browser.fail.parse", link, f.name())); // FINISHME: Find a better way to do this, currently it spams the screen with error messages
                        }
                    }
                    Log.info(f.name());
                    return Loadouts.basicShard; // So that we can count better.
                });
            });
            var walk = Time.elapsed();
            int nonSchem = 0;
            try {
                for (int i = 0; i < count[0]; i++) {
                    var s = ecs.take().get();
                    if (s == null) continue;
                    if (s == Loadouts.basicShard) {
                        nonSchem++;
                        continue;
                    }
                    schems.add(s);
                    onSchematic.get(s);
                }
            } catch (InterruptedException | ExecutionException e) {
                throw new RuntimeException(e);
            }
            schems.sort();
            var out = loaded.get(link, () -> new Seq<>(schems.size));
            out.each(m -> removed.add(previews.remove(m))); // If we're reloading this repo, we want to remove the previews from the list
            out.set(schems);
            Log.debug("Loaded @/@ schems from repo '@' in @ms. Walked in @ms", schems.size, count[0] - nonSchem, link, Time.elapsed(), walk);
        }
        disposeBuffers(removed); // Dispose of the removed textures
        Log.debug("Loaded all repos in @ms", Time.elapsed());
        unloaded.clear();
    }

    /** Downloads the given repositories, which have to be in {@link #unfetched} as well. */
    public void fetch(Seq<String> repos){
        Log.debug("Fetching schematics from repos: @", repos);
        Notify.toast("@client.schematic.browser.fetching");
        for (String link : repos){
            Http.get(ghApi + "/repos/" + link, res -> handleBranch(link, res), e -> handleFetchError(link, e));
        }
    }

    private void handleFetchError(String link, Throwable e){
        Core.app.post(() -> {
            Log.err("Schematic repository " + link + " could not be reached", e);
            ui.showException(Core.bundle.format("client.schematic.browser.fail.fetch", link), e);
            if (unfetched.remove(link) && unfetched.isEmpty()) { // The final fetch failed: load the results of the fetches that didn't
                load();
                onFetched.run();
            }
        });
    }

    private void handleBranch(String link, Http.HttpResponse response){
        var json = new JsonReader().parse(response.getResultAsString());
        var branch = json.getString("default_branch");
        Http.get(ghApi + "/repos/" + link + "/zipball/" + branch, res -> handleRedirect(link, res), e -> handleFetchError(link, e));
    }

    private void handleRedirect(String link, Http.HttpResponse response){
        if (response.getHeader("Location") != null) {
            Http.get(response.getHeader("Location"), r -> handleRepo(link, r), e -> handleFetchError(link, e));
        } else handleRepo(link, response);
    }

    private void handleRepo(String link, Http.HttpResponse response){
        Fi filePath = zipFile(link);
        byte[] result = response.getResult();
        boolean fetched = result.length > 0 || !filePath.exists();
        if (fetched) filePath.writeBytes(result); // Do not overwrite with empty stuff

        Core.app.post(() -> {
            unfetched.remove(link);
            unloaded.add(link);
            if (fetched) Notify.toast(Core.bundle.format("client.schematic.browser.fetched", link), 2f);
            else handleFetchError(link, new Throwable("Fetched content is empty."));

            if (unfetched.size == 0) {
                load();
                onFetched.run();
            }
        });
    }

    /** Frees the preview textures of all loaded schematics, they get rendered again when needed. */
    public void discardPreviews(){
        var previews = schematics.previews();
        var removed = new Queue<FrameBuffer>();
        for (var schems : loaded.values()) {
            schems.each(schem -> removed.add(previews.remove(schem)));
        }
        Core.app.post(() -> disposeBuffers(removed)); // Start removing next frame as the process above may already take a few ms on slow cpus or in large repositories
    }

    /** Disposes a list of FrameBuffers over the course of multiple frames to not cause lag. */
    private static void disposeBuffers(Queue<FrameBuffer> todo) {
        if (todo.size == 0) return;
        new BackgroundTask<>(0, todo) {
            @Override
            public boolean processStep() {
                var buf = units.removeFirst();
                if (buf != null) buf.dispose();
                return units.isEmpty();
            }

            @Override
            public synchronized void done() {
                super.done();
                Log.debug("Finished disposing of FrameBuffers");
            }
        }.submit();
    }

    private static Fi zipFile(String link){
        return schematicRepoDirectory.child(link.replace("/","") + ".zip");
    }

    private static void runMigrations(){
        final String defaultRepoFrom = "bend-n/design-it";
        final String defaultRepoTo = "MindustryDesignIt/design-it";

        // Migrate bend-n/design-it repository
        var repos = Seq.with(Core.settings.getString("schematicrepositories").split(";"));

        if (repos.replace(defaultRepoFrom, defaultRepoTo)) {
            // Overwrite setting
            Core.settings.put("schematicrepositories", repos.toString(";"));

            // Rename file
            Fi origFile = zipFile(defaultRepoFrom);
            Fi nextFile = zipFile(defaultRepoTo);
            if (origFile.exists() && !nextFile.exists()) {
                origFile.moveTo(nextFile);
            }

            Log.info("Schematic Browser: Migrated @ to @.", defaultRepoFrom, defaultRepoTo);
        }
    }
}
