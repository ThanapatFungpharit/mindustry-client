package mindustry.client.mindcode;


import java.util.*;

/**
 * Headless text buffer, cursor/selection, undo/redo, auto-indentation, and bracket/block matcher
 * for {@link mindustry.client.mindcode.ui.MindcodeCodeEditor}.
 */
public class MindcodeBuffer{
    private static final int MAX_UNDO = 200;
    private static final Set<String> INDENT_OPENERS = Set.of(
        "then", "do", "else", "begin", "loop", "case"
    );
    private static final Set<String> BLOCK_START_KEYWORDS = Set.of(
        "if", "while", "for", "loop", "case", "def", "void", "begin"
    );

    public record BracketMatch(int openStart, int openEnd, int closeStart, int closeEnd, boolean matched){
    }

    private record EditSnapshot(String text, int cursor, int selectionAnchor){
    }

    private String text = "";
    private int cursor = 0;
    private int selectionAnchor = 0;
    private int tabSize = 4;

    private final List<int[]> lineRanges = new ArrayList<>();
    private final Deque<EditSnapshot> undoStack = new ArrayDeque<>();
    private final Deque<EditSnapshot> redoStack = new ArrayDeque<>();

    public MindcodeBuffer(){
        recomputeLines();
    }

    public MindcodeBuffer(String initialText){
        setText(initialText, false);
    }

    public int getTabSize(){
        return tabSize;
    }

    public void setTabSize(int tabSize){
        this.tabSize = Math.max(1, Math.min(8, tabSize));
    }

    public String getText(){
        return text;
    }

    public int length(){
        return text.length();
    }

    public void setText(String newText, boolean recordUndo){
        String normalized = normalizeNewlines(newText);
        if(normalized.equals(text)) return;
        if(recordUndo){
            pushUndo();
        }else{
            undoStack.clear();
            redoStack.clear();
        }
        text = normalized;
        cursor = Math.min(cursor, text.length());
        selectionAnchor = cursor;
        recomputeLines();
    }

    public int getCursor(){
        return cursor;
    }

    public int getSelectionAnchor(){
        return selectionAnchor;
    }

    public boolean hasSelection(){
        return cursor != selectionAnchor;
    }

    public int getSelectionStart(){
        return Math.min(cursor, selectionAnchor);
    }

    public int getSelectionEnd(){
        return Math.max(cursor, selectionAnchor);
    }

    public String getSelectedText(){
        if(!hasSelection()) return "";
        return text.substring(getSelectionStart(), getSelectionEnd());
    }

    public void setCursor(int pos, boolean keepSelection){
        int clamped = clampOffset(pos);
        cursor = clamped;
        if(!keepSelection){
            selectionAnchor = clamped;
        }
    }

    public void selectAll(){
        selectionAnchor = 0;
        cursor = text.length();
    }

    public void clearSelection(){
        selectionAnchor = cursor;
    }

    public int getLineCount(){
        return lineRanges.size();
    }

    public int getLineStartOffset(int line){
        int l = Math.max(0, Math.min(line, lineRanges.size() - 1));
        return lineRanges.get(l)[0];
    }

    public int getLineEndOffset(int line){
        int l = Math.max(0, Math.min(line, lineRanges.size() - 1));
        return lineRanges.get(l)[1];
    }

    public String getLineText(int line){
        int[] r = lineRanges.get(Math.max(0, Math.min(line, lineRanges.size() - 1)));
        return text.substring(r[0], r[1]);
    }

    /** Returns 0-based {line, column} for the given character offset. */
    public int[] offsetToLineCol(int offset){
        int pos = clampOffset(offset);
        int lo = 0, hi = lineRanges.size() - 1;
        while(lo <= hi){
            int mid = (lo + hi) >>> 1;
            int[] r = lineRanges.get(mid);
            if(pos < r[0]){
                hi = mid - 1;
            }else if(pos > r[1]){
                lo = mid + 1;
            }else{
                return new int[]{mid, pos - r[0]};
            }
        }
        int last = Math.max(0, lineRanges.size() - 1);
        return new int[]{last, pos - lineRanges.get(last)[0]};
    }

