package mindustry.client.mindcode.bridge;

import io.github.cardillan.mindcode.common.InputFile;
import io.github.cardillan.mindcode.common.InputFiles;
import io.github.cardillan.mindcode.compiler.CompilationPhase;
import io.github.cardillan.mindcode.compiler.ContextFactory;
import io.github.cardillan.mindcode.compiler.MindcodeCompiler;
import io.github.cardillan.mindcode.compiler.antlr.MindcodeLexer;
import io.github.cardillan.mindcode.compiler.ast.nodes.AstFunctionDeclaration;
import io.github.cardillan.mindcode.compiler.ast.nodes.AstFunctionParameter;
import io.github.cardillan.mindcode.compiler.ast.nodes.AstMindcodeNode;
import io.github.cardillan.mindcode.compiler.ast.nodes.AstModule;
import io.github.cardillan.mindcode.compiler.functions.BaseFunctionMapper;
import io.github.cardillan.mindcode.compiler.functions.FunctionMapper.FunctionSample;
import io.github.cardillan.mindcode.compiler.generation.variables.StandardNameCreator;
import io.github.cardillan.mindcode.logic.instructions.InstructionProcessor;
import io.github.cardillan.mindcode.logic.instructions.InstructionProcessorFactory;
import io.github.cardillan.mindcode.logic.mimex.*;
import io.github.cardillan.mindcode.logic.opcodes.Opcode;
import io.github.cardillan.mindcode.logic.opcodes.ProcessorType;
import io.github.cardillan.mindcode.logic.opcodes.ProcessorVersion;
import io.github.cardillan.mindcode.messages.ListMessageLogger;
import io.github.cardillan.mindcode.profile.CompilerProfile;
import io.github.cardillan.mindcode.profile.options.CompilerOptionFactory;
import io.github.cardillan.mindcode.profile.options.CompilerOptionValue;
import io.github.cardillan.mindcode.profile.options.Target;
import mindustry.client.mindcode.spi.MindcodeModels.*;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.Token;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Contextual code completion provider backed by MindcodeLexer, MindustryMetadata,
 * BaseFunctionMapper, CompilerOptionFactory, and user AST symbols.
 */
public final class MindcodeCompletionProvider{
    private static final List<String> SYSTEM_LIBRARIES = List.of(
        "arrays", "bigarray", "blocks", "compatibility", "devtools",
        "graphics", "math", "printing", "units"
    );

    private static final List<String> KEYWORDS = List.of(
        "allocate", "atomic", "begin", "break", "cached", "case", "const", "continue",
        "debug", "def", "descending", "do", "elif", "else", "elsif", "end",
        "export", "external", "false", "for", "guarded", "heap", "if", "in",
        "inline", "internal", "linked", "loop", "mlog", "module", "noinit", "noinline",
        "not", "null", "and", "or", "out", "param", "private", "public", "ref",
        "remote", "require", "return", "stack", "then", "true", "var", "void",
        "volatile", "when", "while"
    );

    private static final Pattern DECL_FALLBACK = Pattern.compile(
        "(?m)^\\s*(?:(?:inline|noinline|export|private|public)\\s+)*(?:def|void)\\s+([a-zA-Z_][a-zA-Z0-9_]*)\\s*\\(([^)]*)\\)"
            + "|^\\s*(?:(?:const|var|param|linked|external|volatile|cached|noinit)\\s+)+([a-zA-Z_][a-zA-Z0-9_]*)"
    );

    private MindcodeCompletionProvider(){
    }

