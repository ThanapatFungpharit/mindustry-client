package client;

import mindustry.client.mindcode.*;
import mindustry.client.mindcode.CallContext.*;
import org.junit.jupiter.api.*;

import static org.junit.jupiter.api.Assertions.*;

public class MindcodeCallContextTests{
    private static Call at(String text){
        return CallContext.find(text, text.length());
    }

    @Test
    void findsCallAndArgumentIndex(){
        assertEquals(new Call("approach", 0), at("approach("));
        assertEquals(new Call("approach", 1), at("approach(x, "));
        assertEquals(new Call("approach", 2), at("unit.approach(x, y, ra"));
        assertNull(at("approach(x, y, 3) + "));
        assertNull(at("x = "));
    }

    @Test
    void nestedCallsAndGroupingParens(){
        assertEquals(new Call("max", 0), at("print(max("));
        assertEquals(new Call("print", 1), at("print(max(1, 2), "));
        assertEquals(new Call("f", 1), at("f((1 + 2), (3 "));
        assertEquals(new Call("f", 2), at("f(g(1), [1, 2, 3], {a, b}"));
        assertEquals(new Call("f", 1), at("f({a, b}, "));
    }

    @Test
    void ignoresStringsAndComments(){
        assertEquals(new Call("print", 0), at("print(\"a, b) (\" + x"));
        assertEquals(new Call("print", 1), at("print(\"a\\\"b,\", "));
        assertEquals(new Call("f", 0), at("f(// comment, ) ,\n"));
        assertEquals(new Call("f", 1), at("f(/* a, b */ 1, "));
        assertNull(at("f(/* still open, "));
    }

    @Test
    void cursorInTheMiddle(){
        String text = "move(10, 20)";
        assertEquals(new Call("move", 0), CallContext.find(text, 6));
        assertEquals(new Call("move", 1), CallContext.find(text, 10));
        assertNull(CallContext.find(text, text.length()));
    }
}
