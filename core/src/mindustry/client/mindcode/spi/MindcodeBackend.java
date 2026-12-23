package mindustry.client.mindcode.spi;

import mindustry.client.mindcode.spi.MindcodeModels.*;

import java.util.*;

/**
 * Compiler-agnostic Service Provider Interface for Mindcode language and compiler integration.
 * Implementations are discovered via {@link ServiceLoader} so {@code :core} has no compile-time
 * dependency on Mindcode internals.
 */
public interface MindcodeBackend{
    boolean isAvailable();

    String getCompilerVersion();

    CompileResult compile(CompileRequest request);

    AnalysisResult analyze(AnalysisRequest request);

    List<HighlightSpan> tokenize(String source);

    List<CompletionItem> complete(CompletionRequest request);

    /**
     * All signatures (overloads) of the function {@code name}: built-ins for the target plus functions
     * declared in {@code source}. Used for signature help.
     */
    List<CompletionItem> signatures(String name, String source, String target);

    DecompileResult decompile(String mlog, boolean preamble);

    List<TargetInfo> getSupportedTargets();
}