    public static List<CompletionItem> complete(CompletionRequest request){
        String source = request.source() == null ? "" : request.source();
        int offset = Math.max(0, Math.min(request.cursorOffset(), source.length()));
        String prefix = extractPrefix(source, offset);
        int prefixStart = offset - prefix.length();

        Target target = resolveTarget(request.target());
        MindustryMetadata metadata = MindustryMetadata.forVersion(target.version());

        // Inspect tokens before prefixStart to determine syntactic context
        String beforePrefix = source.substring(0, prefixStart);
        List<Token> tokens = lex(beforePrefix);
        Token lastToken = tokens.isEmpty() ? null : tokens.getLast();

        List<CompletionItem> candidates = new ArrayList<>();

        if(isInsideDirectiveValue(tokens)){
            completeDirectiveValue(tokens, prefix, candidates);
        }else if(isInsideDirectiveName(lastToken, prefix)){
            completeDirectiveNames(prefix, candidates);
        }else if(lastToken != null && lastToken.getType() == MindcodeLexer.REQUIRE){
            completeLibraries(prefix, candidates);
        }else if(lastToken != null && lastToken.getType() == MindcodeLexer.DOT){
            completeProperties(metadata, target, prefix, candidates);
        }else if(prefix.startsWith("@")){
            completeBuiltins(metadata, prefix, candidates);
        }else if(isInMlogMode(beforePrefix)){
            completeMlog(metadata, prefix, candidates);
        }else{
            completeGeneral(source, request.linkedBlocks(), metadata, target, prefix, candidates);
        }

        return rankAndDeduplicate(candidates, prefix);
    }

    private static Target resolveTarget(String targetStr){
        if(targetStr != null && !targetStr.isBlank()){
            Target t = Target.fromStringNullable(targetStr.trim());
            if(t != null) return t;
        }
        return new Target(ProcessorVersion.V8C, ProcessorType.MICRO_PROCESSOR);
    }

    private static String extractPrefix(String source, int offset){
        int start = offset;
        while(start > 0){
            char c = source.charAt(start - 1);
            if(Character.isLetterOrDigit(c) || c == '_' || c == '@' || c == '-' || c == '#'){
                start--;
            }else{
                break;
            }
        }
        return source.substring(start, offset);
    }

    private static List<Token> lex(String text){
        if(text.isEmpty()) return List.of();
        MindcodeLexer lexer = new MindcodeLexer(CharStreams.fromString(text));
        lexer.removeErrorListeners();
        List<Token> list = new ArrayList<>();
        while(true){
            Token t = lexer.nextToken();
            if(t.getType() == Token.EOF) break;
            int type = t.getType();
            if(type != MindcodeLexer.WHITESPACE && type != MindcodeLexer.NEWLINE
                && type != MindcodeLexer.MLOGWHITESPACE && type != MindcodeLexer.DIRECTIVEWHITESPACE){
                list.add(t);
            }
        }
        return list;
    }

    private static boolean isInMlogMode(String text){
        MindcodeLexer lexer = new MindcodeLexer(CharStreams.fromString(text));
        lexer.removeErrorListeners();
        while(lexer.nextToken().getType() != Token.EOF){
            // advance lexer to final mode
        }
        return lexer._mode == MindcodeLexer.InMlogBlock;
    }

    private static boolean isInsideDirectiveName(Token lastToken, String prefix){
        if(prefix.startsWith("#")) return true;
        return lastToken != null && (lastToken.getType() == MindcodeLexer.HASHSET || lastToken.getType() == MindcodeLexer.HASHSETLOCAL);
    }

    private static boolean isInsideDirectiveValue(List<Token> tokens){
        if(tokens.size() < 2) return false;
        Token last = tokens.getLast();
        if(last.getType() != MindcodeLexer.DIRECTIVEASSIGN && last.getType() != MindcodeLexer.DIRECTIVECOMMA){
            return false;
        }
        for(int i = tokens.size() - 2; i >= 0; i--){
            int t = tokens.get(i).getType();
            if(t == MindcodeLexer.HASHSET || t == MindcodeLexer.HASHSETLOCAL) return true;
            if(t == MindcodeLexer.SEMICOLON) return false;
        }
        return false;
    }

    private static void completeDirectiveNames(String prefix, List<CompletionItem> out){
        if("#set".startsWith(prefix)){
            out.add(new CompletionItem("#set", "#set ", CompletionKind.DIRECTIVE, "directive", "Set global compiler option"));
            out.add(new CompletionItem("#setlocal", "#setlocal ", CompletionKind.DIRECTIVE, "directive", "Set local/module compiler option"));
            out.add(new CompletionItem("#declare", "#declare ", CompletionKind.DIRECTIVE, "directive", "Declare external or linked symbols"));
        }
        if(!prefix.startsWith("#")){
            for(CompilerOptionValue<?> opt : CompilerOptionFactory.createCompilerOptions(false).values()){
                if(opt.getAvailability().isDirective()){
                    out.add(new CompletionItem(opt.getOptionName(), opt.getOptionName() + " = ",
                        CompletionKind.DIRECTIVE, opt.getCategory().name().toLowerCase(), opt.getDescription()));
                }
            }
        }
    }