    /** Converts 0-based line and column into a clamped character offset. */
    public int lineColToOffset(int line, int col){
        int l = Math.max(0, Math.min(line, lineRanges.size() - 1));
        int[] r = lineRanges.get(l);
        return Math.max(r[0], Math.min(r[1], r[0] + Math.max(0, col)));
    }

    /** Converts 1-based line and 1-based column (as used by Diagnostics) into a clamped offset. */
    public int oneBasedToOffset(int line1, int col1){
        return lineColToOffset(line1 - 1, col1 - 1);
    }

    public int getCursorLine(){
        return offsetToLineCol(cursor)[0];
    }

    public int getCursorColumn(){
        return offsetToLineCol(cursor)[1];
    }

    public boolean canUndo(){
        return !undoStack.isEmpty();
    }

    public boolean canRedo(){
        return !redoStack.isEmpty();
    }

    public boolean undo(){
        if(undoStack.isEmpty()) return false;
        redoStack.push(new EditSnapshot(text, cursor, selectionAnchor));
        EditSnapshot snap = undoStack.pop();
        text = snap.text;
        cursor = clampOffset(snap.cursor);
        selectionAnchor = clampOffset(snap.selectionAnchor);
        recomputeLines();
        return true;
    }

    public boolean redo(){
        if(redoStack.isEmpty()) return false;
        undoStack.push(new EditSnapshot(text, cursor, selectionAnchor));
        EditSnapshot snap = redoStack.pop();
        text = snap.text;
        cursor = clampOffset(snap.cursor);
        selectionAnchor = clampOffset(snap.selectionAnchor);
        recomputeLines();
        return true;
    }

    public void replaceRange(int start, int end, String replacement){
        int s = clampOffset(Math.min(start, end));
        int e = clampOffset(Math.max(start, end));
        String norm = normalizeNewlines(replacement);
        pushUndo();
        text = text.substring(0, s) + norm + text.substring(e);
        cursor = s + norm.length();
        selectionAnchor = cursor;
        recomputeLines();
    }

    public void insertText(String inserted){
        String norm = normalizeNewlines(inserted);
        int s = hasSelection() ? getSelectionStart() : cursor;
        int e = hasSelection() ? getSelectionEnd() : cursor;
        replaceRange(s, e, norm);
    }

    /** Inserts character with smart pair closing/over-typing for brackets and quotes. */
    public void typeChar(char ch){
        if(!hasSelection() && (ch == ')' || ch == ']' || ch == '}' || ch == '"')){
            if(cursor < text.length() && text.charAt(cursor) == ch){
                setCursor(cursor + 1, false);
                return;
            }
        }
        if(hasSelection() && (ch == '(' || ch == '[' || ch == '{' || ch == '"')){
            char close = matchingClose(ch);
            String selected = getSelectedText();
            int s = getSelectionStart();
            int e = getSelectionEnd();
            pushUndo();
            text = text.substring(0, s) + ch + selected + close + text.substring(e);
            selectionAnchor = s + 1;
            cursor = s + 1 + selected.length();
            recomputeLines();
            return;
        }
        if(!hasSelection() && (ch == '(' || ch == '[' || ch == '{' || ch == '"')){
            boolean nextIsDelimiter = cursor >= text.length() || Character.isWhitespace(text.charAt(cursor))
                || text.charAt(cursor) == ')' || text.charAt(cursor) == ']' || text.charAt(cursor) == '}'
                || text.charAt(cursor) == ',' || text.charAt(cursor) == ';';
            if(nextIsDelimiter && (ch != '"' || cursor == 0 || !Character.isLetterOrDigit(text.charAt(cursor - 1)))){
                char close = matchingClose(ch);
                pushUndo();
                text = text.substring(0, cursor) + ch + close + text.substring(cursor);
                cursor += 1;
                selectionAnchor = cursor;
                recomputeLines();
                return;
            }
        }
        insertText(String.valueOf(ch));
    }

