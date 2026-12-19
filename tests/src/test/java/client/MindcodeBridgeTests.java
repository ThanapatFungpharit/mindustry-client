package client;

import mindustry.client.mindcode.spi.*;
import mindustry.client.mindcode.spi.MindcodeModels.*;
import mindustry.logic.*;
import org.junit.jupiter.api.*;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

public class MindcodeBridgeTests{
    @Test
    void serviceLoaderFindsBackend(){
        MindcodeBackend backend = MindcodeServiceRegistry.get();
        assertNotNull(backend, "MindcodeBackend should be discovered via ServiceLoader");
        assertTrue(backend.isAvailable());
        assertNotNull(backend.getCompilerVersion());
        assertFalse(backend.getCompilerVersion().isBlank());
        assertFalse(backend.getSupportedTargets().isEmpty());
    }

    @Test
    void compilesAndEmulatesValidMindcode(){
        MindcodeBackend backend = MindcodeServiceRegistry.get();
        assertNotNull(backend);

        String src = """
            require math;
            x = sin(90);
            print("val=", floor(x + 0.5));
            printflush(message1);
            """;

        CompileResult res = backend.compile(new CompileRequest(src, "8.2m", true, OptimizationPreset.AGGRESSIVE, List.of("message1")));
        assertTrue(res.success(), "Expected compilation to succeed, diagnostics: " + res.diagnostics());
        assertFalse(res.mlog().isBlank(), "Expected generated mlog");
        assertTrue(res.instructionCount() > 0);
        assertTrue(res.emulatorOutput().contains("val=1"), "Expected emulator output 'val=1', got: " + res.emulatorOutput());

        // Verify generated mlog parses cleanly in Mindustry's LAssembler
        var statements = LAssembler.read(res.mlog(), false);
        assertNotNull(statements);
        assertFalse(statements.isEmpty());
    }

    @Test
    void reportsDiagnosticsWithPositionsOnErrors(){
        MindcodeBackend backend = MindcodeServiceRegistry.get();
        assertNotNull(backend);

        String badSrc = """
            x = 1;
            if x > 0 then
                print(x)
            // missing 'end'
            """;

        AnalysisResult analysis = backend.analyze(new AnalysisRequest(badSrc, "8.2m", List.of()));
        assertFalse(analysis.diagnostics().isEmpty(), "Expected diagnostics for unclosed if-block");
        assertTrue(analysis.diagnostics().stream().anyMatch(d -> d.severity() == Severity.ERROR));
    }

    @Test
    void tokenizesKeywordsCommentsStringsAndMlogBlocks(){
        MindcodeBackend backend = MindcodeServiceRegistry.get();
        assertNotNull(backend);

        String src = """
            // comment
            #set target = 8.2m;
            if @copper > 0 then
                print("ok");
            end;
            mlog {
                set a 1
            }
            """;

        List<HighlightSpan> spans = backend.tokenize(src);
        assertFalse(spans.isEmpty());
        assertTrue(spans.stream().anyMatch(s -> s.category() == TokenCategory.COMMENT));
        assertTrue(spans.stream().anyMatch(s -> s.category() == TokenCategory.DIRECTIVE));
        assertTrue(spans.stream().anyMatch(s -> s.category() == TokenCategory.CONTROL_KEYWORD));
        assertTrue(spans.stream().anyMatch(s -> s.category() == TokenCategory.BUILTIN));
        assertTrue(spans.stream().anyMatch(s -> s.category() == TokenCategory.STRING));
        assertTrue(spans.stream().anyMatch(s -> s.category() == TokenCategory.FUNCTION));

        // Verify spans are ordered and within bounds
        int prevEnd = 0;
        for(HighlightSpan span : spans){
            assertTrue(span.startOffset() >= prevEnd, "Overlapping or out-of-order span");
            assertTrue(span.endOffset() > span.startOffset());
            assertTrue(span.endOffset() <= src.length());
            prevEnd = span.endOffset();
        }
    }

