package com.blockpivot.platform.http;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Strict parsers for the site machine-protocol request bodies.
 *
 * <p>Shapes:
 * <ul>
 *   <li>{@code POST /v1/site/authorize} and {@code /heartbeat}:
 *       {@code {"siteId":"<uuid>","keyId":"...","fingerprintDigestHex":"...","bindingVersion":N}},
 *       the last two optional;</li>
 *   <li>{@code POST /v1/site/refresh}: the same plus optional {@code subscriptionVersion} and
 *       {@code tierRevision} - the caller's version cursors, which let the platform answer "nothing
 *       changed" without pretending the projection has no new validity window.</li>
 * </ul>
 * Anything else - unknown keys, duplicate keys, trailing bytes, wrong types - yields {@code null}
 * rather than a partially-filled object: a lenient parser is how a request smuggles a field the
 * handler never meant to honour.
 *
 * <p>This is deliberately a hand-written parser rather than a general JSON library call. The body is
 * an authentication input (its exact bytes are covered by the HMAC signature), so "parse what I
 * expected, reject everything else" is easier to audit than configuring a general parser to be strict.
 */
public final class SiteProtocolJson {

    /** Contract: heartbeats carry identifiers and digests only - never game data. */
    public record Request(UUID siteId, String keyId, String fingerprintDigestHex, Long bindingVersion) { }

    /** Refresh request. Each cursor is optional; a missing cursor is "unknown", never "zero". */
    public record RefreshRequest(UUID siteId, String keyId, String fingerprintDigestHex,
                                 Long bindingVersion, Long subscriptionVersion, Long tierRevision) {
        /** True only when every cursor was supplied and equals the platform's current view. */
        public boolean cursorsMatch(long binding, long subscription, long tier) {
            return bindingVersion != null && bindingVersion == binding
                && subscriptionVersion != null && subscriptionVersion == subscription
                && tierRevision != null && tierRevision == tier;
        }
    }

    /** Small enough that a malicious body cannot become a parser-cost vector. */
    public static final int MAX_BODY_BYTES = 2048;

    private static final Set<String> CORE_KEYS = Set.of("siteId", "keyId", "fingerprintDigestHex", "bindingVersion");
    private static final Set<String> REFRESH_KEYS =
        Set.of("siteId", "keyId", "fingerprintDigestHex", "bindingVersion", "subscriptionVersion", "tierRevision");

    private SiteProtocolJson() { }

    /** Returns null for any deviation; never throws for malformed input. */
    public static Request parse(byte[] body) {
        Map<String, Object> values = object(body, CORE_KEYS);
        if (values == null) return null;
        UUID siteId = uuid(values.get("siteId"));
        String keyId = keyId(values.get("keyId"));
        String fingerprint = fingerprint(values.get("fingerprintDigestHex"));
        Long bindingVersion = version(values.get("bindingVersion"), 1);
        if (siteId == null || keyId == null || (values.containsKey("fingerprintDigestHex") && fingerprint == null)) return null;
        if (values.containsKey("bindingVersion") && bindingVersion == null) return null;
        return new Request(siteId, keyId, fingerprint, bindingVersion);
    }

    /** Parses a refresh body; same strictness, plus the optional version cursors. */
    public static RefreshRequest parseRefresh(byte[] body) {
        Map<String, Object> values = object(body, REFRESH_KEYS);
        if (values == null) return null;
        UUID siteId = uuid(values.get("siteId"));
        String keyId = keyId(values.get("keyId"));
        String fingerprint = fingerprint(values.get("fingerprintDigestHex"));
        Long bindingVersion = version(values.get("bindingVersion"), 1);
        Long subscriptionVersion = version(values.get("subscriptionVersion"), 1);
        Long tierRevision = version(values.get("tierRevision"), 0);
        if (siteId == null || keyId == null) return null;
        if (values.containsKey("fingerprintDigestHex") && fingerprint == null) return null;
        if (values.containsKey("bindingVersion") && bindingVersion == null) return null;
        if (values.containsKey("subscriptionVersion") && subscriptionVersion == null) return null;
        if (values.containsKey("tierRevision") && tierRevision == null) return null;
        return new RefreshRequest(siteId, keyId, fingerprint, bindingVersion, subscriptionVersion, tierRevision);
    }

    private static UUID uuid(Object value) {
        if (!(value instanceof String text)) return null;
        try {
            return UUID.fromString(text);
        } catch (RuntimeException malformed) {
            return null;
        }
    }

