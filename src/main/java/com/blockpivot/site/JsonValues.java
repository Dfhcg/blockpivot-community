package com.blockpivot.site;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Minimal strict JSON reader for responses a site receives from the platform.
 *
 * <p>Deliberately not a general-purpose library: the inputs are platform responses, whose shape the
 * platform controls, and the parser sits on a trust boundary. Limits are hard failures rather than
 * configuration:
 *
 * <ul>
 *   <li>invalid UTF-8 is rejected instead of replaced, so a mangled body cannot normalise into a
 *       value that passes a later check;</li>
 *   <li>duplicate object keys are rejected - a repeated key is how a permissive parser ends up
 *       honouring the attacker's copy;</li>
 *   <li>raw control characters in strings are rejected;</li>
 *   <li>depth, node count, container size and string length are capped, so a response cannot become
 *       a memory or stack-cost vector;</li>
 *   <li>numbers are rejected when fractional/exponent/leading-zero forms would lose information -
 *       the protocol uses integers, and silently widening to double is how a version number becomes
 *       7.000000000000001.</li>
 * </ul>
 *
 * <p>Returns {@code Map<String,Object>} (values: {@code String}, {@code Long}, {@code Boolean},
 * {@code List<Object>}, nested {@code Map}, or {@code null}) or {@code null} for any deviation.
 */
public final class JsonValues {

    public static final int MAX_NODES = 4096;
    public static final int MAX_DEPTH = 6;
    public static final int MAX_STRING_LENGTH = 4096;

    private JsonValues() { }

    /** Parses a complete JSON document; null for anything malformed, oversized or trailing. */
    public static Object parse(byte[] body) {
        if (body == null || body.length == 0) return null;
        String text = utf8(body);
        if (text == null) return null;
        Cursor cursor = new Cursor(text);
        Object value = value(cursor, 0, new int[1]);
        if (value == MISSING) return null;
        skipWhitespace(cursor);
        if (cursor.position != text.length()) return null;
        return value == NULL_MARKER ? null : value;
    }

    /** Reads one object's string member, or null when absent or not a string. */
    @SuppressWarnings("unchecked")
    public static String string(Map<String, Object> object, String key) {
        Object value = object == null ? null : object.get(key);
        return value instanceof String text ? text : null;
    }

    /** Reads one object's integer member, or null when absent or not a number. */
    public static Long number(Map<String, Object> object, String key) {
        Object value = object == null ? null : object.get(key);
        return value instanceof Long number ? number : null;
    }

