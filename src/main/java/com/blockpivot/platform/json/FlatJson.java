package com.blockpivot.platform.json;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Strict reader for the small flat JSON objects this project exchanges.
 *
 * <p>Deliberately narrower than a general JSON parser: members must be strings, non-negative integers or
 * booleans, keys must come from {@code allowed} and appear at most once, nesting and arrays are refused,
 * and nothing may follow the closing brace. Every one of those rejections exists because a permissive
 * reader turns a client bug into a silently different write - a nested object coerced to a string, or a
 * duplicated {@code siteId} where the last one wins, is enough to act on the wrong tenant.
 *
 * <p>It lives in its own package because both the HTTP layer (administrative request bodies) and the
 * persistence layer (the {@code safe_metadata} jsonb column read back from {@code audit_events}) use it.
 * The per-domain parsers in the HTTP layer keep their own scanners: they pin their exact accept/reject
 * sets in tests, and rewriting them to share this code would spend that proven behaviour on tidiness.
 */
public final class FlatJson {

    /** Administrative bodies are tiny; anything larger is a client bug or an attack. */
    public static final int MAX_BODY_BYTES = 4096;
    public static final int MAX_STRING_LENGTH = 256;

    private FlatJson() { }

    /** Returns the members, or null for any deviation. Absent keys are simply not present. */
    public static Map<String, Object> parse(byte[] body, Set<String> allowed) {
        if (body == null || body.length == 0 || body.length > MAX_BODY_BYTES) return null;
        String text;
        try {
            java.nio.CharBuffer decoded = java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(body));
            text = decoded.toString(); // CharBuffer.array() can expose a larger backing array
        } catch (Exception undecodable) {
            return null;
        }
        return parseText(text, allowed);
    }

    /**
     * Same reader for content that is already a {@code String} (for example a jsonb column returned as
     * text). The length guard is on bytes in {@link #parse}; here it is on characters, so a caller that
     * needs a byte bound must apply one itself.
     */
    public static Map<String, Object> parseText(String text, Set<String> allowed) {
        if (text == null || text.isEmpty() || text.length() > MAX_BODY_BYTES) return null;
        int[] position = {0};
        skipWhitespace(text, position);
        if (!take(text, position, '{')) return null;
        Map<String, Object> members = new LinkedHashMap<>();
        skipWhitespace(text, position);
        if (peek(text, position) == '}') {
            position[0]++;
            skipWhitespace(text, position);
            return position[0] == text.length() ? members : null;
        }
        while (true) {
            skipWhitespace(text, position);
            String key = string(text, position);
            if (key == null || key.isEmpty() || !allowed.contains(key)) return null;
            if (members.containsKey(key)) return null; // duplicate key, never last-wins
            skipWhitespace(text, position);
            if (!take(text, position, ':')) return null;
            skipWhitespace(text, position);
            Object value = value(text, position);
            if (value == MISSING) return null;
            members.put(key, value);
            skipWhitespace(text, position);
            if (take(text, position, ',')) continue;
            if (take(text, position, '}')) break;
            return null;
        }
        skipWhitespace(text, position);
        return position[0] == text.length() ? members : null;
    }

    /** Sentinel for "no value here", distinct from JSON null which this dialect does not accept. */
    private static final Object MISSING = new Object();

    private static Object value(String text, int[] position) {
        char ch = peek(text, position);
        if (ch == '"') return string(text, position);
        if (ch == 't' && consumeLiteral(text, position, "true")) return Boolean.TRUE;
        if (ch == 'f' && consumeLiteral(text, position, "false")) return Boolean.FALSE;
        if (ch < '0' || ch > '9') return MISSING; // no nulls, no negatives, no exponents, no leading zeros
        long number = 0;
        int digits = 0;
        while (position[0] < text.length()) {
            char digit = text.charAt(position[0]);
            if (digit < '0' || digit > '9') break;
            if (digits == 1 && ch == '0') return MISSING;
            try {
                number = Math.addExact(Math.multiplyExact(number, 10), digit - '0');
            } catch (ArithmeticException overflow) {
                return MISSING;
            }
            position[0]++;
            digits++;
            if (digits > 19) return MISSING;
        }
        if (digits == 0) return MISSING;
        // A number must not be glued to the next token.
        char after = peek(text, position);
        if (after == '"' || after == '{' || after == '[' || Character.isLetter(after)) return MISSING;
        return number;
    }

    private static boolean consumeLiteral(String text, int[] position, String literal) {
        if (position[0] + literal.length() > text.length()) return false;
        if (!text.startsWith(literal, position[0])) return false;
        position[0] += literal.length();
        return true;
    }

    private static String string(String text, int[] position) {
        if (!take(text, position, '"')) return null;
        StringBuilder out = new StringBuilder();
        while (position[0] < text.length()) {
            char ch = text.charAt(position[0]++);
            if (ch == '"') return out.toString();
            if (ch == '\\') {
                if (position[0] >= text.length()) return null;
                char escape = text.charAt(position[0]++);
                switch (escape) {
                    case '"': case '\\': case '/': out.append(escape); break;
                    case 'b': out.append('\b'); break;
                    case 'f': out.append('\f'); break;
                    case 'n': out.append('\n'); break;
                    case 'r': out.append('\r'); break;
                    case 't': out.append('\t'); break;
                    case 'u':
                        if (position[0] + 4 > text.length()) return null;
                        String hex = text.substring(position[0], position[0] + 4);
                        position[0] += 4;
                        try {
                            out.append((char) Integer.parseInt(hex, 16));
                        } catch (NumberFormatException malformed) {
                            return null;
                        }
                        break;
                    default: return null;
                }
            } else if (ch < 0x20) {
                return null; // control characters must be escaped
            } else {
                out.append(ch);
            }
            if (out.length() > MAX_STRING_LENGTH) return null;
        }
        return null;
    }

    private static void skipWhitespace(String text, int[] position) {
        while (position[0] < text.length()) {
            char ch = text.charAt(position[0]);
            if (ch != ' ' && ch != '\t' && ch != '\n' && ch != '\r') return;
            position[0]++;
        }
    }

    private static boolean take(String text, int[] position, char expected) {
        if (position[0] < text.length() && text.charAt(position[0]) == expected) {
            position[0]++;
            return true;
        }
        return false;
    }

    private static char peek(String text, int[] position) {
        return position[0] < text.length() ? text.charAt(position[0]) : '\0';
    }
}