    private static String keyId(Object value) {
        if (!(value instanceof String text)) return null;
        return text.matches("[A-Za-z0-9._-]{1,64}") ? text : null;
    }

    private static String fingerprint(Object value) {
        if (!(value instanceof String text)) return null;
        if (!text.matches("[0-9a-fA-F]{32,128}") || (text.length() & 1) != 0) return null;
        return text;
    }

    private static Long version(Object value, long minimum) {
        if (!(value instanceof Long number)) return null;
        if (number < minimum) return null;
        return number;
    }

    /**
     * Reads one JSON object whose keys must all be in {@code allowed}, with string and non-negative
     * integer values only. Returns null on any deviation, including invalid UTF-8 in the body.
     */
    private static Map<String, Object> object(byte[] body, Set<String> allowed) {
        if (body == null || body.length == 0 || body.length > MAX_BODY_BYTES) return null;
        String text = utf8(body);
        if (text == null) return null;
        Cursor c = new Cursor(text);
        skipWs(c);
        if (!take(c, '{')) return null;
        skipWs(c);
        if (peek(c) == '}') return null;
        Map<String, Object> values = new LinkedHashMap<>();
        while (true) {
            skipWs(c);
            String key = string(c);
            if (key == null || !allowed.contains(key)) return null;
            skipWs(c);
            if (!take(c, ':')) return null;
            skipWs(c);
            if (peek(c) == '"') {
                String value = string(c);
                if (value == null) return null;
                if (values.put(key, value) != null) return null;
            } else {
                Long value = number(c);
                if (value == null) return null;
                if (values.put(key, value) != null) return null;
            }
            skipWs(c);
            if (peek(c) == ',') { c.pos++; continue; }
            if (peek(c) == '}') { c.pos++; break; }
            return null;
        }
        skipWs(c);
        if (c.pos != text.length()) return null;
        if (!values.containsKey("siteId") || !values.containsKey("keyId")) return null;
        return values;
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

    private static void skipWs(Cursor c) {
        while (c.pos < c.text.length()) {
            char ch = c.text.charAt(c.pos);
            if (ch != ' ' && ch != '\t' && ch != '\n' && ch != '\r') break;
            c.pos++;
        }
    }

    private static boolean take(Cursor c, char expected) {
        if (c.pos < c.text.length() && c.text.charAt(c.pos) == expected) { c.pos++; return true; }
        return false;
    }

    private static char peek(Cursor c) {
        return c.pos < c.text.length() ? c.text.charAt(c.pos) : '\0';
    }

    private static String string(Cursor c) {
        if (!take(c, '"')) return null;
        StringBuilder out = new StringBuilder();
        while (c.pos < c.text.length()) {
            char ch = c.text.charAt(c.pos++);
            if (ch == '"') return out.toString();
            if (ch == '\\') {
                if (c.pos >= c.text.length()) return null;
                char esc = c.text.charAt(c.pos++);
                switch (esc) {
                    case '"': case '\\': case '/': out.append(esc); break;
                    case 'b': out.append('\b'); break;
                    case 'f': out.append('\f'); break;
                    case 'n': out.append('\n'); break;
                    case 'r': out.append('\r'); break;
                    case 't': out.append('\t'); break;
                    case 'u':
                        if (c.pos + 4 > c.text.length()) return null;
                        String hex = c.text.substring(c.pos, c.pos + 4);
                        c.pos += 4;
                        try {
                            out.append((char) Integer.parseInt(hex, 16));
                        } catch (RuntimeException e) {
                            return null;
                        }
                        break;
                    default:
                        return null;
                }
            } else if (ch < 0x20) {
                return null; // raw control characters are not valid JSON
            } else {
                out.append(ch);
            }
        }
        return null;
    }

    private static Long number(Cursor c) {
        int start = c.pos;
        long value = 0;
        while (c.pos < c.text.length() && Character.isDigit(c.text.charAt(c.pos))) {
            try {
                value = Math.addExact(Math.multiplyExact(value, 10), c.text.charAt(c.pos) - '0');
            } catch (ArithmeticException overflow) {
                return null;
            }
            c.pos++;
        }
        return c.pos == start ? null : value;
    }

    private static final class Cursor {
        final String text;
        int pos;

        Cursor(String text) { this.text = text; }
    }
}
