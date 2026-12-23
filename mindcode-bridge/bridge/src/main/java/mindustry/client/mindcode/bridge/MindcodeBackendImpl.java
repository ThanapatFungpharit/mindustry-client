package mindustry.client.mindcode.bridge;

import io.github.cardillan.mindcode.Version;
import io.github.cardillan.mindcode.common.InputFile;
import io.github.cardillan.mindcode.common.InputFiles;
import io.github.cardillan.mindcode.compiler.ContextFactory;
import io.github.cardillan.mindcode.compiler.MindcodeCompiler;
import io.github.cardillan.mindcode.compiler.optimization.OptimizationLevel;
import io.github.cardillan.mindcode.decompiler.MlogDecompiler;
import io.github.cardillan.mindcode.logic.opcodes.ProcessorType;
import io.github.cardillan.mindcode.logic.opcodes.ProcessorVersion;
import io.github.cardillan.mindcode.messages.ListMessageLogger;
import io.github.cardillan.mindcode.profile.CompilerProfile;
import io.github.cardillan.mindcode.profile.options.Target;
import mindustry.client.mindcode.spi.MindcodeBackend;
import mindustry.client.mindcode.spi.MindcodeModels.*;

import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * {@link MindcodeBackend} implementation delegating to the independent Mindcode compiler module.
 */
public class MindcodeBackendImpl implements MindcodeBackend{
    private static final List<TargetInfo> SUPPORTED_TARGETS = List.of(
        new TargetInfo("8.2m", "8.2 Micro (Mindustry v8)", false),
        new TargetInfo("8.2l", "8.2 Logic (Mindustry v8)", false),
        new TargetInfo("8.2h", "8.2 Hyper (Mindustry v8)", false),
        new TargetInfo("8.2w", "8.2 World (Privileged)", true),
        new TargetInfo("8.1m", "8.1 Micro", false),
        new TargetInfo("8.1w", "8.1 World (Privileged)", true),
        new TargetInfo("7.1m", "7.1 Micro (Mindustry v7)", false),
        new TargetInfo("7.1w", "7.1 World (Mindustry v7)", true)
    );

    @Override
    public boolean isAvailable(){
        return true;
    }

    @Override
    public String getCompilerVersion(){
        return Version.getVersion();
    }

    @Override
    public CompileResult compile(CompileRequest request){
        long start = System.nanoTime();
        String source = request.source() == null ? "" : request.source();
        OptimizationLevel level = switch(request.optimization() == null ? OptimizationPreset.AGGRESSIVE : request.optimization()){
            case NONE -> OptimizationLevel.NONE;
            case BASIC -> OptimizationLevel.BASIC;
            case AGGRESSIVE -> OptimizationLevel.ADVANCED;
        };

        ListMessageLogger logger = new ListMessageLogger();
        CompilerProfile profile = CompilerProfile.forOptimizations(false, true, level);
        profile.setTarget(ProcessorVersion.V8C, ProcessorType.MICRO_PROCESSOR);
        MindcodeDiagnosticsEngine.applyTarget(profile, request.target());
        profile.setRun(request.runEmulator());

        InputFiles inputFiles = InputFiles.fromSource(source);
        InputFile mainFile = inputFiles.getMainInputFile();
        MindcodeCompiler compiler = new MindcodeCompiler(logger, profile, inputFiles);

        try{
            compiler.safeCompile();
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            boolean success = !compiler.hasInternalError() && !compiler.hasCompilerErrors();
            String output = success ? compiler.getOutput() : "";
            String emuOut = request.runEmulator() && success ? compiler.getTextBufferOutput() : "";
            int instructions = compiler.getExecutableInstructions().size();
            List<Diagnostic> diagnostics = MindcodeDiagnosticsEngine.convertMessages(logger.getMessages(), mainFile);
            return new CompileResult(success, output, emuOut, instructions, elapsedMs, diagnostics);
        }catch(Throwable t){
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            return new CompileResult(false, "", "", 0, elapsedMs, List.of(
                new Diagnostic(Severity.ERROR, 1, 1, 1, 1, "Compilation failed: " + t.getMessage())
            ));
        }finally{
            ContextFactory.clearContexts();
        }
    }

    @Override
    public AnalysisResult analyze(AnalysisRequest request){
        return MindcodeDiagnosticsEngine.analyze(request);
    }

    @Override
    public List<HighlightSpan> tokenize(String source){
        return MindcodeTokenizer.tokenize(source);
    }

    @Override
    public List<CompletionItem> complete(CompletionRequest request){
        return MindcodeCompletionProvider.complete(request);
    }

    @Override
    public List<CompletionItem> signatures(String name, String source, String target){
        try{
            return MindcodeCompletionProvider.signatures(name, source, target);
        }catch(Throwable t){
            return List.of();
        }
    }

    @Override
    public DecompileResult decompile(String mlog, boolean preamble){
        if(mlog == null || mlog.isBlank()){
            return new DecompileResult(true, "", List.of());
        }
        try{
            String result = MlogDecompiler.decompile(mlog, preamble);
            return new DecompileResult(true, result, List.of());
        }catch(Throwable t){
            return new DecompileResult(false, "", List.of(
                new Diagnostic(Severity.ERROR, 1, 1, 1, 1, "Decompilation failed: " + t.getMessage())
            ));
        }
    }

    @Override
    public List<TargetInfo> getSupportedTargets(){
        return SUPPORTED_TARGETS;
    }
}