    private static void completeDirectiveValue(List<Token> tokens, String prefix, List<CompletionItem> out){
        String optionName = null;
        for(int i = tokens.size() - 1; i >= 0; i--){
            Token t = tokens.get(i);
            if(t.getType() == MindcodeLexer.DIRECTIVEVALUE){
                optionName = t.getText();
                break;
            }
        }
        if(optionName == null) return;

        if("target".equals(optionName)){
            for(String target : ProcessorVersion.getPossibleVersions()){
                out.add(new CompletionItem(target, target, CompletionKind.DIRECTIVE, "target", "Processor target " + target));
            }
            return;
        }

        Enum<?> optEnum = CompilerOptionFactory.DIRECTIVE_OPTION_MAP.get(optionName);
        if(optEnum == null) return;
        CompilerOptionValue<?> opt = CompilerOptionFactory.createCompilerOptions(false).get(optEnum);
        if(opt == null) return;

        Class<?> type = opt.getValueType();
        if(type == Boolean.class){
            out.add(new CompletionItem("true", "true", CompletionKind.KEYWORD, "boolean", opt.getDescription()));
            out.add(new CompletionItem("false", "false", CompletionKind.KEYWORD, "boolean", opt.getDescription()));
        }else if(type.isEnum()){
            for(Object constant : type.getEnumConstants()){
                String name = constant.toString().toLowerCase(Locale.ROOT).replace('_', '-');
                out.add(new CompletionItem(name, name, CompletionKind.DIRECTIVE, type.getSimpleName(), opt.getDescription()));
            }
        }
    }

    private static void completeLibraries(String prefix, List<CompletionItem> out){
        for(String lib : SYSTEM_LIBRARIES){
            out.add(new CompletionItem(lib, lib + ";", CompletionKind.KEYWORD, "system library",
                "Require Mindcode system library '" + lib + "'"));
        }
    }

    private static void completeProperties(MindustryMetadata metadata, Target target, String prefix, List<CompletionItem> out){
        for(LAccess access : metadata.getAllLAccesses()){
            if(!access.sensor() && access.privileged() && !target.type().privileged()) continue;
            String name = access.name().startsWith("@") ? access.name().substring(1) : access.name();
            String params = access.parameters().isEmpty() ? "" : "(" + access.parameters() + ")";
            String insert = access.control() ? name + "(" : name;
            out.add(new CompletionItem(name, insert, CompletionKind.PROPERTY,
                (access.control() ? "control" : "sensor") + params,
                "Mindustry property @" + name));
        }
    }

    private static void completeBuiltins(MindustryMetadata metadata, String prefix, List<CompletionItem> out){
        for(LVariable v : metadata.getAllLVars()){
            if(v.name().startsWith("@")){
                out.add(new CompletionItem(v.name(), v.name(), CompletionKind.BUILTIN, "built-in var",
                    v.constant() ? "Built-in constant" : "Built-in variable"));
            }
        }
        for(Item item : metadata.getAllItems()){
            out.add(new CompletionItem(item.name(), item.name(), CompletionKind.CONTENT, "item", "Item " + item.contentName()));
        }
        for(Liquid liquid : metadata.getAllLiquids()){
            out.add(new CompletionItem(liquid.name(), liquid.name(), CompletionKind.CONTENT, "liquid", "Liquid " + liquid.contentName()));
        }
        for(BlockType block : metadata.getAllBlocks()){
            out.add(new CompletionItem(block.name(), block.name(), CompletionKind.CONTENT, "block", "Block " + block.contentName()));
        }
        for(io.github.cardillan.mindcode.logic.mimex.Unit unit : metadata.getAllUnits()){
            out.add(new CompletionItem(unit.name(), unit.name(), CompletionKind.CONTENT, "unit", "Unit " + unit.contentName()));
        }
        for(Team team : metadata.getAllTeams()){
            out.add(new CompletionItem(team.name(), team.name(), CompletionKind.CONTENT, "team", "Team " + team.contentName()));
        }
    }

