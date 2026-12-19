package mindustry.client.mindcode;

import arc.util.*;

import java.util.*;

/** Finds the function call the cursor is inside of, for signature help. Pure text analysis, no UI. */
public final class CallContext{
    /** @param name function name; @param argIndex zero based index of the argument the cursor is in */
    public record Call(String name, int argIndex){
    }

    private record Frame(char open, @Nullable String name, int[] commas){
    }

    private CallContext(){
    }

    /**
     * Scans {@code text} from the start up to {@code cursor}, skipping strings and comments, and returns the innermost
     * unclosed {@code name(...)} call. Plain grouping parentheses, brackets and braces inside the call are skipped over.
     */
    public static @Nullable Call find(String text, int cursor){
        cursor = Math.max(0, Math.min(cursor, text.length()));
        Deque<Frame> stack = new ArrayDeque<>();

        for(int i = 0; i < cursor; i++){
            char c = text.charAt(i);

            if(c == '"'){ // string literal; unterminated strings end at the line break
                i++;
                while(i < cursor && text.charAt(i) != '"' && text.charAt(i) != '\n'){
                    if(text.charAt(i) == '\\') i++;
                    i++;
                }
            }else if(c == '/' && i + 1 < text.length() && text.charAt(i + 1) == '/'){
                while(i < cursor && text.charAt(i) != '\n') i++;
            }else if(c == '/' && i + 1 < text.length() && text.charAt(i + 1) == '*'){
                int end = text.indexOf("*/", i + 2);
                if(end < 0 || end + 2 > cursor) return null; // cursor inside a comment
                i = end + 1;
            }else if(c == '(' || c == '[' || c == '{'){
                stack.push(new Frame(c, c == '(' ? nameBefore(text, i) : null, new int[1]));
            }else if(c == ')' || c == ']' || c == '}'){
                if(!stack.isEmpty()) stack.pop();
            }else if(c == ',' && !stack.isEmpty()){
                stack.peek().commas[0]++;
            }
        }

        for(Frame frame : stack){ // iterates innermost first
            if(frame.open == '(' && frame.name != null) return new Call(frame.name, frame.commas[0]);
        }
        return null;
    }

    private static @Nullable String nameBefore(String text, int parenIndex){
        int end = parenIndex;
        int start = end;
        while(start > 0 && isIdentifierChar(text.charAt(start - 1))) start--;
        if(start == end) return null;
        String name = text.substring(start, end);
        if(Character.isDigit(name.charAt(0))) return null;
        return name;
    }

    private static boolean isIdentifierChar(char c){
        return Character.isLetterOrDigit(c) || c == '_';
    }
}
