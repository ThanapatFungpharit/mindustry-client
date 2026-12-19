package mindustry.client.mindcode.bridge;

import io.github.cardillan.mindcode.compiler.antlr.MindcodeLexer;
import mindustry.client.mindcode.spi.MindcodeModels.HighlightSpan;
import mindustry.client.mindcode.spi.MindcodeModels.TokenCategory;
import org.antlr.v4.runtime.CharStreams;
import org.antlr.v4.runtime.Token;

import java.util.*;

/**
 * Tokenizes Mindcode source (including embedded mlog blocks, directives, and formattable strings)
 * into non-overlapping {@link HighlightSpan}s using {@link MindcodeLexer}.
 */
public final class MindcodeTokenizer{
    private static final Set<Integer> CONTROL_KEYWORDS = Set.of(
        MindcodeLexer.BEGIN, MindcodeLexer.BREAK, MindcodeLexer.CASE, MindcodeLexer.CONTINUE,
        MindcodeLexer.DO, MindcodeLexer.ELIF, MindcodeLexer.ELSE, MindcodeLexer.ELSEIF,
        MindcodeLexer.ELSIF, MindcodeLexer.END, MindcodeLexer.FOR, MindcodeLexer.IF,
        MindcodeLexer.IN, MindcodeLexer.LOOP, MindcodeLexer.RETURN, MindcodeLexer.THEN,
        MindcodeLexer.WHEN, MindcodeLexer.WHILE
    );

    private static final Set<Integer> DECLARATION_KEYWORDS = Set.of(
        MindcodeLexer.ALLOCATE, MindcodeLexer.ATOMIC, MindcodeLexer.CACHED, MindcodeLexer.CONST,
        MindcodeLexer.DEBUG, MindcodeLexer.DEF, MindcodeLexer.DESCENDING, MindcodeLexer.EXPORT,
        MindcodeLexer.EXTERNAL, MindcodeLexer.GUARDED, MindcodeLexer.HEAP, MindcodeLexer.INLINE,
        MindcodeLexer.INTERNAL, MindcodeLexer.LINKED, MindcodeLexer.MLOG, MindcodeLexer.MODULE,
        MindcodeLexer.NOINIT, MindcodeLexer.NOINLINE, MindcodeLexer.OUT, MindcodeLexer.PARAM,
        MindcodeLexer.PRIVATE, MindcodeLexer.PUBLIC, MindcodeLexer.REF, MindcodeLexer.REMOTE,
        MindcodeLexer.REQUIRE, MindcodeLexer.STACK, MindcodeLexer.VAR, MindcodeLexer.VOID,
        MindcodeLexer.VOLATILE
    );

    private static final Set<Integer> KEYWORD_LITERALS = Set.of(
        MindcodeLexer.TRUE, MindcodeLexer.FALSE, MindcodeLexer.NULL, MindcodeLexer.KEYWORD,
        MindcodeLexer.LOGICAL_AND, MindcodeLexer.LOGICAL_NOT, MindcodeLexer.LOGICAL_OR
    );

    private static final Set<Integer> BRACKETS = Set.of(
        MindcodeLexer.LPAREN, MindcodeLexer.RPAREN,
        MindcodeLexer.LBRACKET, MindcodeLexer.RBRACKET,
        MindcodeLexer.LBRACE, MindcodeLexer.RBRACE
    );

    private MindcodeTokenizer(){
    }

    public static List<HighlightSpan> tokenize(String source){
        if(source == null || source.isEmpty()) return List.of();

        MindcodeLexer lexer = new MindcodeLexer(CharStreams.fromString(source));
        lexer.removeErrorListeners();

        List<Token> tokens = new ArrayList<>();
        while(true){
            Token token = lexer.nextToken();
            if(token.getType() == Token.EOF) break;
            tokens.add(token);
        }

        List<HighlightSpan> spans = new ArrayList<>(tokens.size() + 16);
        int cursor = 0;
        int len = source.length();

        for(int i = 0; i < tokens.size(); i++){
            Token token = tokens.get(i);
            int start = Math.max(0, Math.min(token.getStartIndex(), len));
            int stop = Math.max(start, Math.min(token.getStopIndex() + 1, len));

            if(start > cursor){
                addGapComments(source, cursor, start, spans);
            }

            Token prev = i > 0 ? tokens.get(i - 1) : null;
            Token next = i + 1 < tokens.size() ? tokens.get(i + 1) : null;
            TokenCategory cat = classifyToken(token, prev, next);
            if(cat != TokenCategory.DEFAULT && stop > start){
                spans.add(new HighlightSpan(start, stop, cat));
            }
            cursor = Math.max(cursor, stop);
        }

        if(cursor < len){
            addGapComments(source, cursor, len, spans);
        }

        return spans;
    }

