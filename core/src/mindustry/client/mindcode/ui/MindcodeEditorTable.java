package mindustry.client.mindcode.ui;

import arc.*;
import arc.func.*;
import arc.graphics.*;
import arc.scene.ui.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import mindustry.client.mindcode.*;
import mindustry.client.mindcode.spi.*;
import mindustry.client.mindcode.spi.MindcodeModels.*;
import mindustry.gen.*;
import mindustry.graphics.*;
import mindustry.logic.*;
import mindustry.ui.*;
import mindustry.ui.dialogs.*;
import mindustry.world.blocks.logic.*;

import java.util.*;
import java.util.concurrent.*;

import static mindustry.Vars.*;

/**
 * Full Mindcode IDE workspace embedded inside {@link LogicDialog}:
 * toolbar (target, optimization, compile/apply, emulate, decompile, scripts, mlog preview),
 * {@link MindcodeCodeEditor}, and clickable diagnostics/emulator output drawer.
 */
public class MindcodeEditorTable extends Table{
    private static final ExecutorService COMPILE_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "Mindcode-Compiler");
        t.setDaemon(true);
        return t;
    });

    public final MindcodeCodeEditor editor = new MindcodeCodeEditor();

    private final Table mlogPreviewPane = new Table();
    private final Label mlogPreviewLabel = new Label("", Styles.monoLabel);
    private final Label mlogHeaderLabel = new Label("", Styles.outlineLabel);

    private final Table drawerTable = new Table();
    private final Label statusCursorLabel = new Label("Ln 1, Col 1", Styles.outlineLabel);
    private final Label statusInfoLabel = new Label("", Styles.outlineLabel);
    private final Label statusDiagnosticLabel = new Label("", Styles.outlineLabel);

    private String target = "8.2m";
    private OptimizationPreset optimization = OptimizationPreset.AGGRESSIVE;
    private boolean showMlogPreview = false;
    private boolean showDrawer = true;
    private boolean compiling = false;
    private boolean dirty = false;

    private List<String> linkedBlocks = List.of();
    private List<Diagnostic> lastDiagnostics = List.of();
    private String lastEmulatorOutput = "";
    private String lastCompiledMlog = "";
    private int lastInstructionCount = 0;

    private Prov<String> mlogProvider = () -> "";
    private Cons<String> onApplyMlog = s -> {};

    private Table splitRow;
    private ScrollPane editorPane;

    public MindcodeEditorTable(){
        buildUI();
        wireCallbacks();
    }

    public void configure(String initialMlog, @Nullable LExecutor executor, boolean privileged,
                          Prov<String> mlogProvider, Cons<String> onApplyMlog){
        this.mlogProvider = mlogProvider != null ? mlogProvider : () -> "";
        this.onApplyMlog = onApplyMlog != null ? onApplyMlog : s -> {};

        // Infer target & linked blocks from executor
        List<String> links = new ArrayList<>();
        if(executor != null && executor.build instanceof LogicBlock.LogicBuild lb){
            for(var link : lb.links){
                if(link != null && link.name != null && !link.name.isEmpty()){
                    links.add(link.name);
                }
            }
        }
        this.linkedBlocks = links;
        editor.setLinkedBlocks(links);

        String defaultTarget = privileged ? "8.2w" : "8.2m";
        if(executor != null && executor.build != null && executor.build.block != null){
            String blockName = executor.build.block.name;
            if(privileged || blockName.contains("world")) defaultTarget = "8.2w";
            else if(blockName.contains("hyper")) defaultTarget = "8.2h";
            else if(blockName.contains("logic")) defaultTarget = "8.2l";
            else defaultTarget = "8.2m";
        }
        setTarget(defaultTarget);

        String cached = MindcodeSourceStore.findByMlog(initialMlog);
        if(cached != null){
            editor.setText(cached);
        }else if(initialMlog == null || initialMlog.isBlank()){
            editor.setText("// Mindcode (" + defaultTarget + ")\n");
        }else{
            MindcodeBackend backend = MindcodeServiceRegistry.get();
            if(backend != null && backend.isAvailable()){
                DecompileResult dec = backend.decompile(initialMlog, true);
                editor.setText(dec.success() ? dec.mindcode() : "// Failed to decompile mlog\n");
            }else{
                editor.setText("");
            }
        }
        dirty = false;
        lastCompiledMlog = initialMlog == null ? "" : initialMlog;
        lastEmulatorOutput = "";
        updateMlogPreview();
        rebuildDrawer();
        updateStatusBar();
    }

    public boolean isDirty(){
        return dirty;
    }

    public void setDirty(boolean dirty){
        this.dirty = dirty;
    }

    public String getTarget(){
        return target;
    }

    public void setTarget(String target){
        this.target = target;
        editor.setTarget(target);
    }

    /** Compiles synchronously or asynchronously and invokes callback on the UI thread. */
    public void compileAsync(boolean runEmulator, Cons<CompileResult> callback){
        MindcodeBackend backend = MindcodeServiceRegistry.get();
        if(backend == null || !backend.isAvailable()){
            ui.showErrorMessage("@client.mindcode.unavailable");
            return;
        }
        if(compiling) return;
        compiling = true;
        statusInfoLabel.setText(Core.bundle.get("client.mindcode.compiling"));

        CompileRequest req = new CompileRequest(editor.getText(), target, runEmulator, optimization, linkedBlocks);
        COMPILE_EXECUTOR.submit(() -> {
            CompileResult result = backend.compile(req);
            Core.app.post(() -> {
                compiling = false;
                lastDiagnostics = result.diagnostics();
                lastInstructionCount = result.instructionCount();
                if(result.success()){
                    lastCompiledMlog = result.mlog();
                    lastEmulatorOutput = result.emulatorOutput();
                    statusInfoLabel.setText(Core.bundle.format("client.mindcode.compiledstats",
                        result.instructionCount(), LExecutor.maxInstructions, result.compileMillis()));
                }else{
                    lastEmulatorOutput = "";
                    statusInfoLabel.setText(Core.bundle.get("client.mindcode.compilefailed"));
                }
                updateMlogPreview();
                rebuildDrawer();
                updateStatusBar();
                callback.get(result);
            });
        });
    }

    public void compileAndApply(Runnable afterSuccess){
        compileAsync(false, result -> {
            if(!result.success()){
                showDrawer = true;
                rebuildSplitAndDrawer();
                return;
            }
            if(result.instructionCount() > LExecutor.maxInstructions){
                ui.showErrorMessage(Core.bundle.format("client.mindcode.toomanyinstructions",
                    result.instructionCount(), LExecutor.maxInstructions));
                return;
            }
            byte[] compressed = LogicBlock.compress(result.mlog(), new Seq<>());
            if(compressed.length > LogicBlock.maxCompressedLen){
                ui.showErrorMessage(Core.bundle.format("logic.error.toolong",
                    LogicBlock.maxCompressedLen, compressed.length));
                return;
            }
            MindcodeSourceStore.cacheByMlog(result.mlog(), editor.getText());
            dirty = false;
            onApplyMlog.get(result.mlog());
            if(afterSuccess != null) afterSuccess.run();
        });
    }

    /**
     * Synchronously compiles the current source for closing the logic dialog and, if it fits in a processor,
     * caches the source and clears the dirty flag.
     * @return the compiled mlog, or null if there is no backend, compilation failed or the result is too long.
     */
    public @Nullable String compileForClose(){
        MindcodeBackend backend = MindcodeServiceRegistry.get();
        if(backend == null || !backend.isAvailable()) return null;
        String source = editor.getText();
        CompileResult res = backend.compile(new CompileRequest(source, target, false, OptimizationPreset.AGGRESSIVE, List.of()));
        if(!res.success() || res.instructionCount() > LExecutor.maxInstructions) return null;
        MindcodeSourceStore.cacheByMlog(res.mlog(), source);
        dirty = false;
        return res.mlog();
    }

    private void buildUI(){
        clearChildren();

        // Top Toolbar: scrolls horizontally instead of overflowing on narrow screens
        Table bar = new Table(MindcodeTheme.solid(MindcodeTheme.chrome));
        bar.left().margin(4f);
        bar.defaults().height(34f).padRight(2f);

        // Actions
        bar.button("@client.mindcode.apply", Icon.play, MindcodeTheme.primary(), () -> compileAndApply(() -> {}))
            .minWidth(150f)
            .disabled(b -> compiling)
            .tooltip("@client.mindcode.apply.tooltip");

        bar.button("@client.mindcode.run", Icon.terminal, MindcodeTheme.ghost(), () -> compileAsync(true, res -> {
            showDrawer = true;
            rebuildSplitAndDrawer();
        })).minWidth(110f)
            .disabled(b -> compiling)
            .tooltip("@client.mindcode.run.tooltip");

        bar.button("@client.mindcode.decompile", Icon.refresh, MindcodeTheme.ghost(), this::decompileFromMlog)
            .minWidth(130f)
            .tooltip("@client.mindcode.decompile.tooltip");

        bar.button("@client.mindcode.scripts", Icon.book, MindcodeTheme.ghost(), this::showScriptsDialog)
            .minWidth(110f);

        bar.image().color(MindcodeTheme.border).width(1f).growY().pad(6f, 6f, 6f, 8f);

        // Compiler settings
        bar.button("", MindcodeTheme.ghost(), this::showTargetDialog)
            .update(b -> b.setText(Core.bundle.format("client.mindcode.target", target)))
            .minWidth(115f)
            .tooltip("@client.mindcode.target.tooltip");

        bar.button("", MindcodeTheme.ghost(), this::cycleOptimization)
            .update(b -> b.setText(Core.bundle.format("client.mindcode.opt", optimization.displayName)))
            .minWidth(135f)
            .tooltip("@client.mindcode.opt.tooltip");

        bar.image().color(MindcodeTheme.border).width(1f).growY().pad(6f, 6f, 6f, 8f);

        // Panels
        bar.button("@client.mindcode.preview", Icon.list, MindcodeTheme.toggle(), () -> {
            showMlogPreview = !showMlogPreview;
            rebuildSplitAndDrawer();
        }).checked(b -> showMlogPreview)
            .minWidth(125f)
            .tooltip("@client.mindcode.preview.tooltip");

        bar.button("0E / 0W", Icon.warning, MindcodeTheme.toggle(), () -> {
            showDrawer = !showDrawer;
            rebuildSplitAndDrawer();
        }).update(b -> {
            long errCount = lastDiagnostics.stream().filter(d -> d.severity() == Severity.ERROR).count();
            long warnCount = lastDiagnostics.stream().filter(d -> d.severity() == Severity.WARNING).count();
            b.setText((errCount > 0 ? "[#f48771]" : "") + errCount + "E[] / " + (warnCount > 0 ? "[#cca700]" : "") + warnCount + "W[]");
        }).checked(b -> showDrawer)
            .minWidth(110f)
            .tooltip("@client.mindcode.diagnostics.tooltip");

        ScrollPane barPane = new ScrollPane(bar, Styles.noBarPane);
        barPane.setScrollingDisabled(false, true);
        barPane.setFadeScrollBars(true);
        add(barPane).growX().height(38f).row();

        // Editor tab, VS Code style: active tab merges with the editor below
        Table tabs = new Table(MindcodeTheme.solid(MindcodeTheme.chrome));
        tabs.left();
        Table tab = new Table(MindcodeTheme.solid(MindcodeTheme.bg));
        tab.image().color(MindcodeTheme.statusBar).height(2f).growX().colspan(2).row();
        tab.label(() -> "[#" + MindcodeTheme.info + "]" + Core.bundle.get("client.mindcode.tab") + "[]").pad(5f, 12f, 5f, 6f);
        tab.label(() -> dirty ? "\u25CF" : "").color(MindcodeTheme.text).width(18f).padRight(8f);
        tabs.add(tab);
        add(tabs).growX().row();

        // Main Split Area (Editor + optional mlog preview)
        splitRow = new Table();
        editorPane = new ScrollPane(editor, Styles.defaultPane);
        editorPane.setFlickScroll(false);
        editorPane.setFadeScrollBars(false);
        editor.setScrollPane(editorPane);

        mlogPreviewLabel.setWrap(false);
        mlogPreviewPane.setBackground(MindcodeTheme.solid(MindcodeTheme.bg));
        mlogPreviewPane.top().left().margin(8f);
        mlogPreviewPane.add(mlogHeaderLabel).left().padBottom(4f).row();
        ScrollPane mlogScroll = new ScrollPane(mlogPreviewLabel, Styles.defaultPane);
        mlogScroll.setFadeScrollBars(false);
        mlogPreviewPane.add(mlogScroll).grow();

        add(splitRow).grow().row();

        // Diagnostics / Emulator Output Drawer
        add(drawerTable).growX().row();

        // Status Bar
        table(MindcodeTheme.solid(MindcodeTheme.statusBar), status -> {
            status.left().margin(2f, 10f, 2f, 10f);
            status.add(statusCursorLabel).color(MindcodeTheme.bright).padRight(18f);
            status.add(statusInfoLabel).color(MindcodeTheme.bright).padRight(18f);
            status.add(statusDiagnosticLabel).ellipsis(true).growX().left();

            MindcodeBackend backend = MindcodeServiceRegistry.get();
            String ver = backend != null ? "Mindcode " + backend.getCompilerVersion() : "Mindcode unavailable";
            status.add(ver, Styles.outlineLabel).color(MindcodeTheme.bright).right();
        }).growX().height(24f);

        rebuildSplitAndDrawer();
    }

    private void wireCallbacks(){
        editor.setOnTextChanged(() -> dirty = true);
        editor.setOnDiagnosticsUpdated(diags -> {
            lastDiagnostics = diags;
            rebuildDrawer();
            updateStatusBar();
        });
        editor.setOnCursorMoved(this::updateStatusBar);
    }

    private void rebuildSplitAndDrawer(){
        splitRow.clearChildren();
        splitRow.add(editorPane).grow();
        if(showMlogPreview){
            splitRow.image().color(MindcodeTheme.border).width(1f).growY();
            splitRow.add(mlogPreviewPane).width(Math.min(460f, Core.graphics.getWidth() * 0.35f)).growY();
        }
        drawerTable.visible = showDrawer;
        rebuildDrawer();
    }

    private void updateMlogPreview(){
        mlogHeaderLabel.setText(Core.bundle.format("client.mindcode.mlogheader",
            lastInstructionCount, LExecutor.maxInstructions));
        mlogPreviewLabel.setText(lastCompiledMlog == null || lastCompiledMlog.isEmpty()
            ? Core.bundle.get("client.mindcode.nomlog")
            : lastCompiledMlog);
    }

    private void rebuildDrawer(){
        drawerTable.clearChildren();
        drawerTable.setBackground(MindcodeTheme.solid(MindcodeTheme.bg));
        if(!showDrawer) return;

        drawerTable.image().color(MindcodeTheme.border).height(1f).growX().row();

        boolean hasEmulation = lastEmulatorOutput != null && !lastEmulatorOutput.isEmpty();
        int count = lastDiagnostics.size();
        drawerTable.add(Core.bundle.get("client.mindcode.problems") + (count > 0 ? "  [#" + MindcodeTheme.info + "]" + count + "[]" : ""),
            Styles.outlineLabel).color(MindcodeTheme.dim).left().pad(4f, 12f, 2f, 12f).row();

        if(count == 0 && !hasEmulation){
            drawerTable.add("@client.mindcode.nodiffs", Styles.outlineLabel)
                .color(MindcodeTheme.dim).pad(2f, 12f, 6f, 12f).left().growX();
            return;
        }

        ScrollPane pane = drawerTable.pane(p -> {
            p.top().left().margin(0f, 0f, 4f, 0f);

            if(hasEmulation){
                p.add("[#" + MindcodeTheme.info + "]" + Core.bundle.get("client.mindcode.emulatorout") + "[]", Styles.outlineLabel)
                    .left().pad(2f, 12f, 2f, 12f).row();
                p.add(lastEmulatorOutput, Styles.monoLabel)
                    .color(MindcodeTheme.ok).left().pad(0f, 12f, 6f, 12f).row();
            }

            for(Diagnostic d : lastDiagnostics){
                Color c = switch(d.severity()){
                    case ERROR -> MindcodeTheme.error;
                    case WARNING -> MindcodeTheme.warning;
                    case INFO -> MindcodeTheme.info;
                };
                var icon = switch(d.severity()){
                    case ERROR -> Icon.cancel;
                    case WARNING -> Icon.warning;
                    case INFO -> Icon.info;
                };
                Table row = new Table();
                row.left().margin(2f, 12f, 2f, 12f);
                row.image(icon).color(c).size(14f).padRight(8f);
                row.add(d.message(), Styles.outlineLabel).color(MindcodeTheme.text).left().ellipsis(true).growX();
                row.add(d.startLine() + ":" + d.startColumn(), Styles.outlineLabel).color(MindcodeTheme.dim).padLeft(12f).right();
                row.touchable = arc.scene.event.Touchable.enabled;
                row.clicked(() -> editor.jumpTo(d.startLine(), d.startColumn()));
                row.hovered(() -> row.setBackground(MindcodeTheme.solid(MindcodeTheme.hover)));
                row.exited(() -> row.setBackground((arc.scene.style.Drawable)null));
                p.add(row).growX().row();
            }
        }).growX().maxHeight(140f).get();
        pane.setFadeScrollBars(false);
    }

    private void updateStatusBar(){
        statusCursorLabel.setText("Ln " + editor.getCursorLineOneBased() + ", Col " + editor.getCursorColumnOneBased());
        Diagnostic atCursor = editor.getDiagnosticAtCursor();
        if(atCursor != null){
            String color = atCursor.severity() == Severity.ERROR ? "[#ffd0c8]" : "[#fff0b3]";
            statusDiagnosticLabel.setText(color + atCursor.message());
        }else{
            statusDiagnosticLabel.setText("");
        }
    }

    private void decompileFromMlog(){
        MindcodeBackend backend = MindcodeServiceRegistry.get();
        if(backend == null || !backend.isAvailable()) return;
        String currentMlog = mlogProvider.get();
        if(currentMlog == null || currentMlog.isBlank()){
            ui.showInfo("@client.mindcode.emptymlog");
            return;
        }
        Runnable doDecompile = () -> {
            DecompileResult res = backend.decompile(currentMlog, true);
            if(res.success()){
                editor.setText(res.mindcode());
                dirty = true;
            }else if(!res.diagnostics().isEmpty()){
                ui.showErrorMessage(res.diagnostics().get(0).message());
            }
        };
        if(dirty){
            ui.showConfirm("@confirm", "@client.mindcode.decompile.confirm", doDecompile);
        }else{
            doDecompile.run();
        }
    }

    private void cycleOptimization(){
        OptimizationPreset[] values = OptimizationPreset.values();
        optimization = values[(optimization.ordinal() + 1) % values.length];
    }

    private void showTargetDialog(){
        MindcodeBackend backend = MindcodeServiceRegistry.get();
        if(backend == null) return;
        BaseDialog dialog = new BaseDialog("@client.mindcode.selecttarget");
        dialog.cont.pane(p -> {
            p.defaults().size(300f, 50f).pad(3f);
            for(TargetInfo info : backend.getSupportedTargets()){
                p.button(info.id() + " - " + info.label(), Styles.flatt, () -> {
                    setTarget(info.id());
                    dialog.hide();
                }).checked(b -> target.equals(info.id())).row();
            }
        });
        dialog.addCloseButton();
        dialog.show();
    }

    private void showScriptsDialog(){
        BaseDialog dialog = new BaseDialog("@client.mindcode.scripts");
        Table listTable = new Table();

        Runnable[] rebuild = {null};
        rebuild[0] = () -> {
            listTable.clearChildren();
            Seq<String> scripts = MindcodeSourceStore.listScripts();
            if(scripts.isEmpty()){
                listTable.add("@client.mindcode.noscripts", Styles.outlineLabel).color(Pal.lightishGray).pad(12f);
                return;
            }
            for(String name : scripts){
                listTable.table(row -> {
                    row.button(name + ".mnd", Styles.flatt, () -> {
                        String content = MindcodeSourceStore.loadScript(name);
                        if(content != null){
                            editor.setText(content);
                            dirty = true;
                        }
                        dialog.hide();
                    }).size(260f, 44f).left();

                    row.button(Icon.trash, Styles.cleari, () -> {
                        ui.showConfirm("@confirm", Core.bundle.format("client.mindcode.deletescript.confirm", name), () -> {
                            MindcodeSourceStore.deleteScript(name);
                            rebuild[0].run();
                        });
                    }).size(44f);
                }).padBottom(4f).row();
            }
        };

        dialog.cont.button("@client.mindcode.savescript", Icon.save, () -> {
            ui.showTextInput("@client.mindcode.savescript", "@name", 48, "", name -> {
                if(!name.isBlank()){
                    MindcodeSourceStore.saveScript(name, editor.getText());
                    rebuild[0].run();
                }
            });
        }).size(240f, 50f).padBottom(8f).row();

        dialog.cont.pane(listTable).grow().minSize(340f, 260f);
        rebuild[0].run();
        dialog.addCloseButton();
        dialog.show();
    }
}