    public void backspace(){
        if(hasSelection()){
            replaceRange(getSelectionStart(), getSelectionEnd(), "");
            return;
        }
        if(cursor == 0) return;
        // Remove matching auto-closed empty pair
        if(cursor < text.length()){
            char prev = text.charAt(cursor - 1);
            char next = text.charAt(cursor);
            if((prev == '(' && next == ')') || (prev == '[' && next == ']')
                || (prev == '{' && next == '}') || (prev == '"' && next == '"')){
                replaceRange(cursor - 1, cursor + 1, "");
                return;
            }
        }
        // Smart unindent if cursor is only preceded by spaces on this line
        int[] lc = offsetToLineCol(cursor);
        String line = getLineText(lc[0]);
        if(lc[1] > 0 && lc[1] <= line.length() && isAllSpaces(line, 0, lc[1])){
            int removeCount = lc[1] % tabSize == 0 ? tabSize : lc[1] % tabSize;
            replaceRange(cursor - removeCount, cursor, "");
            return;
        }
        replaceRange(cursor - 1, cursor, "");
    }

    public void deleteForward(){
        if(hasSelection()){
            replaceRange(getSelectionStart(), getSelectionEnd(), "");
            return;
        }
        if(cursor >= text.length()) return;
        replaceRange(cursor, cursor + 1, "");
    }

    public void insertNewlineWithAutoIndent(){
        if(hasSelection()){
            replaceRange(getSelectionStart(), getSelectionEnd(), "");
        }
        int lineIdx = getCursorLine();
        int lineStart = getLineStartOffset(lineIdx);
        String line = getLineText(lineIdx);
        String beforeCursor = text.substring(lineStart, cursor);

        StringBuilder indent = new StringBuilder();
        for(int i = 0; i < beforeCursor.length(); i++){
            char c = beforeCursor.charAt(i);
            if(c == ' ' || c == '\t') indent.append(c);
            else break;
        }

        String trimmedBefore = beforeCursor.trim();
        boolean opensBlock = shouldIncreaseIndent(trimmedBefore);

        // If cursor sits between '{' and '}', expand into indented block
        if(cursor < text.length() && beforeCursor.endsWith("{") && text.charAt(cursor) == '}'){
            String innerIndent = indent + " ".repeat(tabSize);
            String insertion = "\n" + innerIndent + "\n" + indent;
            pushUndo();
            text = text.substring(0, cursor) + insertion + text.substring(cursor);
            cursor = cursor + 1 + innerIndent.length();
            selectionAnchor = cursor;
            recomputeLines();
            return;
        }

        if(opensBlock){
            indent.append(" ".repeat(tabSize));
        }

        // Handle auto-dedent if current line is just "end" / "else" / "elsif" / "when"
        insertText("\n" + indent);
    }

    public void indent(boolean unindent){
        String spaces = " ".repeat(tabSize);
        if(!hasSelection() && !unindent){
            insertText(spaces);
            return;
        }
        int startLine = offsetToLineCol(getSelectionStart())[0];
        int endOffset = getSelectionEnd();
        int[] endLc = offsetToLineCol(endOffset);
        int endLine = (hasSelection() && endLc[1] == 0 && endLc[0] > startLine) ? endLc[0] - 1 : endLc[0];

        pushUndo();
        StringBuilder sb = new StringBuilder();
        int firstStart = getLineStartOffset(startLine);
        int lastEnd = getLineEndOffset(endLine);

        int deltaFirst = 0;
        int totalDelta = 0;
        for(int l = startLine; l <= endLine; l++){
            String line = getLineText(l);
            if(unindent){
                int remove = 0;
                while(remove < tabSize && remove < line.length() && line.charAt(remove) == ' '){
                    remove++;
                }
                if(remove == 0 && !line.isEmpty() && line.charAt(0) == '\t'){
                    remove = 1;
                }
                if(l == startLine) deltaFirst = -remove;
                totalDelta -= remove;
                sb.append(line, remove, line.length());
            }else{
                if(l == startLine) deltaFirst = tabSize;
                totalDelta += tabSize;
                sb.append(spaces).append(line);
            }
            if(l < endLine) sb.append('\n');
        }

        boolean hadSel = hasSelection();
        int oldStart = getSelectionStart();
        int oldEnd = getSelectionEnd();
        text = text.substring(0, firstStart) + sb + text.substring(lastEnd);
        recomputeLines();
        if(hadSel){
            selectionAnchor = Math.max(firstStart, oldStart + deltaFirst);
            cursor = Math.max(firstStart, oldEnd + totalDelta);
        }else{
            cursor = Math.max(firstStart, cursor + deltaFirst);
            selectionAnchor = cursor;
        }
    }