    private static void completeMlog(MindustryMetadata metadata, String prefix, List<CompletionItem> out){
        for(Opcode opcode : Opcode.values()){
            if(opcode == Opcode.NOOP) continue;
            out.add(new CompletionItem(opcode.toString(), opcode + " ", CompletionKind.KEYWORD, "mlog opcode", opcode.toString()));
        }
        completeBuiltins(metadata, prefix, out);
    }

    private static void completeGeneral(String source, List<String> linkedBlocks, MindustryMetadata metadata,
                                        Target target, String prefix, List<CompletionItem> out){
        // 1. Active processor linked blocks
        if(linkedBlocks != null){
            for(String link : linkedBlocks){
                if(link != null && !link.isBlank()){
                    out.add(new CompletionItem(link, link, CompletionKind.LINK, "linked block", "Linked processor block"));
                }
            }
        }

        // 2. User symbols from AST (fast AST_BUILDER phase, with regex fallback on incomplete code)
        collectUserSymbols(source, target, out);

        // 3. Built-in Mindcode functions, one entry per name (all overloads are available through signatures())
        for(List<CompletionItem> overloads : MindcodeFunctionDocs.forTarget(target).values()){
            out.add(overloads.getFirst());
        }

        // 4. Keywords & Snippets
        for(String kw : KEYWORDS){
            out.add(new CompletionItem(kw, kw, CompletionKind.KEYWORD, "keyword", ""));
        }
        out.add(new CompletionItem("if ... end", "if  then\n    \nend", CompletionKind.SNIPPET, "snippet", "Conditional block"));
        out.add(new CompletionItem("while ... end", "while  do\n    \nend", CompletionKind.SNIPPET, "snippet", "While loop"));
        out.add(new CompletionItem("for ... in ... end", "for  in 0 ... 10 do\n    \nend", CompletionKind.SNIPPET, "snippet", "Range for loop"));
        out.add(new CompletionItem("def ... end", "def name()\n    \nend", CompletionKind.SNIPPET, "snippet", "Function definition"));
        out.add(new CompletionItem("case ... end", "case \n    when  then\n    else\nend", CompletionKind.SNIPPET, "snippet", "Case expression"));
        out.add(new CompletionItem("mlog { ... }", "mlog {\n    \n}", CompletionKind.SNIPPET, "snippet", "Embedded mlog block"));
    }

    private static void collectUserSymbols(String source, Target target, List<CompletionItem> out){
        List<SymbolInfo> symbols = new ArrayList<>();
        Map<String, String> fnDocs = new HashMap<>();

        if(!source.isBlank()){
            ListMessageLogger logger = new ListMessageLogger();
            CompilerProfile profile = CompilerProfile.noOptimizations(false, true).setTarget(target);
            InputFiles files = InputFiles.fromSource(source);
            MindcodeCompiler compiler = new MindcodeCompiler(CompilationPhase.AST_BUILDER, logger, profile, files);
            try{
                compiler.safeCompile();
                AstModule main = compiler.getModule(files.getMainInputFile());
                if(main != null){
                    MindcodeDiagnosticsEngine.collectSymbols(main, symbols);
                    collectDocComments(main, fnDocs);
                }
            }catch(Throwable ignored){
            }finally{
                ContextFactory.clearContexts();
            }
        }

        for(SymbolInfo sym : symbols){
            String insert = sym.kind() == CompletionKind.FUNCTION ? sym.name() + "(" : sym.name();
            String doc = fnDocs.getOrDefault(sym.name(), "Defined on line " + sym.line());
            boolean fn = sym.kind() == CompletionKind.FUNCTION;
            out.add(new CompletionItem(sym.name(), insert, sym.kind(), sym.detail(), doc,
                fn ? sym.name() + sym.detail() : "", fn ? paramsOf(sym.detail()) : List.of()));
        }

        // Regex fallback when AST failed due to incomplete syntax while typing
        Matcher m = DECL_FALLBACK.matcher(source);
        while(m.find()){
            String fnName = m.group(1);
            if(fnName != null){
                String params = m.group(2) == null ? "" : m.group(2).trim();
                out.add(new CompletionItem(fnName, fnName + "(", CompletionKind.FUNCTION, "(" + params + ")", "User function",
                    fnName + "(" + params + ")", paramsOf("(" + params + ")")));
            }else if(m.group(3) != null){
                String varName = m.group(3);
                out.add(new CompletionItem(varName, varName, CompletionKind.VARIABLE, "var", "User symbol"));
            }
        }
    }

