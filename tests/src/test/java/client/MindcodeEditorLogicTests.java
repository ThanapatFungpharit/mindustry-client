package client;

import mindustry.client.mindcode.*;
import mindustry.client.mindcode.MindcodeBuffer.*;
import org.junit.jupiter.api.*;

import static org.junit.jupiter.api.Assertions.*;

public class MindcodeEditorLogicTests{
    @Test
    void undoRedoAndSelectionWork(){
        MindcodeBuffer buf = new MindcodeBuffer("hello world");
        buf.selectWordAt(1);
        assertEquals("hello", buf.getSelectedText());

        buf.insertText("hi");
        assertEquals("hi world", buf.getText());
        assertTrue(buf.canUndo());

        assertTrue(buf.undo());
        assertEquals("hello world", buf.getText());
        assertTrue(buf.redo());
        assertEquals("hi world", buf.getText());
    }

    @Test
    void autoIndentAndTabIndentWork(){
        MindcodeBuffer buf = new MindcodeBuffer("if x > 0 then");
        buf.setCursor(buf.length(), false);
        buf.insertNewlineWithAutoIndent();
        assertEquals("if x > 0 then\n    ", buf.getText());

        buf.insertText("print(x);");
        buf.selectAll();
        buf.indent(false);
        assertEquals("    if x > 0 then\n        print(x);", buf.getText());

        buf.indent(true);
        assertEquals("if x > 0 then\n    print(x);", buf.getText());
    }

    @Test
    void bracketAndBlockKeywordMatchingWork(){
        MindcodeBuffer buf = new MindcodeBuffer("if (a + b) then\n    print(a);\nend");
        BracketMatch paren = buf.findMatchingDelimiter(3);
        assertNotNull(paren);
        assertTrue(paren.matched());
        assertEquals(3, paren.openStart());
        assertEquals(9, paren.closeStart());

        BracketMatch block = buf.findMatchingDelimiter(0);
        assertNotNull(block);
        assertTrue(block.matched());
        assertEquals(0, block.openStart());
        assertEquals("if", buf.getText().substring(block.openStart(), block.openEnd()));
        assertEquals("end", buf.getText().substring(block.closeStart(), block.closeEnd()));
    }

    @Test
    void lineColumnConversionsAreConsistent(){
        MindcodeBuffer buf = new MindcodeBuffer("abc\ndefg\nhi");
        assertEquals(3, buf.getLineCount());
        assertArrayEquals(new int[]{1, 2}, buf.offsetToLineCol(6));
        assertEquals(6, buf.lineColToOffset(1, 2));
        assertEquals(6, buf.oneBasedToOffset(2, 3));
    }
}
