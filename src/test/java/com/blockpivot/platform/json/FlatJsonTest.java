package com.blockpivot.platform.json;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Accept/reject set of {@link FlatJson}.
 *
 * <p>This parser guards two very different inputs - administrative request bodies and audit metadata
 * read back from the database - so every rejection pinned here is one that would otherwise let a
 * malformed or hostile object be interpreted as a well-formed one.
 */
class FlatJsonTest {

    private static final Set<String> KEYS = Set.of("siteId", "version", "active", "note");

    private static Map<String, Object> parse(String json) {
        return FlatJson.parse(json.getBytes(StandardCharsets.UTF_8), KEYS);
    }

    @Test void acceptsFlatStringNumberBooleanMembers() {
        Map<String, Object> parsed = parse(" {\"siteId\":\"s-1\",\"version\":7,\"active\":true} ");
        assertEquals(3, parsed.size());
        assertEquals("s-1", parsed.get("siteId"));
        assertEquals(7L, parsed.get("version"));   // always Long, never Integer
        assertEquals(Boolean.TRUE, parsed.get("active"));
    }

    @Test void absentKeysAreSimplyAbsent() {
        Map<String, Object> parsed = parse("{\"siteId\":\"s-1\"}");
        assertEquals(1, parsed.size());
        assertFalse(parsed.containsKey("version"));
        // An empty object is legal; an empty body is not.
        assertTrue(parse("{}").isEmpty());
        assertNull(FlatJson.parse(new byte[0], KEYS));
    }

    @Test void rejectsUnknownDuplicateAndEmptyKeys() {
        assertNull(parse("{\"siteId\":\"s-1\",\"admin\":true}"), "unknown key");
        assertNull(parse("{\"siteId\":\"s-1\",\"siteId\":\"s-2\"}"), "duplicate key must not be last-wins");
        assertNull(parse("{\"\":\"s-1\"}"), "empty key");
    }

    @Test void rejectsNestingArraysAndNulls() {
        assertNull(parse("{\"siteId\":{\"value\":\"s-1\"}}"), "nested object");
        assertNull(parse("{\"siteId\":[\"s-1\"]}"), "array");
        assertNull(parse("{\"siteId\":null}"), "JSON null is not part of this dialect");
    }

    @Test void rejectsNumbersThatAreNotPlainNonNegativeIntegers() {
        assertNull(parse("{\"version\":-1}"), "negative");
        assertNull(parse("{\"version\":01}"), "leading zero");
        assertNull(parse("{\"version\":1.5}"), "fraction");
        assertNull(parse("{\"version\":1e3}"), "exponent");
        assertNull(parse("{\"version\":99999999999999999999}"), "overflow");
        assertNull(parse("{\"version\":1\"siteId\":\"s-1\"}"), "glued to the next token");
        assertEquals(0L, parse("{\"version\":0}").get("version"));
    }

    @Test void rejectsTrailingContentAndTruncation() {
        assertNull(parse("{\"siteId\":\"s-1\"} trailing"));
        assertNull(parse("{\"siteId\":\"s-1\"},{}"));
        assertNull(parse("{\"siteId\":\"s-1\""));
        assertNull(parse("{\"siteId\" \"s-1\"}"));
        assertNull(parse("{\"siteId\":}"));
    }

    @Test void rejectsUnescapedControlCharactersAndOverlongStrings() {
        assertNull(parse("{\"note\":\"line\nbreak\"}"), "raw control character");
        assertNull(parse("{\"note\":\"" + "x".repeat(FlatJson.MAX_STRING_LENGTH + 1) + "\"}"));
        assertEquals("x".repeat(FlatJson.MAX_STRING_LENGTH),
            parse("{\"note\":\"" + "x".repeat(FlatJson.MAX_STRING_LENGTH) + "\"}").get("note"));
    }

    @Test void decodesEscapesAndRefusesBadOnes() {
        assertEquals("a\"b\\c\nd", parse("{\"note\":\"a\\\"b\\\\c\\nd\"}").get("note"));
        assertEquals("A", parse("{\"note\":\"\\u0041\"}").get("note"));
        assertNull(parse("{\"note\":\"\\q\"}"));
        assertNull(parse("{\"note\":\"\\u00\"}"));
        assertNull(parse("{\"note\":\"abc\\\"}"), "unterminated escape at end of input");
    }

    @Test void rejectsOversizedBodiesAndInvalidUtf8() {
        StringBuilder big = new StringBuilder("{\"note\":\"");
        big.append("x".repeat(FlatJson.MAX_BODY_BYTES));
        big.append("\"}");
        assertNull(FlatJson.parse(big.toString().getBytes(StandardCharsets.UTF_8), KEYS), "over MAX_BODY_BYTES");
        assertNull(FlatJson.parse(new byte[]{(byte) 0xC3, (byte) 0x28}, KEYS), "invalid UTF-8 must not be replaced silently");
        assertNull(FlatJson.parse(new byte[]{'{', '"', 's', 'i', 't', 'e', 'I', 'd', '"', ':', '"', (byte) 0xFF, '"', '}'}, KEYS));
    }

    @Test void parseTextAppliesTheSameRulesAsParse() {
        assertNull(FlatJson.parseText("{", KEYS));
        assertNull(FlatJson.parseText("{\"admin\":true}", KEYS));
        assertEquals("s-1", FlatJson.parseText("{\"siteId\":\"s-1\"}", KEYS).get("siteId"));
        assertNull(FlatJson.parseText(null, KEYS));
        assertNull(FlatJson.parse(null, KEYS));
    }
}