    public void moveLineUpDown(int deltaLines, boolean keepSelection){
        int[] lc = offsetToLineCol(cursor);
        int targetLine = Math.max(0, Math.min(getLineCount() - 1, lc[0] + deltaLines));
        setCursor(lineColToOffset(targetLine, lc[1]), keepSelection);
    }

    public void moveWord(boolean forward, boolean keepSelection){
        int pos = cursor;
        int len = text.length();
        if(forward){
            while(pos < len && !isWordChar(text.charAt(pos))) pos++;
            while(pos < len && isWordChar(text.charAt(pos))) pos++;
        }else{
            while(pos > 0 && !isWordChar(text.charAt(pos - 1))) pos--;
            while(pos > 0 && isWordChar(text.charAt(pos - 1))) pos--;
        }
        setCursor(pos, keepSelection);
    }

    public void selectWordAt(int offset){
        int pos = clampOffset(offset);
        if(pos >= text.length() && pos > 0) pos--;
        if(text.isEmpty() || !isWordChar(text.charAt(pos))){
            setCursor(pos, false);
            return;
        }
        int start = pos;
        while(start > 0 && isWordChar(text.charAt(start - 1))) start--;
        int end = pos + 1;
        while(end < text.length() && isWordChar(text.charAt(end))) end++;
        selectionAnchor = start;
        cursor = end;
    }

    /**
     * Finds a matching bracket pair '()', '[]', '{}' or Mindcode block keyword ('if'/'while'/'for'/'def'/... <-> 'end')
     * at or immediately before the cursor.
     */
    public BracketMatch findMatchingDelimiter(int pos){
        if(text.isEmpty()) return null;
        int check = -1;
        if(pos < text.length() && isBracketChar(text.charAt(pos))){
            check = pos;
        }else if(pos > 0 && isBracketChar(text.charAt(pos - 1))){
            check = pos - 1;
        }

        if(check >= 0){
            char ch = text.charAt(check);
            boolean forward = ch == '(' || ch == '[' || ch == '{';
            char target = forward ? matchingClose(ch) : matchingOpen(ch);
            int depth = 0;
            int i = check;
            while(i >= 0 && i < text.length()){
                char c = text.charAt(i);
                if(c == ch) depth++;
                else if(c == target){
                    depth--;
                    if(depth == 0){
                        int open = Math.min(check, i);
                        int close = Math.max(check, i);
                        return new BracketMatch(open, open + 1, close, close + 1, true);
                    }
                }
                i += forward ? 1 : -1;
            }
            return new BracketMatch(check, check + 1, -1, -1, false);
        }

        // Try block keyword match ('if'/'while'/'for'/'loop'/'case'/'def'/'void'/'begin' <-> 'end')
        int wordPos = pos < text.length() && isWordChar(text.charAt(pos)) ? pos
            : (pos > 0 && isWordChar(text.charAt(pos - 1)) ? pos - 1 : -1);
        if(wordPos < 0) return null;

        int ws = wordPos, we = wordPos + 1;
        while(ws > 0 && isWordChar(text.charAt(ws - 1))) ws--;
        while(we < text.length() && isWordChar(text.charAt(we))) we++;
        String word = text.substring(ws, we);

        if(BLOCK_START_KEYWORDS.contains(word) || "end".equals(word)){
            return matchBlockKeyword(ws, we, word);
        }
        return null;
    }

    private BracketMatch matchBlockKeyword(int ws, int we, String word){
        // Simple token scan skipping string literals and line/block comments
        List<int[]> words = scanBlockWords();
        int idx = -1;
        for(int i = 0; i < words.size(); i++){
            if(words.get(i)[0] == ws && words.get(i)[1] == we){
                idx = i;
                break;
            }
        }
        if(idx < 0) return null;

        if("end".equals(word)){
            int depth = 1;
            for(int i = idx - 1; i >= 0; i--){
                int[] w = words.get(i);
                String s = text.substring(w[0], w[1]);
                if("end".equals(s)) depth++;
                else if(BLOCK_START_KEYWORDS.contains(s)){
                    depth--;
                    if(depth == 0){
                        return new BracketMatch(w[0], w[1], ws, we, true);
                    }
                }
            }
            return new BracketMatch(-1, -1, ws, we, false);
        }else{
            int depth = 1;
            for(int i = idx + 1; i < words.size(); i++){
                int[] w = words.get(i);
                String s = text.substring(w[0], w[1]);
                if(BLOCK_START_KEYWORDS.contains(s)) depth++;
                else if("end".equals(s)){
                    depth--;
                    if(depth == 0){
                        return new BracketMatch(ws, we, w[0], w[1], true);
                    }
                }
            }
            return new BracketMatch(ws, we, -1, -1, false);
        }
    }

