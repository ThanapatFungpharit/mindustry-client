package mindustry.client.mindcode.spi;

import java.util.*;

/** Data transfer models for {@link MindcodeBackend}. */
public final class MindcodeModels{
    private MindcodeModels(){
    }

    public enum OptimizationPreset{
        NONE("None"),
        BASIC("Basic"),
        AGGRESSIVE("Aggressive");

        public final String displayName;

        OptimizationPreset(String displayName){
            this.displayName = displayName;
        }
    }

    public enum Severity{
        ERROR,
        WARNING,
        INFO
    }

    public enum TokenCategory{
        DEFAULT,
        KEYWORD,
        CONTROL_KEYWORD,
        MODIFIER_KEYWORD,
        FUNCTION,
        BUILTIN,
        PROPERTY,
        STRING,
        NUMBER,
        COMMENT,
        DIRECTIVE,
        OPERATOR,
        BRACKET,
        LABEL,
        ERROR
    }

    public enum CompletionKind{
        KEYWORD,
        FUNCTION,
        PROPERTY,
        BUILTIN,
        CONTENT,
        VARIABLE,
        PARAMETER,
        LINK,
        DIRECTIVE,
        SNIPPET
    }

    public record TargetInfo(String id, String label, boolean privileged){
    }

    public record CompileRequest(
        String source,
        String target,
        boolean runEmulator,
        OptimizationPreset optimization,
        List<String> linkedBlocks
    ){
    }

    public record CompileResult(
        boolean success,
        String mlog,
        String emulatorOutput,
        int instructionCount,
        long compileMillis,
        List<Diagnostic> diagnostics
    ){
    }

    public record AnalysisRequest(
        String source,
        String target,
        List<String> linkedBlocks
    ){
    }

    public record SymbolInfo(
        String name,
        CompletionKind kind,
        String detail,
        int line,
        int column
    ){
    }

    public record AnalysisResult(
        List<Diagnostic> diagnostics,
        List<SymbolInfo> symbols
    ){
    }

    public record Diagnostic(
        Severity severity,
        int startLine,
        int startColumn,
        int endLine,
        int endColumn,
        String message
    ){
    }

    public record HighlightSpan(
        int startOffset,
        int endOffset,
        TokenCategory category
    ){
    }

    public record CompletionRequest(
        String source,
        int cursorOffset,
        int line,
        int column,
        String target,
        List<String> linkedBlocks
    ){
    }

    /** A function parameter as shown to the user: a readable name and what it means. */
    public record ParamInfo(
        String name,
        String description,
        boolean optional
    ){
    }

    /**
     * @param signature full call form for display, e.g. {@code result = radar(filter1, ..., order)}; empty if not a function
     * @param params    readable parameters in call order; empty if not a function
     */
    public record CompletionItem(
        String label,
        String insertText,
        CompletionKind kind,
        String detail,
        String documentation,
        String signature,
        List<ParamInfo> params
    ){
        public CompletionItem(String label, String insertText, CompletionKind kind, String detail, String documentation){
            this(label, insertText, kind, detail, documentation, "", List.of());
        }
    }

    public record DecompileResult(
        boolean success,
        String mindcode,
        List<Diagnostic> diagnostics
    ){
    }
}