    @Test
    void providesContextualCompletions(){
        MindcodeBackend backend = MindcodeServiceRegistry.get();
        assertNotNull(backend);

        // Builtin '@' completion
        String atSrc = "x = @cop";
        List<CompletionItem> atItems = backend.complete(new CompletionRequest(atSrc, atSrc.length(), 1, atSrc.length() + 1, "8.2m", List.of()));
        assertTrue(atItems.stream().anyMatch(i -> i.label().equals("@copper")), "Expected @copper completion");

        // Property '.' completion
        String dotSrc = "unit.tot";
        List<CompletionItem> dotItems = backend.complete(new CompletionRequest(dotSrc, dotSrc.length(), 1, dotSrc.length() + 1, "8.2m", List.of()));
        assertTrue(dotItems.stream().anyMatch(i -> i.label().equals("totalItems")), "Expected totalItems property completion");

        // Linked block + user function completion
        String fnSrc = "def myHelper(a)\n    return a + 1;\nend;\nmy";
        List<CompletionItem> fnItems = backend.complete(new CompletionRequest(fnSrc, fnSrc.length(), 4, 3, "8.2m", List.of("switch1")));
        assertTrue(fnItems.stream().anyMatch(i -> i.label().equals("myHelper")), "Expected user function completion");

        String linkSrc = "swi";
        List<CompletionItem> linkItems = backend.complete(new CompletionRequest(linkSrc, linkSrc.length(), 1, 4, "8.2m", List.of("switch1")));
        assertTrue(linkItems.stream().anyMatch(i -> i.label().equals("switch1") && i.kind() == CompletionKind.LINK));
    }

    @Test
    void decompilesMlogToMindcode(){
        MindcodeBackend backend = MindcodeServiceRegistry.get();
        assertNotNull(backend);

        DecompileResult res = backend.decompile("set x 10\nprint x\nprintflush message1\n", false);
        assertTrue(res.success());
        assertTrue(res.mindcode().contains("print"));
    }

    @Test
    void builtinFunctionsHaveReadableDocs(){
        MindcodeBackend backend = MindcodeServiceRegistry.get();
        assertNotNull(backend);

        var radar = backend.signatures("radar", "", "8.2m");
        assertEquals(2, radar.size(), "radar has the turret.radar and radar(..., turret, ...) forms");
        CompletionItem r = radar.getFirst();
        assertFalse(r.documentation().isBlank());
        assertTrue(r.signature().contains("filter1"), r.signature());
        assertFalse(r.signature().contains("attr1"), r.signature());
        assertTrue(r.params().stream().anyMatch(p -> p.name().equals("filter1") && p.description().contains(":enemy")),
            "keyword options are listed in the parameter description: " + r.params());

        CompletionItem pack = backend.signatures("packcolor", "", "8.2m").getFirst();
        assertTrue(pack.params().stream().anyMatch(p -> p.name().equals("a") && p.description().toLowerCase().contains("alpha")));

        CompletionItem approach = backend.signatures("approach", "", "8.2m").getFirst();
        assertEquals("approach(x, y, radius)", approach.signature());
        assertFalse(approach.params().get(2).description().isBlank());

        // every built-in function at least has a summary and a signature
        for(CompletionItem item : backend.complete(new CompletionRequest("", 0, 1, 1, "8.2m", List.of()))){
            if(item.kind() == CompletionKind.FUNCTION){
                assertFalse(item.documentation().isBlank(), "no documentation for " + item.label());
                assertFalse(item.signature().isBlank(), "no signature for " + item.label());
            }
        }
    }

    @Test
    void userFunctionsKeepDocComments(){
        MindcodeBackend backend = MindcodeServiceRegistry.get();
        String src = "/** Doubles a value. */\ndef twice(value)\n    return value * 2;\nend;\n";
        var sigs = backend.signatures("twice", src, "8.2m");
        assertFalse(sigs.isEmpty());
        assertEquals("value", sigs.getFirst().params().getFirst().name());
    }
}
