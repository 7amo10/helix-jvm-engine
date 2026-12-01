package com.helix.core.parser;

import com.helix.core.polyglot.PolyglotContextPool;

/**
 * Shared lexer helper for scanning {@code PYTHON(...)}, {@code JS(...)}, and {@code RUBY(...)}
 * parenthesized guest-language script expressions.
 * <p>
 * Supports both quoted string literals (e.g. {@code PYTHON("amount * 0.1")}) and raw balanced
 * guest scripts (e.g. {@code PYTHON(sum(x for x in scores))}).
 */
public final class PolyglotScriptScanner {

    private PolyglotScriptScanner() {
    }

    /**
     * Returns {@code true} if {@code identifier} is one of {@code PYTHON}, {@code JS}, or {@code RUBY}
     * (case-insensitive).
     *
     * @param identifier token identifier text
     * @return {@code true} if polyglot keyword
     */
    public static boolean isPolyglotKeyword(String identifier) {
        if (identifier == null) {
            return false;
        }
        return "PYTHON".equalsIgnoreCase(identifier)
                || "JS".equalsIgnoreCase(identifier)
                || "RUBY".equalsIgnoreCase(identifier);
    }

    /**
     * Returns the index of the next {@code '('} after skipping whitespace from {@code startIndex},
     * or {@code -1} if the next non-whitespace character is not {@code '('}.
     *
     * @param input      full expression string
     * @param startIndex index immediately following the polyglot keyword
     * @return index of {@code '('} or {@code -1}
     */
    public static int findOpeningParen(String input, int startIndex) {
        int i = startIndex;
        int len = input.length();
        while (i < len && Character.isWhitespace(input.charAt(i))) {
            i++;
        }
        if (i < len && input.charAt(i) == '(') {
            return i;
        }
        return -1;
    }

    /**
     * Scans a parenthesized guest script starting at {@code openParenIndex} (which must be {@code '('}).
     *
     * @param input          full expression string
     * @param openParenIndex index of the opening {@code '('}
     * @param keyword        polyglot keyword for error messages
     * @return scan result containing canonical language, extracted script source, and next index after {@code ')'}
     */
    public static ScanResult scanParenthesizedScript(String input, int openParenIndex, String keyword) {
        int len = input.length();
        if (openParenIndex < 0 || openParenIndex >= len || input.charAt(openParenIndex) != '(') {
            throw new IllegalArgumentException("Expected '(' after " + keyword);
        }

        int i = openParenIndex + 1;
        while (i < len && Character.isWhitespace(input.charAt(i))) {
            i++;
        }

        // Case 1: Single quoted string literal inside (...) -> unescape and return
        if (i < len && (input.charAt(i) == '"' || input.charAt(i) == '\'')) {
            char quote = input.charAt(i);
            StringBuilder sb = new StringBuilder();
            int strPos = i + 1;
            boolean closedQuote = false;
            while (strPos < len) {
                char ch = input.charAt(strPos);
                if (ch == '\\' && strPos + 1 < len) {
                    strPos++;
                    char esc = input.charAt(strPos);
                    switch (esc) {
                        case 'n' -> sb.append('\n');
                        case 't' -> sb.append('\t');
                        case 'r' -> sb.append('\r');
                        case '"' -> sb.append('"');
                        case '\'' -> sb.append('\'');
                        case '\\' -> sb.append('\\');
                        default -> sb.append(esc);
                    }
                    strPos++;
                    continue;
                }
                if (ch == quote) {
                    closedQuote = true;
                    strPos++;
                    break;
                }
                sb.append(ch);
                strPos++;
            }
            if (closedQuote) {
                int afterQuote = strPos;
                while (afterQuote < len && Character.isWhitespace(input.charAt(afterQuote))) {
                    afterQuote++;
                }
                if (afterQuote < len && input.charAt(afterQuote) == ')') {
                    String script = sb.toString().trim();
                    if (script.isEmpty()) {
                        throw new IllegalArgumentException(keyword + "() requires a non-blank guest script");
                    }
                    return new ScanResult(PolyglotContextPool.normalizeLanguage(keyword), script, afterQuote + 1);
                }
            }
        }

        // Case 2: Raw balanced-parenthesis guest script inside (...)
        int depth = 1;
        int contentStart = openParenIndex + 1;
        int pos = contentStart;
        while (pos < len && depth > 0) {
            char ch = input.charAt(pos);
            if (ch == '"' || ch == '\'') {
                char quote = ch;
                pos++;
                while (pos < len) {
                    char qch = input.charAt(pos);
                    if (qch == '\\' && pos + 1 < len) {
                        pos += 2;
                        continue;
                    }
                    if (qch == quote) {
                        pos++;
                        break;
                    }
                    pos++;
                }
                continue;
            }
            if (ch == '(') {
                depth++;
            } else if (ch == ')') {
                depth--;
                if (depth == 0) {
                    String script = input.substring(contentStart, pos).trim();
                    if (script.isEmpty()) {
                        throw new IllegalArgumentException(keyword + "() requires a non-blank guest script");
                    }
                    return new ScanResult(PolyglotContextPool.normalizeLanguage(keyword), script, pos + 1);
                }
            }
            pos++;
        }

        throw new IllegalArgumentException("Unterminated " + keyword + "(...) polyglot expression");
    }

    /**
     * Parsed polyglot token payload and ending index.
     *
     * @param language  canonical Truffle language id ({@code python}, {@code js}, {@code ruby})
     * @param script    extracted guest source string
     * @param nextIndex index immediately after the closing {@code ')'}
     */
    public record ScanResult(String language, String script, int nextIndex) {
    }
}