    /** Parameters from a display string like {@code (a, b)}; user functions have no per-parameter docs. */
    private static List<ParamInfo> paramsOf(String detail){
        String inner = detail == null ? "" : detail.trim();
        if(inner.startsWith("(")) inner = inner.substring(1);
        if(inner.endsWith(")")) inner = inner.substring(0, inner.length() - 1);
        List<ParamInfo> params = new ArrayList<>();
        for(String p : inner.split(",")){
            if(!p.isBlank()) params.add(new ParamInfo(p.trim(), "", false));
        }
        return params;
    }

    /** All overloads of the function {@code name}: user declarations first, then built-ins of the target. */
    public static List<CompletionItem> signatures(String name, String source, String targetStr){
        List<CompletionItem> result = new ArrayList<>();
        List<CompletionItem> user = new ArrayList<>();
        collectUserSymbols(source == null ? "" : source, resolveTarget(targetStr), user);
        for(CompletionItem item : user){
            if(item.kind() == CompletionKind.FUNCTION && item.label().equals(name)) result.add(item);
        }
        List<CompletionItem> builtin = MindcodeFunctionDocs.forTarget(resolveTarget(targetStr)).get(name);
        if(builtin != null) result.addAll(builtin);
        return result;
    }

    private static void collectDocComments(AstMindcodeNode node, Map<String, String> docs){
        if(node instanceof AstFunctionDeclaration fn && fn.getDocComment() != null){
            docs.put(fn.getName(), fn.getDocComment().getComment());
        }
        for(AstMindcodeNode child : node.getChildren()){
            collectDocComments(child, docs);
        }
    }

    private static List<CompletionItem> rankAndDeduplicate(List<CompletionItem> items, String prefix){
        String lowerPrefix = prefix.toLowerCase(Locale.ROOT);
        Map<String, CompletionItem> dedup = new LinkedHashMap<>();

        for(CompletionItem item : items){
            if(!lowerPrefix.isEmpty()){
                String lowerLabel = item.label().toLowerCase(Locale.ROOT);
                if(!lowerLabel.contains(lowerPrefix)) continue;
            }
            String key = item.kind() + ":" + item.label();
            dedup.putIfAbsent(key, item);
        }

        List<CompletionItem> sorted = new ArrayList<>(dedup.values());
        sorted.sort((a, b) -> {
            int sa = score(a, prefix, lowerPrefix);
            int sb = score(b, prefix, lowerPrefix);
            if(sa != sb) return Integer.compare(sa, sb);
            int ka = kindPriority(a.kind());
            int kb = kindPriority(b.kind());
            if(ka != kb) return Integer.compare(ka, kb);
            return a.label().compareToIgnoreCase(b.label());
        });

        return sorted.size() > 60 ? sorted.subList(0, 60) : sorted;
    }

    private static int score(CompletionItem item, String prefix, String lowerPrefix){
        if(prefix.isEmpty()) return 2;
        if(item.label().startsWith(prefix)) return 0;
        if(item.label().toLowerCase(Locale.ROOT).startsWith(lowerPrefix)) return 1;
        return 2;
    }

    private static int kindPriority(CompletionKind kind){
        return switch(kind){
            case LINK -> 0;
            case VARIABLE, PARAMETER -> 1;
            case FUNCTION -> 2;
            case PROPERTY, BUILTIN -> 3;
            case CONTENT -> 4;
            case DIRECTIVE -> 5;
            case KEYWORD -> 6;
            case SNIPPET -> 7;
        };
    }
}
