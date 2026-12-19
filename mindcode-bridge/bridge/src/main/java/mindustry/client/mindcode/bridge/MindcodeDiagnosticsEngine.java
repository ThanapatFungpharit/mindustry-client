package mindustry.client.mindcode.bridge;

import io.github.cardillan.mindcode.common.InputFile;
import io.github.cardillan.mindcode.common.InputFiles;
import io.github.cardillan.mindcode.common.SourcePosition;
import io.github.cardillan.mindcode.compiler.CompilationPhase;
import io.github.cardillan.mindcode.compiler.ContextFactory;
import io.github.cardillan.mindcode.compiler.MindcodeCompiler;
import io.github.cardillan.mindcode.compiler.ast.nodes.*;
import io.github.cardillan.mindcode.compiler.optimization.OptimizationLevel;
import io.github.cardillan.mindcode.messages.ListMessageLogger;
import io.github.cardillan.mindcode.messages.MessageLevel;
import io.github.cardillan.mindcode.messages.MindcodeMessage;
import io.github.cardillan.mindcode.profile.CompilerProfile;
import io.github.cardillan.mindcode.profile.options.CompilerOptions;
import io.github.cardillan.mindcode.profile.options.Target;
import mindustry.client.mindcode.spi.MindcodeModels.*;

import java.util.*;

/**
 * Runs phased Mindcode compilation to extract structured diagnostics (errors/warnings/info)
 * and AST symbols for the editor language service.
 */
public final class MindcodeDiagnosticsEngine{
    private MindcodeDiagnosticsEngine(){
    }

    public static AnalysisResult analyze(AnalysisRequest request){
        String source = request.source() == null ? "" : request.source();
        if(source.isBlank()){
            return new AnalysisResult(List.of(), List.of());
        }

        ListMessageLogger logger = new ListMessageLogger();
        CompilerProfile profile = CompilerProfile.forOptimizations(false, true, OptimizationLevel.BASIC);
        applyTarget(profile, request.target());
        profile.getOption(CompilerOptions.ENFORCE_SIZE_LIMITS).setValue(false);

        InputFiles inputFiles = InputFiles.fromSource(source);
        InputFile mainFile = inputFiles.getMainInputFile();

        List<SymbolInfo> symbols = new ArrayList<>();
        MindcodeCompiler compiler = new MindcodeCompiler(CompilationPhase.PRINTER, logger, profile, inputFiles);
        try{
            compiler.safeCompile();
            AstModule mainModule = compiler.getModule(mainFile);
            if(mainModule != null){
                collectSymbols(mainModule, symbols);
            }
        }catch(Throwable ignored){
            // Diagnostics are still captured via messageLogger
        }finally{
            ContextFactory.clearContexts();
        }

        return new AnalysisResult(convertMessages(logger.getMessages(), mainFile), symbols);
    }

    static void applyTarget(CompilerProfile profile, String targetStr){
        if(targetStr != null && !targetStr.isBlank()){
            Target parsed = Target.fromStringNullable(targetStr.trim());
            if(parsed != null){
                profile.setTarget(parsed);
            }
        }
    }

    static List<Diagnostic> convertMessages(List<MindcodeMessage> messages, InputFile mainFile){
        List<Diagnostic> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();

        for(MindcodeMessage msg : messages){
            Severity severity = switch(msg.level()){
                case ERROR -> Severity.ERROR;
                case WARNING -> Severity.WARNING;
                case INFO -> Severity.INFO;
                case DEBUG -> null;
            };
            if(severity == null) continue;
            // Skip timing/summary INFO messages without source position unless meaningful
            SourcePosition pos = msg.sourcePosition();
            if(severity == Severity.INFO && pos.isEmpty()) continue;

            int startLine = 1;
            int startCol = 1;
            int endLine = 1;
            int endCol = 1;
            String text = msg.message();

            if(!pos.isEmpty()){
                if(pos.inputFile() == mainFile){
                    SourcePosition translated = pos.inputFile().getPositionTranslator().apply(pos);
                    startLine = Math.max(1, translated.start().line());
                    startCol = Math.max(1, translated.start().column());
                    endLine = Math.max(startLine, translated.end().line());
                    endCol = Math.max(1, translated.end().column());
                    if(endLine == startLine && endCol <= startCol){
                        endCol = startCol + 1;
                    }
                }else{
                    text = pos.formatForLog() + ": " + text;
                }
            }

            String key = severity + ":" + startLine + ":" + startCol + ":" + text;
            if(seen.add(key)){
                result.add(new Diagnostic(severity, startLine, startCol, endLine, endCol, text));
            }
        }

        return result;
    }

    static void collectSymbols(AstMindcodeNode node, List<SymbolInfo> out){
        if(node instanceof AstFunctionDeclaration fn){
            StringBuilder detail = new StringBuilder("(");
            List<AstFunctionParameter> params = fn.getParameters();
            for(int i = 0; i < params.size(); i++){
                AstFunctionParameter p = params.get(i);
                if(i > 0) detail.append(", ");
                if(p.hasOutModifier() && !p.hasInModifier()) detail.append("out ");
                else if(p.hasInModifier() && p.hasOutModifier()) detail.append("in out ");
                else if(p.hasRefModifier()) detail.append("ref ");
                detail.append(p.getName());
                if(p.isVarargs()) detail.append("...");
            }
            detail.append(")");
            SourcePosition pos = fn.getIdentifier().sourcePosition();
            out.add(new SymbolInfo(fn.getName(), CompletionKind.FUNCTION, detail.toString(),
                pos.line(), pos.column()));
        }else if(node instanceof AstVariablesDeclaration decl){
            String kindLabel = decl.isConstantDeclaration() ? "const" : "var";
            for(AstVariableSpecification spec : decl.getVariables()){
                SourcePosition pos = spec.getIdentifier().sourcePosition();
                String detail = spec.isArray() ? kindLabel + "[]" : kindLabel;
                out.add(new SymbolInfo(spec.getName(), CompletionKind.VARIABLE, detail,
                    pos.line(), pos.column()));
            }
        }else if(node instanceof AstParameter param){
            SourcePosition pos = param.getName().sourcePosition();
            out.add(new SymbolInfo(param.getParameterName(), CompletionKind.PARAMETER, "param",
                pos.line(), pos.column()));
        }else if(node instanceof AstAssignment assign && assign.getTarget() instanceof AstIdentifier id){
            SourcePosition pos = id.sourcePosition();
            out.add(new SymbolInfo(id.getName(), CompletionKind.VARIABLE, "var",
                pos.line(), pos.column()));
        }

        for(AstMindcodeNode child : node.getChildren()){
            collectSymbols(child, out);
        }
    }
}
