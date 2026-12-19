package mindustry.client.mindcode.ui;

import arc.*;
import arc.func.*;
import arc.graphics.*;
import arc.graphics.g2d.*;
import arc.input.*;
import arc.math.*;
import arc.math.geom.*;
import arc.scene.*;
import arc.scene.event.*;
import arc.scene.ui.*;
import arc.scene.ui.layout.*;
import arc.struct.*;
import arc.util.*;
import mindustry.client.mindcode.*;
import mindustry.client.mindcode.spi.*;
import mindustry.client.mindcode.spi.MindcodeModels.*;
import mindustry.ui.*;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/**
 * Custom Scene2D code editor widget for Mindcode with syntax highlighting,
 * line numbers, auto-indentation, bracket/block matching, real-time diagnostics,
 * and contextual autocomplete.
 * <p>
 * Extends {@link TextField} only so the engine treats it as a text field: the SDL backend enables text input
 * (typed characters) only while a {@code TextField} has keyboard focus, and {@code Scene.hasField()} is what keeps
 * game hotkeys from firing while typing. All TextField behaviour is discarded; input and rendering are custom.
 */
public class MindcodeCodeEditor extends TextField{
    private static final float KEY_REPEAT_INITIAL = 0.35f;
    private static final float KEY_REPEAT_INTERVAL = 0.04f;
    private static final float ANALYSIS_DEBOUNCE_SEC = 0.25f;
    private static final float GUTTER_PAD = 10f;
    private static final float CODE_PAD_LEFT = 8f;
    private static final float CODE_PAD_RIGHT = 40f;
    private static final float CODE_PAD_V = 8f;

    private static final Color BG_COLOR = MindcodeTheme.bg;
    private static final Color ACTIVE_LINE_COLOR = new Color(1f, 1f, 1f, 0.04f);
    private static final Color INDENT_GUIDE_COLOR = Color.valueOf("404040");
    private static final Color SELECTION_COLOR = Color.valueOf("264f78");
    private static final Color BRACKET_MATCH_COLOR = new Color(1f, 1f, 1f, 0.12f);
    private static final Color BRACKET_UNMATCHED_COLOR = new Color(0.96f, 0.28f, 0.28f, 0.35f);
    private static final Color CURSOR_COLOR = Color.valueOf("aeafad");