    private List<int[]> scanBlockWords(){
        List<int[]> list = new ArrayList<>();
        int n = text.length();
        int i = 0;
        while(i < n){
            char c = text.charAt(i);
            if(c == '"'){
                i++;
                while(i < n){
                    if(text.charAt(i) == '\\') i += 2;
                    else if(text.charAt(i) == '"'){ i++; break; }
                    else i++;
                }
            }else if(c == '/' && i + 1 < n && text.charAt(i + 1) == '/'){
                while(i < n && text.charAt(i) != '\n') i++;
            }else if(c == '/' && i + 1 < n && text.charAt(i + 1) == '*'){
                int end = text.indexOf("*/", i + 2);
                i = end < 0 ? n : end + 2;
            }else if(isWordChar(c)){
                int s = i;
                while(i < n && isWordChar(text.charAt(i))) i++;
                String w = text.substring(s, i);
                if(BLOCK_START_KEYWORDS.contains(w) || "end".equals(w)){
                    list.add(new int[]{s, i});
                }
            }else{
                i++;
            }
        }
        return list;
    }

    private static boolean shouldIncreaseIndent(String trimmedBefore){
        if(trimmedBefore.isEmpty()) return false;
        if(trimmedBefore.endsWith("{")) return true;
        // Strip trailing line comment if any
        int comment = trimmedBefore.indexOf("//");
        if(comment >= 0) trimmedBefore = trimmedBefore.substring(0, comment).trim();
        if(trimmedBefore.isEmpty()) return false;

        // Check last word or function declaration header (`def foo(...)` / `void foo(...)`)
        String[] parts = trimmedBefore.split("\\s+");
        String last = parts[parts.length - 1];
        if(INDENT_OPENERS.contains(last)) return true;
        if(trimmedBefore.matches("(?:(?:inline|noinline|export|private|public)\\s+)*(?:def|void)\\s+[a-zA-Z_][a-zA-Z0-9_]*\\s*\\([^)]*\\)")) return true;
        if(trimmedBefore.matches("(?:when\\s+.+|else|elsif\\s+.+|elseif\\s+.+|elif\\s+.+)")) return true;
        return false;
    }

    private void pushUndo(){
        undoStack.push(new EditSnapshot(text, cursor, selectionAnchor));
        while(undoStack.size() > MAX_UNDO){
            undoStack.removeLast();
        }
        redoStack.clear();
    }

    private void recomputeLines(){
        lineRanges.clear();
        int start = 0;
        for(int i = 0; i < text.length(); i++){
            if(text.charAt(i) == '\n'){
                lineRanges.add(new int[]{start, i});
                start = i + 1;
            }
        }
        lineRanges.add(new int[]{start, text.length()});
    }

    private int clampOffset(int pos){
        return Math.max(0, Math.min(pos, text.length()));
    }

    private static String normalizeNewlines(String s){
        if(s == null) return "";
        return s.replace("\r\n", "\n").replace('\r', '\n');
    }

    private static boolean isAllSpaces(String s, int from, int to){
        for(int i = from; i < to; i++){
            if(s.charAt(i) != ' ') return false;
        }
        return true;
    }

    private static boolean isWordChar(char c){
        return Character.isLetterOrDigit(c) || c == '_';
    }

    private static boolean isBracketChar(char c){
        return c == '(' || c == ')' || c == '[' || c == ']' || c == '{' || c == '}';
    }

    private static char matchingClose(char open){
        return switch(open){
            case '(' -> ')';
            case '[' -> ']';
            case '{' -> '}';
            case '"' -> '"';
            default -> open;
        };
    }

    private static char matchingOpen(char close){
        return switch(close){
            case ')' -> '(';
            case ']' -> '[';
            case '}' -> '{';
            default -> close;
        };
    }
}