    /**
     * Scans skipped gaps between ANTLR tokens for comments (which MindcodeLexer routes to skip).
     */
    private static void addGapComments(String source, int from, int to, List<HighlightSpan> spans){
        int i = from;
        while(i < to){
            char c = source.charAt(i);
            if(c == '/' && i + 1 < to){
                char next = source.charAt(i + 1);
                if(next == '/'){
                    int end = i + 2;
                    while(end < to && source.charAt(end) != '\n' && source.charAt(end) != '\r'){
                        end++;
                    }
                    spans.add(new HighlightSpan(i, end, TokenCategory.COMMENT));
                    i = end;
                    continue;
                }else if(next == '*'){
                    int end = source.indexOf("*/", i + 2);
                    if(end < 0 || end + 2 > to){
                        end = to;
                    }else{
                        end += 2;
                    }
                    spans.add(new HighlightSpan(i, end, TokenCategory.COMMENT));
                    i = end;
                    continue;
                }
            }else if(c == '#'){
                // mlog mode '#' line comments if skipped or leftover
                int end = i + 1;
                while(end < to && source.charAt(end) != '\n' && source.charAt(end) != '\r'){
                    end++;
                }
                spans.add(new HighlightSpan(i, end, TokenCategory.COMMENT));
                i = end;
                continue;
            }
            i++;
        }
    }

    private static TokenCategory classifyToken(Token token, Token prev, Token next){
        int type = token.getType();

        if(CONTROL_KEYWORDS.contains(type)) return TokenCategory.CONTROL_KEYWORD;
        if(DECLARATION_KEYWORDS.contains(type)) return TokenCategory.MODIFIER_KEYWORD;
        if(KEYWORD_LITERALS.contains(type)) return TokenCategory.KEYWORD;
        if(BRACKETS.contains(type)) return TokenCategory.BRACKET;

        switch(type){
            case MindcodeLexer.BUILTINIDENTIFIER, MindcodeLexer.MLOGBUILTIN -> {
                return TokenCategory.BUILTIN;
            }
            case MindcodeLexer.STRING, MindcodeLexer.CHAR, MindcodeLexer.FORMATTABLELITERAL,
                 MindcodeLexer.TEXT, MindcodeLexer.ESCAPESEQUENCE, MindcodeLexer.MLOGSTRING,
                 MindcodeLexer.MLOGCHAR -> {
                return TokenCategory.STRING;
            }
            case MindcodeLexer.DECIMAL, MindcodeLexer.FLOAT, MindcodeLexer.HEXADECIMAL,
                 MindcodeLexer.BINARY, MindcodeLexer.COLOR, MindcodeLexer.NAMEDCOLOR,
                 MindcodeLexer.MLOGDECIMAL, MindcodeLexer.MLOGFLOAT, MindcodeLexer.MLOGHEXADECIMAL,
                 MindcodeLexer.MLOGBINARY, MindcodeLexer.MLOGCOLOR, MindcodeLexer.MLOGNAMEDCOLOR -> {
                return TokenCategory.NUMBER;
            }
            case MindcodeLexer.DOC_COMMENT, MindcodeLexer.COMMENT, MindcodeLexer.LINECOMMENT,
                 MindcodeLexer.EMPTYCOMMENT, MindcodeLexer.COMMENTEDCOMMENT, MindcodeLexer.ENHANCEDCOMMENT,
                 MindcodeLexer.MLOGCOMMENT, MindcodeLexer.MLOGSILENTCOMMENT,
                 MindcodeLexer.DIRECTIVECOMMENT, MindcodeLexer.DIRECTIVELINECOMMENT -> {
                return TokenCategory.COMMENT;
            }
            case MindcodeLexer.HASHSET, MindcodeLexer.HASHSETLOCAL, MindcodeLexer.HASHDECLARE,
                 MindcodeLexer.DIRECTIVEVALUE -> {
                return TokenCategory.DIRECTIVE;
            }
            case MindcodeLexer.MLOGLABEL -> {
                return TokenCategory.LABEL;
            }
            case MindcodeLexer.EXTIDENTIFIER, MindcodeLexer.VARIABLE -> {
                return TokenCategory.BUILTIN;
            }
            case MindcodeLexer.IDENTIFIER -> {
                if(prev != null && prev.getType() == MindcodeLexer.DOT){
                    return TokenCategory.PROPERTY;
                }
                if(next != null && next.getType() == MindcodeLexer.LPAREN){
                    return TokenCategory.FUNCTION;
                }
                if(next != null && next.getType() == MindcodeLexer.COLON){
                    return TokenCategory.LABEL;
                }
                return TokenCategory.DEFAULT;
            }
            case MindcodeLexer.MLOGTOKEN -> {
                if(prev == null || prev.getType() == MindcodeLexer.MLOGSEPARATOR || prev.getType() == MindcodeLexer.LBRACE){
                    return TokenCategory.KEYWORD;
                }
                return TokenCategory.DEFAULT;
            }
            case MindcodeLexer.UNKNOWN_CHAR, MindcodeLexer.MLOG_UNKNOWN -> {
                return TokenCategory.ERROR;
            }
            case MindcodeLexer.WHITESPACE, MindcodeLexer.NEWLINE, MindcodeLexer.MLOGWHITESPACE,
                 MindcodeLexer.MLOGSEPARATOR, MindcodeLexer.DIRECTIVEWHITESPACE -> {
                return TokenCategory.DEFAULT;
            }
            default -> {
                // Operators and punctuation
                if(type >= MindcodeLexer.EQUAL && type <= MindcodeLexer.ASSIGN_USHIFT_RIGHT){
                    return TokenCategory.OPERATOR;
                }
                if(type == MindcodeLexer.DIRECTIVEASSIGN || type == MindcodeLexer.INTERPOLATION || type == MindcodeLexer.VARIABLEPLACEHOLDER){
                    return TokenCategory.OPERATOR;
                }
                return TokenCategory.DEFAULT;
            }
        }
    }
}