    private static final ExecutorService ANALYZER_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "Mindcode-Analyzer");
        t.setDaemon(true);
        return t;
    });

    private final MindcodeBuffer buffer = new MindcodeBuffer();
    private final GlyphLayout measureLayout = new GlyphLayout();

    private List<HighlightSpan> highlightSpans = List.of();
    private List<Diagnostic> diagnostics = List.of();
    private List<String> linkedBlocks = List.of();
    private String target = "8.2m";

    private final AtomicLong editGeneration = new AtomicLong(0);
    private final arc.util.Timer.Task analysisTask = new arc.util.Timer.Task(){
        @Override
        public void run(){
            triggerBackgroundAnalysis();
        }
    };
    private final arc.util.Timer.Task keyRepeatTask = new arc.util.Timer.Task(){
        @Override
        public void run(){
            if(lastRepeatKey != null){
                handleNavigationKey(lastRepeatKey);
            }
        }
    };
    private KeyCode lastRepeatKey;

    private @Nullable ScrollPane scrollPane;
    private Runnable onTextChanged = () -> {};
    private Cons<List<Diagnostic>> onDiagnosticsUpdated = d -> {};
    private Runnable onCursorMoved = () -> {};

    // Cached layout metrics
    private float charWidth = 9f;
    private float lineHeight = 20f;
    private float gutterWidth = 44f;
    private float maxLinePixelWidth = 400f;
    private boolean metricsDirty = true;

    // Cursor blink & mouse state
    private long lastBlinkNanos = Time.nanos();
    private boolean cursorVisible = true;
    private long lastClickMs = 0L;

    // Autocomplete popup
    private final Table completionPopup = new Table(Styles.black8);
    private final Table sigPopup = new Table();

    // Signature help: the overloads of the function the cursor is in, refreshed when the call or the text changes
    private @Nullable String sigName;
    private List<CompletionItem> sigItems = List.of();
    private int sigArg = -1;
    private int sigCursor = -1;
    private long sigGeneration = -1;
    private long sigRequest = 0;
    private List<CompletionItem> completionItems = List.of();
    private int completionIndex = 0;
    private boolean completionOpen = false;
    private int completionTriggerOffset = 0;

    public MindcodeCodeEditor(){
        super("", Styles.defaultField);
        clearListeners(); // drop TextField's own click/key handling, ours replaces it
        buffer.setTabSize(Core.settings.getInt("mindcode-tabsize", 4));
        setupPopup();
        setupInput();
    }

    public void setScrollPane(@Nullable ScrollPane scrollPane){
        this.scrollPane = scrollPane;
    }

    public void setTarget(String target){
        if(!Objects.equals(this.target, target)){
            this.target = target;
            scheduleAnalysis();
        }
    }

    public String getTarget(){
        return target;
    }

    public void setLinkedBlocks(List<String> linkedBlocks){
        this.linkedBlocks = linkedBlocks == null ? List.of() : List.copyOf(linkedBlocks);
    }

    public void setOnTextChanged(Runnable onTextChanged){
        this.onTextChanged = onTextChanged != null ? onTextChanged : () -> {};
    }

    public void setOnDiagnosticsUpdated(Cons<List<Diagnostic>> onDiagnosticsUpdated){
        this.onDiagnosticsUpdated = onDiagnosticsUpdated != null ? onDiagnosticsUpdated : d -> {};
    }

    public void setOnCursorMoved(Runnable onCursorMoved){
        this.onCursorMoved = onCursorMoved != null ? onCursorMoved : () -> {};
    }

    public String getText(){
        if(buffer == null) return ""; // TextField's constructor calls this before our fields exist
        return buffer.getText();
    }

    public void setText(String text){
        if(buffer == null) return; // TextField's constructor calls this before our fields exist
        buffer.setText(text == null ? "" : text, false);
        hideCompletion();
        onBufferMutated();
        scheduleAnalysis();
    }

    public int getCursorLineOneBased(){
        return buffer.getCursorLine() + 1;
    }

    public int getCursorColumnOneBased(){
        return buffer.getCursorColumn() + 1;
    }

    public void jumpTo(int line1, int col1){
        int offset = buffer.oneBasedToOffset(line1, col1);
        buffer.setCursor(offset, false);
        resetBlink();
        ensureCursorVisible();
        onCursorMoved.run();
        if(getScene() != null){
            getScene().setKeyboardFocus(this);
        }
    }

    public List<Diagnostic> getDiagnostics(){
        return diagnostics;
    }

    public @Nullable Diagnostic getDiagnosticAtCursor(){
        int line = buffer.getCursorLine() + 1;
        int col = buffer.getCursorColumn() + 1;
        for(Diagnostic d : diagnostics){
            if(line >= d.startLine() && line <= d.endLine()){
                if(line == d.startLine() && col < d.startColumn()) continue;
                if(line == d.endLine() && col > d.endColumn()) continue;
                return d;
            }
        }
        for(Diagnostic d : diagnostics){
            if(d.startLine() == line) return d;
        }
        return null;
    }

    public void triggerCompletion(){
        MindcodeBackend backend = MindcodeServiceRegistry.get();
        if(backend == null || !backend.isAvailable()) return;

        int offset = buffer.getCursor();
        CompletionRequest req = new CompletionRequest(
            buffer.getText(),
            offset,
            buffer.getCursorLine() + 1,
            buffer.getCursorColumn() + 1,
            target,
            linkedBlocks
        );

        List<CompletionItem> items = backend.complete(req);
        if(items.isEmpty()){
            hideCompletion();
            return;
        }

        completionItems = items;
        completionIndex = 0;
        completionTriggerOffset = findPrefixStart(buffer.getText(), offset);
        completionOpen = true;
        rebuildCompletionPopup();
        positionCompletionPopup();
    }

    public void hideCompletion(){
        if(completionOpen){
            completionOpen = false;
            completionPopup.remove();
        }
        hideSignatureHelp();
    }

    private void hideSignatureHelp(){
        sigPopup.remove();
    }

    private void setupPopup(){
        completionPopup.background(MindcodeTheme.solid(MindcodeTheme.chrome));
        completionPopup.margin(4f);
        completionPopup.touchable = Touchable.enabled;
        sigPopup.background(MindcodeTheme.solid(MindcodeTheme.chrome));
        sigPopup.margin(6f, 8f, 6f, 8f);
        sigPopup.touchable = Touchable.disabled; // never takes clicks, so the editor keeps focus
    }

    private void setupInput(){
        addListener(new InputListener(){
            @Override
            public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                if(button != KeyCode.mouseLeft) return false;
                if(getScene() != null){
                    getScene().setKeyboardFocus(MindcodeCodeEditor.this);
                }
                hideCompletion();
                int offset = hitTest(x, y);
                long now = Time.millis();
                if(now - lastClickMs < 320L){
                    buffer.selectWordAt(offset);
                    lastClickMs = 0L;
                }else{
                    boolean shift = Core.input.shift();
                    buffer.setCursor(offset, shift);
                    lastClickMs = now;
                }
                resetBlink();
                onCursorMoved.run();
                return true;
            }

            @Override
            public void touchDragged(InputEvent event, float x, float y, int pointer){
                int offset = hitTest(x, y);
                buffer.setCursor(offset, true);
                resetBlink();
                ensureCursorVisible();
                onCursorMoved.run();
            }

            @Override
            public boolean keyDown(InputEvent event, KeyCode keycode){
                if(getScene() == null || getScene().getKeyboardFocus() != MindcodeCodeEditor.this) return false;

                boolean ctrl = Core.input.ctrl();
                boolean shift = Core.input.shift();

                if(completionOpen){
                    if(keycode == KeyCode.down){
                        completionIndex = (completionIndex + 1) % completionItems.size();
                        rebuildCompletionPopup();
                        return true;
                    }else if(keycode == KeyCode.up){
                        completionIndex = (completionIndex - 1 + completionItems.size()) % completionItems.size();
                        rebuildCompletionPopup();
                        return true;
                    }else if(keycode == KeyCode.enter || keycode == KeyCode.tab){
                        acceptCompletion();
                        return true;
                    }else if(keycode == KeyCode.escape){
                        hideCompletion();
                        return true;
                    }
                }

                if(ctrl && keycode == KeyCode.space){
                    triggerCompletion();
                    return true;
                }
                if(ctrl && keycode == KeyCode.a){
                    buffer.selectAll();
                    resetBlink();
                    onCursorMoved.run();
                    return true;
                }
                if(ctrl && keycode == KeyCode.c){
                    if(buffer.hasSelection()){
                        Core.app.setClipboardText(buffer.getSelectedText());
                    }
                    return true;
                }
                if(ctrl && keycode == KeyCode.x){
                    if(buffer.hasSelection()){
                        Core.app.setClipboardText(buffer.getSelectedText());
                        buffer.backspace();
                        onBufferMutated();
                        scheduleAnalysis();
                    }
                    return true;
                }
                if(ctrl && keycode == KeyCode.v){
                    String clip = Core.app.getClipboardText();
                    if(clip != null && !clip.isEmpty()){
                        buffer.insertText(clip);
                        onBufferMutated();
                        scheduleAnalysis();
                    }
                    return true;
                }
                if(ctrl && keycode == KeyCode.z){
                    boolean changed = shift ? buffer.redo() : buffer.undo();
                    if(changed){
                        onBufferMutated();
                        scheduleAnalysis();
                    }
                    return true;
                }
                if(ctrl && keycode == KeyCode.y){
                    if(buffer.redo()){
                        onBufferMutated();
                        scheduleAnalysis();
                    }
                    return true;
                }

                if(keycode == KeyCode.tab){
                    buffer.indent(shift);
                    onBufferMutated();
                    scheduleAnalysis();
                    return true;
                }
                if(keycode == KeyCode.enter){
                    buffer.insertNewlineWithAutoIndent();
                    onBufferMutated();
                    scheduleAnalysis();
                    return true;
                }
                if(keycode == KeyCode.escape){
                    if(buffer.hasSelection()){
                        buffer.clearSelection();
                        onCursorMoved.run();
                    }
                    return true;
                }

                if(isNavigationOrDeleteKey(keycode)){
                    handleNavigationKey(keycode);
                    scheduleKeyRepeat(keycode);
                    return true;
                }
                return false;
            }

            @Override
            public boolean keyUp(InputEvent event, KeyCode keycode){
                if(keycode == lastRepeatKey){
                    keyRepeatTask.cancel();
                    lastRepeatKey = null;
                }
                return false;
            }

            @Override
            public boolean keyTyped(InputEvent event, char character){
                if(getScene() == null || getScene().getKeyboardFocus() != MindcodeCodeEditor.this) return false;
                if(Core.input.ctrl()) return false;
                if(character == '\r' || character == '\n' || character == '\t' || character == '\b' || character == 127){
                    return false;
                }
                if(character < 32) return false;

                buffer.typeChar(character);
                onBufferMutated();
                scheduleAnalysis();

                if(Core.settings.getBool("mindcode-autocomplete", true)){
                    if(Character.isLetterOrDigit(character) || character == '_' || character == '@' || character == '.' || character == '#'){
                        triggerCompletion();
                    }else if(completionOpen){
                        hideCompletion();
                    }
                }
                return true;
            }
        });
    }

    private static boolean isNavigationOrDeleteKey(KeyCode k){
        return k == KeyCode.left || k == KeyCode.right || k == KeyCode.up || k == KeyCode.down
            || k == KeyCode.home || k == KeyCode.end || k == KeyCode.pageUp || k == KeyCode.pageDown
            || k == KeyCode.backspace || k == KeyCode.forwardDel;
    }

    private void scheduleKeyRepeat(KeyCode keycode){
        lastRepeatKey = keycode;
        keyRepeatTask.cancel();
        arc.util.Timer.schedule(keyRepeatTask, KEY_REPEAT_INITIAL, KEY_REPEAT_INTERVAL);
    }

    private void handleNavigationKey(KeyCode keycode){
        boolean ctrl = Core.input.ctrl();
        boolean shift = Core.input.shift();

        switch(keycode){
            case left -> {
                if(ctrl) buffer.moveWord(false, shift);
                else if(!shift && buffer.hasSelection()) buffer.setCursor(buffer.getSelectionStart(), false);
                else buffer.setCursor(buffer.getCursor() - 1, shift);
                hideCompletion();
            }
            case right -> {
                if(ctrl) buffer.moveWord(true, shift);
                else if(!shift && buffer.hasSelection()) buffer.setCursor(buffer.getSelectionEnd(), false);
                else buffer.setCursor(buffer.getCursor() + 1, shift);
                hideCompletion();
            }
            case up -> {
                buffer.moveLineUpDown(-1, shift);
                hideCompletion();
            }
            case down -> {
                buffer.moveLineUpDown(1, shift);
                hideCompletion();
            }
            case home -> {
                if(ctrl) buffer.setCursor(0, shift);
                else buffer.setCursor(buffer.getLineStartOffset(buffer.getCursorLine()), shift);
                hideCompletion();
            }
            case end -> {
                if(ctrl) buffer.setCursor(buffer.length(), shift);
                else buffer.setCursor(buffer.getLineEndOffset(buffer.getCursorLine()), shift);
                hideCompletion();
            }
            case pageUp -> {
                int visibleLines = scrollPane != null ? Math.max(1, (int)(scrollPane.getHeight() / lineHeight) - 2) : 15;
                buffer.moveLineUpDown(-visibleLines, shift);
                hideCompletion();
            }
            case pageDown -> {
                int visibleLines = scrollPane != null ? Math.max(1, (int)(scrollPane.getHeight() / lineHeight) - 2) : 15;
                buffer.moveLineUpDown(visibleLines, shift);
                hideCompletion();
            }
            case backspace -> {
                buffer.backspace();
                onBufferMutated();
                scheduleAnalysis();
                if(completionOpen) triggerCompletion();
                return;
            }
            case forwardDel -> {
                buffer.deleteForward();
                onBufferMutated();
                scheduleAnalysis();
                return;
            }
        }
        resetBlink();
        ensureCursorVisible();
        onCursorMoved.run();
    }

    private void onBufferMutated(){
        editGeneration.incrementAndGet();
        recomputeTokens();
        metricsDirty = true;
        invalidateHierarchy();
        resetBlink();
        ensureCursorVisible();
        onTextChanged.run();
        onCursorMoved.run();
    }

    private void recomputeTokens(){
        MindcodeBackend backend = MindcodeServiceRegistry.get();
        if(backend != null && backend.isAvailable()){
            highlightSpans = backend.tokenize(buffer.getText());
        }else{
            highlightSpans = List.of();
        }
    }

    private void scheduleAnalysis(){
        analysisTask.cancel();
        arc.util.Timer.schedule(analysisTask, ANALYSIS_DEBOUNCE_SEC);
    }

    private void triggerBackgroundAnalysis(){
        MindcodeBackend backend = MindcodeServiceRegistry.get();
        if(backend == null || !backend.isAvailable()) return;

        long gen = editGeneration.get();
        String text = buffer.getText();
        String tgt = target;
        List<String> links = linkedBlocks;

        ANALYZER_EXECUTOR.submit(() -> {
            AnalysisResult result = backend.analyze(new AnalysisRequest(text, tgt, links));
            Core.app.post(() -> {
                if(editGeneration.get() == gen){
                    diagnostics = result.diagnostics();
                    onDiagnosticsUpdated.get(diagnostics);
                    onCursorMoved.run();
                }
            });
        });
    }

    private void acceptCompletion(){
        if(!completionOpen || completionItems.isEmpty()) return;
        CompletionItem item = completionItems.get(Math.max(0, Math.min(completionIndex, completionItems.size() - 1)));
        buffer.replaceRange(completionTriggerOffset, buffer.getCursor(), item.insertText());
        hideCompletion();
        // clicking a popup row makes the UI drop keyboard focus (UI.draw only keeps it for TextFields)
        if(getScene() != null) getScene().setKeyboardFocus(this);
        onBufferMutated();
        scheduleAnalysis();
    }

    private void rebuildCompletionPopup(){
        completionPopup.clearChildren();
        int maxShown = Math.min(completionItems.size(), 8);
        int start = Math.max(0, Math.min(completionIndex - maxShown / 2, completionItems.size() - maxShown));

        Table list = new Table();
        for(int i = start; i < start + maxShown; i++){
            CompletionItem item = completionItems.get(i);
            boolean selected = (i == completionIndex);
            int idx = i;

            Table row = new Table(selected ? MindcodeTheme.solid(MindcodeTheme.selectedRow) : Styles.none);
            row.left();
            row.margin(2f, 6f, 2f, 6f);

            String badge = kindBadge(item.kind());
            Color badgeColor = kindColor(item.kind());
            row.add(badge, Styles.monoLabel).color(badgeColor).width(44f).left();
            row.add(item.label(), Styles.monoLabel).color(selected ? MindcodeTheme.bright : MindcodeTheme.text).left().padRight(10f);
            if(item.detail() != null && !item.detail().isEmpty()){
                row.add(item.detail(), Styles.monoLabel).color(MindcodeTheme.dim).right().growX().ellipsis(true).maxWidth(260f);
            }

            row.clicked(() -> {
                completionIndex = idx;
                acceptCompletion();
            });

            list.add(row).growX().minWidth(380f).maxWidth(520f).row();
        }
        completionPopup.add(list).top();

        Table docs = buildDocs(completionItems.get(Math.max(0, Math.min(completionIndex, completionItems.size() - 1))));
        if(docs != null){
            completionPopup.image().color(MindcodeTheme.border).width(1f).growY().pad(0f, 4f, 0f, 4f);
            completionPopup.add(docs).top().width(340f);
        }
        completionPopup.pack();
    }

    /** Documentation panel for a completion item: signature, summary and one entry per parameter. */
    private @Nullable Table buildDocs(CompletionItem item){
        boolean hasDoc = item.documentation() != null && !item.documentation().isBlank();
        if(!hasDoc && item.signature().isEmpty()) return null;

        Table t = new Table();
        t.touchable = Touchable.disabled; // clicking the docs must not steal focus from the editor
        t.top().left();
        t.defaults().left();

        String head = item.signature().isEmpty() ? item.label() + (item.detail() == null ? "" : " " + item.detail()) : item.signature();
        t.add("[#" + kindColor(item.kind()) + "]" + escape(head) + "[]", Styles.outlineLabel).wrap().growX().padBottom(6f).row();
        if(hasDoc){
            t.add("[#" + MindcodeTheme.text + "]" + escape(item.documentation().strip()) + "[]", Styles.outlineLabel)
                .wrap().growX().padBottom(item.params().isEmpty() ? 0f : 6f).row();
        }
        for(ParamInfo param : item.params()){
            String text = "[#" + MindcodeTheme.info + "]" + escape(param.name()) + "[]"
                + (param.optional() ? " [#" + MindcodeTheme.dim + "](output)[]" : "")
                + (param.description().isEmpty() ? "" : "  [#" + MindcodeTheme.dim + "]" + escape(param.description()) + "[]");
            t.add(text, Styles.outlineLabel).wrap().growX().padBottom(2f).row();
        }
        return t;
    }

    /** Doc text is shown through markup enabled labels, so a literal '[' has to be doubled. */
    static String escape(String text){
        return text.replace("[", "[[");
    }

    // ---- Signature help ----

    /**
     * Called every frame from {@link #draw()}: refreshes the signature popup when the cursor or the text changed.
     * The scene graph must not be modified while drawing, so everything that touches the popup is posted.
     */
    private void updateSignatureHelp(boolean focused){
        long gen = editGeneration.get();
        if(!focused || completionOpen){
            if(sigPopup.parent != null) Core.app.post(this::hideSignatureHelp);
            return;
        }
        int cursor = buffer.getCursor();
        if(cursor == sigCursor && gen == sigGeneration) return;
        sigCursor = cursor;
        boolean textChanged = gen != sigGeneration;
        sigGeneration = gen;

        CallContext.Call call = CallContext.find(buffer.getText(), cursor);
        if(call == null){
            sigName = null;
            sigRequest++; // a result for a call we already left must not reopen the popup
            Core.app.post(this::hideSignatureHelp);
            return;
        }
        sigArg = call.argIndex();

        if(call.name().equals(sigName) && !textChanged){
            Core.app.post(this::rebuildSignaturePopup);
            return;
        }
        sigName = call.name();

        MindcodeBackend backend = MindcodeServiceRegistry.get();
        if(backend == null || !backend.isAvailable()) return;
        long request = ++sigRequest; // older in-flight results are stale now
        String name = call.name(), text = buffer.getText(), tgt = target;
        ANALYZER_EXECUTOR.submit(() -> {
            List<CompletionItem> items = backend.signatures(name, text, tgt);
            Core.app.post(() -> {
                if(request != sigRequest) return;
                sigItems = items;
                rebuildSignaturePopup();
            });
        });
    }

    private void rebuildSignaturePopup(){
        Scene stage = getScene();
        if(stage == null || sigItems.isEmpty() || sigArg < 0){
            hideSignatureHelp();
            return;
        }

        // pick the first overload that has a parameter at the current position; otherwise the longest
        CompletionItem item = sigItems.getFirst();
        for(CompletionItem candidate : sigItems){
            if(candidate.params().size() > sigArg){
                item = candidate;
                break;
            }
            if(candidate.params().size() > item.params().size()) item = candidate;
        }

        sigPopup.clearChildren();
        sigPopup.defaults().left();
        sigPopup.add(highlightedSignature(item), Styles.outlineLabel).left().row();
        if(item.documentation() != null && !item.documentation().isBlank()){
            sigPopup.add("[#" + MindcodeTheme.dim + "]" + escape(item.documentation().strip()) + "[]", Styles.outlineLabel)
                .wrap().width(Math.min(460f, stage.getWidth() - 40f)).padTop(4f).row();
        }
        if(sigArg < item.params().size()){
            ParamInfo active = item.params().get(sigArg);
            if(!active.description().isEmpty()){
                sigPopup.add("[#" + MindcodeTheme.info + "]" + escape(active.name()) + "[]  [#" + MindcodeTheme.text + "]"
                    + escape(active.description()) + "[]", Styles.outlineLabel)
                    .wrap().width(Math.min(460f, stage.getWidth() - 40f)).padTop(4f).row();
            }
        }
        sigPopup.pack();

        ensureMetrics();
        float localX = gutterWidth + CODE_PAD_LEFT + buffer.getCursorColumn() * charWidth;
        float localY = getHeight() - CODE_PAD_V - buffer.getCursorLine() * lineHeight; // top of the cursor line
        Vec2 pos = localToStageCoordinates(Tmp.v1.set(localX, localY));
        float px = Mathf.clamp(pos.x, 8f, Math.max(8f, stage.getWidth() - sigPopup.getWidth() - 8f));
        float py = pos.y + 4f;
        if(py + sigPopup.getHeight() > stage.getHeight() - 8f) py = pos.y - lineHeight - sigPopup.getHeight() - 4f;
        sigPopup.setPosition(px, py);
        if(sigPopup.parent != stage.root) stage.add(sigPopup);
        sigPopup.toFront();
    }

    /** {@code result = radar(a, [b], c)} with the parameter at the cursor emphasised. */
    private String highlightedSignature(CompletionItem item){
        if(item.params().isEmpty()) return "[#" + MindcodeTheme.text + "]" + escape(item.signature().isEmpty() ? item.label() + "()" : item.signature()) + "[]";

        String signature = item.signature();
        int open = signature.indexOf('(');
        int close = signature.lastIndexOf(')');
        if(open < 0 || close < open) return escape(signature);

        StringBuilder sb = new StringBuilder("[#" + MindcodeTheme.text + "]").append(escape(signature.substring(0, open + 1)));
        List<ParamInfo> params = item.params();
        for(int i = 0; i < params.size(); i++){
            ParamInfo p = params.get(i);
            // the signature text may carry ':' or 'out ' prefixes, which are not part of the parameter name
            int at = signature.indexOf(p.name(), open + 1);
            String shown = escape(at >= 0 ? signature.substring(prefixStart(signature, at, open), at + p.name().length()) : p.name());
            if(i > 0) sb.append(", ");
            sb.append(i == sigArg ? "[accent]" + shown + "[]" : shown);
        }
        return sb.append(escape(signature.substring(close))).append("[]").toString();
    }

    private static int prefixStart(String signature, int nameStart, int open){
        int start = nameStart;
        if(start > open + 1 && signature.charAt(start - 1) == ':') start--;
        if(start - 4 > open && signature.startsWith("out ", start - 4)) start -= 4;
        return start;
    }

    private void positionCompletionPopup(){
        Scene stage = getScene();
        if(stage == null) return;
        ensureMetrics();

        int line = buffer.getCursorLine();
        int col = buffer.getCursorColumn();
        float localX = gutterWidth + CODE_PAD_LEFT + col * charWidth;
        float localY = getHeight() - CODE_PAD_V - (line + 1) * lineHeight;

        Vec2 stagePos = localToStageCoordinates(Tmp.v1.set(localX, localY));
        float px = Mathf.clamp(stagePos.x, 8f, Math.max(8f, stage.getWidth() - completionPopup.getWidth() - 8f));
        float py = stagePos.y - completionPopup.getHeight() - 4f;
        if(py < 8f){
            py = stagePos.y + lineHeight + 4f;
        }
        completionPopup.setPosition(px, py);
        if(completionPopup.parent != stage.root){
            stage.add(completionPopup);
        }
        completionPopup.toFront();
    }

    private void ensureMetrics(){
        if(!metricsDirty) return;
        metricsDirty = false;

        Font font = Fonts.monospace;
        boolean hadMarkup = font.getData().markupEnabled;
        font.getData().markupEnabled = false;
        measureLayout.setText(font, "MMMMMMMMMM");
        charWidth = measureLayout.width / 10f;
        if(charWidth <= 0f) charWidth = 9f;
        lineHeight = font.getLineHeight();
        if(lineHeight <= 0f) lineHeight = 20f;

        int digits = Math.max(2, String.valueOf(buffer.getLineCount()).length());
        gutterWidth = digits * charWidth + GUTTER_PAD * 2f;

        int maxCols = 0;
        for(int i = 0; i < buffer.getLineCount(); i++){
            int len = buffer.getLineEndOffset(i) - buffer.getLineStartOffset(i);
            if(len > maxCols) maxCols = len;
        }
        maxLinePixelWidth = Math.max(400f, gutterWidth + CODE_PAD_LEFT + maxCols * charWidth + CODE_PAD_RIGHT);
        font.getData().markupEnabled = hadMarkup;
    }

    @Override
    public float getPrefWidth(){
        if(buffer == null) return 0f; // called from TextField's constructor
        ensureMetrics();
        return scrollPane != null ? Math.max(scrollPane.getWidth(), maxLinePixelWidth) : maxLinePixelWidth;
    }

    @Override
    public float getPrefHeight(){
        if(buffer == null) return 0f; // called from TextField's constructor
        ensureMetrics();
        float contentHeight = CODE_PAD_V * 2f + buffer.getLineCount() * lineHeight + 60f;
        return scrollPane != null ? Math.max(scrollPane.getHeight(), contentHeight) : contentHeight;
    }

    private int hitTest(float localX, float localY){
        ensureMetrics();
        int line = (int)Math.floor((getHeight() - CODE_PAD_V - localY) / lineHeight);
        line = Mathf.clamp(line, 0, buffer.getLineCount() - 1);
        float textX = localX - gutterWidth - CODE_PAD_LEFT;
        int col = Math.max(0, Math.round(textX / charWidth));
        return buffer.lineColToOffset(line, col);
    }

    private void ensureCursorVisible(){
        if(scrollPane == null) return;
        ensureMetrics();
        int line = buffer.getCursorLine();
        int col = buffer.getCursorColumn();
        float cx = gutterWidth + CODE_PAD_LEFT + col * charWidth;
        float cy = getHeight() - CODE_PAD_V - (line + 1) * lineHeight;
        scrollPane.scrollTo(Math.max(0f, cx - 24f), Math.max(0f, cy - lineHeight), 48f, lineHeight * 3f);
    }

    private void resetBlink(){
        lastBlinkNanos = Time.nanos();
        cursorVisible = true;
    }

    @Override
    public void draw(){
        ensureMetrics();

        Scene stage = getScene();
        boolean focused = stage != null && stage.getKeyboardFocus() == this;
        if(!focused){
            keyRepeatTask.cancel();
        }else if(Time.timeSinceNanos(lastBlinkNanos) > 500_000_000L){
            cursorVisible = !cursorVisible;
            lastBlinkNanos = Time.nanos();
        }

        updateSignatureHelp(focused);

        float x = this.x;
        float y = this.y;
        float w = getWidth();
        float h = getHeight();

        // Editor background
        tint(BG_COLOR);
        Fill.crect(x, y, w, h);

        // Gutter: same background as the editor, pinned to the left while scrolling horizontally
        float gutterX = scrollPane != null ? x + scrollPane.getVisualScrollX() : x;
        tint(BG_COLOR);
        Fill.crect(gutterX, y, gutterWidth, h);

        // Determine visible line window
        int totalLines = buffer.getLineCount();
        int firstLine = 0;
        int lastLine = totalLines - 1;
        if(scrollPane != null){
            float scrollY = scrollPane.getVisualScrollY();
            float viewH = scrollPane.getHeight();
            firstLine = Math.max(0, (int)Math.floor((scrollY - CODE_PAD_V) / lineHeight) - 1);
            lastLine = Math.min(totalLines - 1, (int)Math.ceil((scrollY + viewH - CODE_PAD_V) / lineHeight) + 1);
        }

        int cursorLine = buffer.getCursorLine();
        float topY = y + h - CODE_PAD_V;

        // Active line highlight
        if(cursorLine >= firstLine && cursorLine <= lastLine){
            float lineBottom = topY - (cursorLine + 1) * lineHeight;
            tint(ACTIVE_LINE_COLOR);
            Fill.crect(x + gutterWidth, lineBottom, w - gutterWidth, lineHeight);
        }

        drawIndentGuides(x, topY, firstLine, lastLine);

        // Selection highlight
        if(buffer.hasSelection()){
            drawSelection(x, topY, firstLine, lastLine);
        }

        // Matching bracket / block keyword highlight
        MindcodeBuffer.BracketMatch match = buffer.findMatchingDelimiter(buffer.getCursor());
        if(match != null){
            Color mColor = match.matched() ? BRACKET_MATCH_COLOR : BRACKET_UNMATCHED_COLOR;
            drawRangeBox(x, topY, match.openStart(), match.openEnd(), mColor, firstLine, lastLine);
            if(match.matched()){
                drawRangeBox(x, topY, match.closeStart(), match.closeEnd(), mColor, firstLine, lastLine);
            }
        }

        // Diagnostic underlines
        drawDiagnostics(x, topY, firstLine, lastLine);

        // Text + Gutter line numbers
        Font font = Fonts.monospace;
        boolean hadMarkup = font.getData().markupEnabled;
        font.getData().markupEnabled = false;

        int spanIdx = findFirstSpanAfter(buffer.getLineStartOffset(firstLine));
        String fullText = buffer.getText();

        for(int line = firstLine; line <= lastLine; line++){
            int lineStart = buffer.getLineStartOffset(line);
            int lineEnd = buffer.getLineEndOffset(line);
            float lineTop = topY - line * lineHeight;

            // Draw syntax-highlighted segments on this line
            float drawX = x + gutterWidth + CODE_PAD_LEFT;
            int pos = lineStart;

            while(spanIdx < highlightSpans.size() && highlightSpans.get(spanIdx).endOffset() <= lineStart){
                spanIdx++;
            }

            int localSpanIdx = spanIdx;
            while(pos < lineEnd){
                if(localSpanIdx < highlightSpans.size()){
                    HighlightSpan span = highlightSpans.get(localSpanIdx);
                    if(span.startOffset() >= lineEnd){
                        // Rest of line is default color
                        drawSegment(font, fullText, pos, lineEnd, drawX, lineTop, MindcodeTheme.text);
                        break;
                    }
                    if(span.startOffset() > pos){
                        int segEnd = Math.min(span.startOffset(), lineEnd);
                        drawSegment(font, fullText, pos, segEnd, drawX, lineTop, MindcodeTheme.text);
                        drawX += (segEnd - pos) * charWidth;
                        pos = segEnd;
                        continue;
                    }
                    int segEnd = Math.min(span.endOffset(), lineEnd);
                    drawSegment(font, fullText, pos, segEnd, drawX, lineTop, tokenColor(span.category()));
                    drawX += (segEnd - pos) * charWidth;
                    pos = segEnd;
                    if(span.endOffset() <= lineEnd){
                        localSpanIdx++;
                    }
                }else{
                    drawSegment(font, fullText, pos, lineEnd, drawX, lineTop, MindcodeTheme.text);
                    break;
                }
            }

            // Draw line number in gutter (aligned to scrollX so gutter stays visible)
            String numStr = String.valueOf(line + 1);
            float numX = gutterX + gutterWidth - GUTTER_PAD - numStr.length() * charWidth;
            font.setColor(line == cursorLine ? MindcodeTheme.text : MindcodeTheme.dim);
            font.getColor().a *= parentAlpha;
            font.draw(numStr, numX, lineTop);

            // Gutter diagnostic dot
            Severity lineSev = lineSeverity(line + 1);
            if(lineSev != null){
                tint(lineSev == Severity.ERROR ? MindcodeTheme.error : MindcodeTheme.warning);
                Fill.crect(gutterX + 2f, lineTop - lineHeight + 2f, 3f, lineHeight - 4f);
            }
        }

        font.getData().markupEnabled = hadMarkup;
        font.setColor(MindcodeTheme.text);

        // Draw cursor
        if(focused && cursorVisible){
            int col = buffer.getCursorColumn();
            float cx = x + gutterWidth + CODE_PAD_LEFT + col * charWidth;
            float cy = topY - (cursorLine + 1) * lineHeight;
            tint(CURSOR_COLOR);
            Fill.crect(cx, cy, 2f, lineHeight);
        }

        Draw.reset();
    }

    /** Sets the draw colour, keeping the colour's own alpha (Draw.color(Color, float) would replace it). */
    private void tint(Color c){
        Draw.color(c.r, c.g, c.b, c.a * parentAlpha);
    }

    private void drawSegment(Font font, String text, int start, int end, float x, float y, Color color){
        if(end <= start) return;
        font.setColor(color.r, color.g, color.b, color.a * parentAlpha);
        font.draw(text, x, y, start, end, 0f, Align.left, false);
    }

    private void drawIndentGuides(float x, float topY, int firstLine, int lastLine){
        int tab = Math.max(1, buffer.getTabSize());
        String text = buffer.getText();
        tint(INDENT_GUIDE_COLOR);
        for(int l = firstLine; l <= lastLine; l++){
            int start = buffer.getLineStartOffset(l), end = buffer.getLineEndOffset(l);
            int indent = 0;
            while(start + indent < end && text.charAt(start + indent) == ' ') indent++;
            if(start + indent >= end) continue; //blank line
            float ly = topY - (l + 1) * lineHeight;
            for(int c = tab; c <= indent; c += tab){
                Fill.crect(x + gutterWidth + CODE_PAD_LEFT + (c - tab) * charWidth, ly, 1f, lineHeight);
            }
        }
    }

    private void drawSelection(float x, float topY, int firstLine, int lastLine){
        int selStart = buffer.getSelectionStart();
        int selEnd = buffer.getSelectionEnd();
        int[] sLc = buffer.offsetToLineCol(selStart);
        int[] eLc = buffer.offsetToLineCol(selEnd);

        tint(SELECTION_COLOR);
        int fromL = Math.max(firstLine, sLc[0]);
        int toL = Math.min(lastLine, eLc[0]);
        for(int l = fromL; l <= toL; l++){
            int lineLen = buffer.getLineEndOffset(l) - buffer.getLineStartOffset(l);
            int cStart = (l == sLc[0]) ? sLc[1] : 0;
            int cEnd = (l == eLc[0]) ? eLc[1] : lineLen + 1;
            if(cEnd > cStart){
                float sx = x + gutterWidth + CODE_PAD_LEFT + cStart * charWidth;
                float sy = topY - (l + 1) * lineHeight;
                Fill.crect(sx, sy, (cEnd - cStart) * charWidth, lineHeight);
            }
        }
    }

    private void drawRangeBox(float x, float topY, int startOffset, int endOffset, Color color, int firstLine, int lastLine){
        if(startOffset < 0 || endOffset <= startOffset) return;
        int[] lc = buffer.offsetToLineCol(startOffset);
        if(lc[0] < firstLine || lc[0] > lastLine) return;
        float bx = x + gutterWidth + CODE_PAD_LEFT + lc[1] * charWidth;
        float by = topY - (lc[0] + 1) * lineHeight;
        tint(color);
        Fill.crect(bx, by, (endOffset - startOffset) * charWidth, lineHeight);
    }

    private void drawDiagnostics(float x, float topY, int firstLine, int lastLine){
        for(Diagnostic d : diagnostics){
            if(d.severity() == Severity.INFO) continue;
            int sl = d.startLine() - 1;
            int el = d.endLine() - 1;
            if(el < firstLine || sl > lastLine) continue;

            Color c = d.severity() == Severity.ERROR ? MindcodeTheme.error : MindcodeTheme.warning;
            tint(c);

            int fromL = Math.max(firstLine, sl);
            int toL = Math.min(lastLine, el);
            for(int l = fromL; l <= toL; l++){
                int lineLen = buffer.getLineEndOffset(l) - buffer.getLineStartOffset(l);
                int cStart = (l == sl) ? Math.max(0, d.startColumn() - 1) : 0;
                int cEnd = (l == el) ? Math.max(cStart + 1, d.endColumn() - 1) : Math.max(cStart + 1, lineLen);
                float ux = x + gutterWidth + CODE_PAD_LEFT + cStart * charWidth;
                float uy = topY - (l + 1) * lineHeight + 1f;
                float len = Math.max(charWidth, (cEnd - cStart) * charWidth);
                for(float dx = 0f; dx < len; dx += 2f){ //squiggle
                    Fill.crect(ux + dx, uy + (((int)(dx / 2f) & 1) == 0 ? 0f : 1.5f), Math.min(2f, len - dx), 1.5f);
                }
            }
        }
    }

    private @Nullable Severity lineSeverity(int line1){
        Severity best = null;
        for(Diagnostic d : diagnostics){
            if(line1 >= d.startLine() && line1 <= d.endLine()){
                if(d.severity() == Severity.ERROR) return Severity.ERROR;
                if(d.severity() == Severity.WARNING) best = Severity.WARNING;
            }
        }
        return best;
    }

    private int findFirstSpanAfter(int offset){
        int lo = 0, hi = highlightSpans.size() - 1;
        int ans = highlightSpans.size();
        while(lo <= hi){
            int mid = (lo + hi) >>> 1;
            if(highlightSpans.get(mid).endOffset() > offset){
                ans = mid;
                hi = mid - 1;
            }else{
                lo = mid + 1;
            }
        }
        return ans;
    }

    private static int findPrefixStart(String text, int offset){
        int start = offset;
        while(start > 0){
            char c = text.charAt(start - 1);
            if(Character.isLetterOrDigit(c) || c == '_' || c == '@' || c == '-' || c == '#'){
                start--;
            }else{
                break;
            }
        }
        return start;
    }

    private static final ObjectMap<String, Color> TOKEN_COLORS = new ObjectMap<>();

    private static Color hex(String h){
        return TOKEN_COLORS.get(h, () -> Color.valueOf(h));
    }

    private static Color tokenColor(TokenCategory cat){
        return switch(cat){
            case CONTROL_KEYWORD -> hex("c586c0");
            case MODIFIER_KEYWORD, KEYWORD -> hex("569cd6");
            case FUNCTION -> hex("dcdcaa");
            case BUILTIN -> hex("4ec9b0");
            case PROPERTY -> hex("9cdcfe");
            case STRING -> hex("ce9178");
            case NUMBER -> hex("b5cea8");
            case COMMENT -> hex("6a9955");
            case DIRECTIVE -> hex("c586c0");
            case OPERATOR -> MindcodeTheme.text;
            case BRACKET -> hex("ffd700");
            case LABEL -> hex("4fc1ff");
            case ERROR -> MindcodeTheme.error;
            default -> MindcodeTheme.text;
        };
    }

    private static String kindBadge(CompletionKind kind){
        return switch(kind){
            case FUNCTION -> "fn";
            case VARIABLE -> "var";
            case PARAMETER -> "prm";
            case BUILTIN -> "@";
            case CONTENT -> "cnt";
            case PROPERTY -> "prp";
            case LINK -> "lnk";
            case DIRECTIVE -> "#";
            case KEYWORD -> "kw";
            case SNIPPET -> "snp";
        };
    }

    private static Color kindColor(CompletionKind kind){
        return switch(kind){
            case FUNCTION -> hex("dcdcaa");
            case VARIABLE, PARAMETER -> hex("9cdcfe");
            case BUILTIN, CONTENT -> hex("4ec9b0");
            case PROPERTY -> hex("9cdcfe");
            case LINK -> MindcodeTheme.ok;
            case DIRECTIVE, KEYWORD -> hex("c586c0");
            case SNIPPET -> hex("569cd6");
        };
    }
}
