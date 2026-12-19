package com.blockpivot.site;

import static org.junit.jupiter.api.Assertions.assertEquals;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Strictness of the site-side JSON reader. Every rejection here is a property the platform's own
 * responses must not trip and a hostile body must not be able to exploit, so the "accepts" cases matter
 * as much as the rejects.
 */
class JsonValuesTest {

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(String value) {
        Object parsed = JsonValues.parse(bytes(value));
        assertTrue(parsed instanceof Map, "must parse: " + value);
        return (Map<String, Object>) parsed;
    }

    @Test void readsScalarsContainersAndNulls() {
        Map<String, Object> parsed = object(
            "{\"s\":\"v\",\"n\":42,\"neg\":-7,\"t\":true,\"f\":false,\"z\":null,\"a\":[1,\"x\",null],\"o\":{\"k\":1}}");
        assertEquals("v", JsonValues.string(parsed, "s"));
        assertEquals(42L, JsonValues.number(parsed, "n").longValue());
        assertEquals(-7L, JsonValues.number(parsed, "neg").longValue());
        assertEquals(Boolean.TRUE, JsonValues.bool(parsed, "t"));
        assertEquals(Boolean.FALSE, JsonValues.bool(parsed, "f"));
        assertTrue(parsed.containsKey("z") && parsed.get("z") == null, "explicit null must be present");
        List<?> list = (List<?>) parsed.get("a");
        assertEquals(3, list.size());
        assertEquals("x", list.get(1));
        assertNull(list.get(2));
        Map<String, Object> nested = JsonValues.object(parsed, "o");
        assertEquals(1L, JsonValues.number(nested, "k").longValue());
        assertNull(JsonValues.string(parsed, "missing"));
        assertNull(JsonValues.number(parsed, "s"), "a string is not a number");
        assertNull(JsonValues.bool(parsed, "n"), "a number is not a boolean");
    }

    @Test void acceptsUnicodeEscapesEmptyContainersAndSpacing() {
        Map<String, Object> parsed = object(" { \"k\" : \"\\u4e13\\u4e1a\", \"e\":{}, \"l\":[] } ");
        assertEquals("专业", parsed.get("k"));
        assertEquals(Map.of(), parsed.get("e"));
        assertEquals(List.of(), parsed.get("l"));
    }

    @Test void rejectsStructuralDeviation() {
        assertNull(JsonValues.parse(bytes("")));
        assertNull(JsonValues.parse(null));
        assertNull(JsonValues.parse(bytes("{")));
        assertNull(JsonValues.parse(bytes("{}{}")), "trailing document must be rejected");
        assertNull(JsonValues.parse(bytes("{} x")), "trailing garbage must be rejected");
        // The reader is general; the response parser is what demands a top-level object.
        assertTrue(JsonValues.parse(bytes("[1,2]")) instanceof List);
        assertEquals("plain", JsonValues.parse(bytes("\"plain\"")));
        assertNull(JsonValues.parse(bytes("{\"a\":1,}")), "trailing comma");
        assertNull(JsonValues.parse(bytes("{,\"a\":1}")));
        assertNull(JsonValues.parse(bytes("{\"a\"=1}")));
        assertNull(JsonValues.parse(bytes("{\"a\"}")));
        assertNull(JsonValues.parse(bytes("{a:1}")), "unquoted keys");
        assertNull(JsonValues.parse(bytes("{'a':1}")), "single quotes are not JSON");
    }

    @Test void rejectsDuplicateKeysInFavourOfNeitherValue() {
        // The whole document fails rather than picking one copy: silently choosing last-wins is how a
        // parser ends up honouring an attacker's field over the platform's.
        assertNull(JsonValues.parse(bytes("{\"a\":1,\"a\":2}")));
        assertNull(JsonValues.parse(bytes("{\"a\":1,\"a\":1}")));
        assertNull(JsonValues.parse(bytes("{\"a\":{\"b\":1},\"a\":{\"b\":2}}")));
    }

    @Test void rejectsNumbersThatWouldLoseMeaning() {
        assertNull(JsonValues.parse(bytes("{\"a\":1.5}")), "fractional forms are not in this protocol");
        assertNull(JsonValues.parse(bytes("{\"a\":1e3}")));
        assertNull(JsonValues.parse(bytes("{\"a\":01}")), "leading zeros are invalid JSON");
        assertNull(JsonValues.parse(bytes("{\"a\":+1}")));
        assertNull(JsonValues.parse(bytes("{\"a\":}")));
        assertNull(JsonValues.parse(bytes("{\"a\":99999999999999999999999}")), "overflow must fail, not wrap");
        assertEquals(Long.MAX_VALUE, JsonValues.number(object("{\"a\":9223372036854775807}"), "a").longValue());
    }

    @Test void rejectsControlCharactersAndBadEscapesInStrings() {
        assertNull(JsonValues.parse(bytes("{\"a\":\"x\u0001y\"}")));
        assertNull(JsonValues.parse(bytes("{\"a\":\"tab\there\"}")), "literal tab must be escaped");
        assertNull(JsonValues.parse(bytes("{\"a\":\"bad\\q\"}")));
        assertNull(JsonValues.parse(bytes("{\"a\":\"cut\\u4e\"}")));
        assertNull(JsonValues.parse(bytes("{\"a\":\"unterminated")));
        assertNull(JsonValues.parse(bytes("{\"a\":\"trailing\\")));
        assertEquals("q\"t", JsonValues.string(object("{\"a\":\"q\\\"t\"}"), "a"));
        assertEquals("a/b", JsonValues.string(object("{\"a\":\"a\\/b\"}"), "a"));
    }

    @Test void rejectsInvalidUtf8InsteadOfReplacingIt() {
        byte[] broken = new byte[]{'{', '"', 'a', '"', ':', '"', (byte) 0xC3, (byte) 0x28, '"', '}'};
        assertNull(JsonValues.parse(broken),
            "0xC3 must be followed by a continuation byte; replacement characters must not parse");
        assertNotNull(JsonValues.parse(bytes("{\"a\":\" correct \"}")));
    }

    @Test void boundedDepthAndNodeCount() {
        StringBuilder deep = new StringBuilder();
        int levels = JsonValues.MAX_DEPTH + 3;
        for (int index = 0; index < levels; index++) deep.append("{\"k\":");
        deep.append("1");
        for (int index = 0; index < levels; index++) deep.append('}');
        assertNull(JsonValues.parse(bytes(deep.toString())), "nesting beyond the cap must fail");

        StringBuilder wide = new StringBuilder("{\"a\":[").append("1".repeat(JsonValues.MAX_NODES + 10)).append("]}");
        // Commas between elements: build explicitly instead of relying on digit parsing.
        wide = new StringBuilder("{");
        for (int index = 0; index <= JsonValues.MAX_NODES; index++) {
            if (index > 0) wide.append(',');
            wide.append("\"k").append(index).append("\":1");
        }
        wide.append('}');
        assertNull(JsonValues.parse(bytes(wide.toString())), "node budget must be enforced");
    }

    @Test void boundsIndividualStringLengths() {
        String longValue = "x".repeat(JsonValues.MAX_STRING_LENGTH + 1);
        assertNull(JsonValues.parse(bytes("{\"a\":\"" + longValue + "\"}")));
        assertNotNull(JsonValues.parse(bytes("{\"a\":\"" + "x".repeat(JsonValues.MAX_STRING_LENGTH) + "\"}")));
    }
}