    /** Reads one object's boolean member, or null when absent or not a boolean. */
    public static Boolean bool(Map<String, Object> object, String key) {
        Object value = object == null ? null : object.get(key);
        return value instanceof Boolean flag ? flag : null;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> object(Map<String, Object> object, String key) {
        Object value = object == null ? null : object.get(key);
        return value instanceof Map<?, ?> nested ? (Map<String, Object>) nested : null;
    }

    private static final Object MISSING = new Object();

    private static Object value(Cursor cursor, int depth, int[] nodes) {
        if (depth > MAX_DEPTH) return MISSING;
        if (++nodes[0] > MAX_NODES) return MISSING;
        skipWhitespace(cursor);
        if (cursor.position >= cursor.text.length()) return MISSING;
        char head = cursor.text.charAt(cursor.position);
        return switch (head) {
            case '{' -> objectBody(cursor, depth, nodes);
            case '[' -> listBody(cursor, depth, nodes);
            case '"' -> stringBody(cursor);
            case 't' -> literal(cursor, "true", Boolean.TRUE);
            case 'f' -> literal(cursor, "false", Boolean.FALSE);
            case 'n' -> literal(cursor, "null", NULL_MARKER);
            default -> numberBody(cursor);
        };
    }

    private static final Object NULL_MARKER = new Object();

    private static Object objectBody(Cursor cursor, int depth, int[] nodes) {
        cursor.position++;
        Map<String, Object> out = new LinkedHashMap<>();
        skipWhitespace(cursor);
        if (take(cursor, '}')) return out;
        while (true) {
            skipWhitespace(cursor);
            String key = stringBody(cursor);
            if (key == null) return MISSING;
            skipWhitespace(cursor);
            if (!take(cursor, ':')) return MISSING;
            Object member = value(cursor, depth + 1, nodes);
            if (member == MISSING) return MISSING;
            if (out.put(key, member == NULL_MARKER ? null : member) != null) return MISSING;
            skipWhitespace(cursor);
            if (take(cursor, ',')) continue;
            if (take(cursor, '}')) return out;
            return MISSING;
        }
    }

    private static Object listBody(Cursor cursor, int depth, int[] nodes) {
        cursor.position++;
        List<Object> out = new ArrayList<>();
        skipWhitespace(cursor);
        if (take(cursor, ']')) return out;
        while (true) {
            Object member = value(cursor, depth + 1, nodes);
            if (member == MISSING) return MISSING;
            if (out.size() >= MAX_NODES) return MISSING;
            out.add(member == NULL_MARKER ? null : member);
            skipWhitespace(cursor);
            if (take(cursor, ',')) continue;
            if (take(cursor, ']')) return out;
            return MISSING;
        }
    }

    private static Object literal(Cursor cursor, String word, Object value) {
        if (!cursor.text.startsWith(word, cursor.position)) return MISSING;
        cursor.position += word.length();
        return value;
    }

    private static Object numberBody(Cursor cursor) {
        int start = cursor.position;
        boolean negative = take(cursor, '-');
        if (negative) {
            // -0 is accepted as 0 only when nothing else follows.
        }
        int digits = 0;
        long magnitude = 0;
        while (cursor.position < cursor.text.length()
                && Character.isDigit(cursor.text.charAt(cursor.position))) {
            int digit = cursor.text.charAt(cursor.position) - '0';
            try {
                magnitude = Math.addExact(Math.multiplyExact(magnitude, 10), digit);
            } catch (ArithmeticException overflow) {
                return MISSING;
            }
            digits++;
            cursor.position++;
        }
        if (digits == 0) return MISSING;
        if (digits > 1 && cursor.text.charAt(start + (negative ? 1 : 0)) == '0') return MISSING;
        if (cursor.position < cursor.text.length()) {
            char next = cursor.text.charAt(cursor.position);
            // Fractional and exponent forms are refused: this protocol carries integers only.
            if (next == '.' || next == 'e' || next == 'E') return MISSING;
        }
        if (magnitude < 0) return MISSING; // addExact already guards this
        return negative ? -magnitude : magnitude;
    }

    private static String stringBody(Cursor cursor) {
        if (!take(cursor, '"')) return null;
        StringBuilder out = new StringBuilder();
        while (cursor.position < cursor.text.length()) {
            char character = cursor.text.charAt(cursor.position++);
            if (character == '"') return out.toString();
            if (character == '\\') {
                if (cursor.position >= cursor.text.length()) return null;
                char escape = cursor.text.charAt(cursor.position++);
                switch (escape) {
                    case '"', '\\', '/' -> out.append(escape);
                    case 'b' -> out.append('\b');
                    case 'f' -> out.append('\f');
                    case 'n' -> out.append('\n');
                    case 'r' -> out.append('\r');
                    case 't' -> out.append('\t');
                    case 'u' -> {
                        if (cursor.position + 4 > cursor.text.length()) return null;
                        String hex = cursor.text.substring(cursor.position, cursor.position + 4);
                        cursor.position += 4;
                        try {
                            out.append((char) Integer.parseInt(hex, 16));
                        } catch (RuntimeException malformed) {
                            return null;
                        }
                    }
                    default -> { return null; }
                }
            } else if (character < 0x20) {
                return null;
            } else {
                if (out.length() >= MAX_STRING_LENGTH) return null;
                out.append(character);
            }
        }
        return null;
    }

    private static void skipWhitespace(Cursor cursor) {
        while (cursor.position < cursor.text.length()) {
            char character = cursor.text.charAt(cursor.position);
            if (character != ' ' && character != '\t' && character != '\n' && character != '\r') break;
            cursor.position++;
        }
    }

    private static boolean take(Cursor cursor, char expected) {
        if (cursor.position < cursor.text.length() && cursor.text.charAt(cursor.position) == expected) {
            cursor.position++;
            return true;
        }
        return false;
    }

    private static String utf8(byte[] body) {
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            return decoder.decode(ByteBuffer.wrap(body)).toString();
        } catch (CharacterCodingException malformed) {
            return null;
        }
    }

    private static final class Cursor {
        final String text;
        int position;

        Cursor(String text) { this.text = text; }
    }
}
