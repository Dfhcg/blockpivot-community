package com.blockpivot.platform.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Strictness of the machine-protocol body parser. The body is an authentication input: its exact
 * bytes are covered by the HMAC request signature, so anything the parser accepts that the handler
 * did not expect is a field the handler silently ignores while the signature still "covered" it.
 */
class SiteProtocolJsonTest {

    private static final UUID SITE = UUID.fromString("11111111-1111-4111-8111-111111111111");

    private static byte[] bytes(String text) { return text.getBytes(StandardCharsets.UTF_8); }

    @Test void parsesTheFullRequest() {
        SiteProtocolJson.Request request = SiteProtocolJson.parse(bytes(
            "{\"siteId\":\"" + SITE + "\",\"keyId\":\"key_a\",\"fingerprintDigestHex\":\""
                + "ab".repeat(32) + "\",\"bindingVersion\":7}"));
        assertNotNull(request);
        // Must be a fresh UUID value equal to SITE, not identity.
        assertEquals(SITE, request.siteId());
        assertEquals("key_a", request.keyId());
        assertEquals("ab".repeat(32), request.fingerprintDigestHex());
        assertEquals(7L, request.bindingVersion().longValue());
    }

    @Test void fingerprintAndVersionAreOptional() {
        SiteProtocolJson.Request request = SiteProtocolJson.parse(
            bytes("{\"siteId\":\"" + SITE + "\",\"keyId\":\"key_a\"}"));
        assertNotNull(request);
        assertNull(request.fingerprintDigestHex());
        assertNull(request.bindingVersion());
    }

    @Test void requiresSiteIdAndKeyId() {
        assertNull(SiteProtocolJson.parse(bytes("{\"keyId\":\"key_a\"}")));
        assertNull(SiteProtocolJson.parse(bytes("{\"siteId\":\"" + SITE + "\"}")));
        assertNull(SiteProtocolJson.parse(bytes("{}")));
    }

    /** An unknown key is the difference between "signature covered it" and "handler honours it". */
    @Test void rejectsUnknownKeys() {
        assertNull(SiteProtocolJson.parse(
            bytes("{\"siteId\":\"" + SITE + "\",\"keyId\":\"k\",\"gameData\":{\"hack\":true}}")));
        assertNull(SiteProtocolJson.parse(
            bytes("{\"siteId\":\"" + SITE + "\",\"keyId\":\"k\",\"allowed\":true}")));
    }

    @Test void rejectsDuplicateKeys() {
        assertNull(SiteProtocolJson.parse(
            bytes("{\"siteId\":\"" + SITE + "\",\"siteId\":\"" + SITE + "\",\"keyId\":\"k\"}")));
        assertNull(SiteProtocolJson.parse(
            bytes("{\"siteId\":\"" + SITE + "\",\"keyId\":\"a\",\"keyId\":\"b\"}")));
        assertNull(SiteProtocolJson.parse(
            bytes("{\"siteId\":\"" + SITE + "\",\"keyId\":\"k\",\"bindingVersion\":1,\"bindingVersion\":2}")));
    }

    @Test void rejectsMalformedIdentifiersAndNumbers() {
        assertNull(SiteProtocolJson.parse(bytes("{\"siteId\":\"not-a-uuid\",\"keyId\":\"k\"}")));
        assertNull(SiteProtocolJson.parse(bytes("{\"siteId\":\"" + SITE + "\",\"keyId\":\"bad key\"}")));
        assertNull(SiteProtocolJson.parse(bytes("{\"siteId\":\"" + SITE + "\",\"keyId\":\"k\",\"fingerprintDigestHex\":\"zz\"}")));
        // odd-length hex is not a digest
        assertNull(SiteProtocolJson.parse(bytes("{\"siteId\":\"" + SITE + "\",\"keyId\":\"k\",\"fingerprintDigestHex\":\"abc\"}")));
        assertNull(SiteProtocolJson.parse(bytes("{\"siteId\":\"" + SITE + "\",\"keyId\":\"k\",\"bindingVersion\":0}")));
        assertNull(SiteProtocolJson.parse(bytes("{\"siteId\":\"" + SITE + "\",\"keyId\":\"k\",\"bindingVersion\":-1}")));
        assertNull(SiteProtocolJson.parse(bytes("{\"siteId\":\"" + SITE + "\",\"keyId\":\"k\",\"bindingVersion\":\"1\"}")));
        assertNull(SiteProtocolJson.parse(bytes("{\"siteId\":\"" + SITE + "\",\"keyId\":42}")));
    }

    @Test void rejectsTrailingBytesAndNonObjectBodies() {
        assertNull(SiteProtocolJson.parse(
            bytes("{\"siteId\":\"" + SITE + "\",\"keyId\":\"k\"} trailing")));
        assertNull(SiteProtocolJson.parse(
            bytes("{\"siteId\":\"" + SITE + "\",\"keyId\":\"k\"}{}")));
        assertNull(SiteProtocolJson.parse(bytes("[]")));
        assertNull(SiteProtocolJson.parse(bytes("\"text\"")));
        assertNull(SiteProtocolJson.parse(new byte[0]));
        assertNull(SiteProtocolJson.parse(null));
    }

    @Test void rejectsOversizedBodies() {
        String padding = "x".repeat(SiteProtocolJson.MAX_BODY_BYTES);
        assertNull(SiteProtocolJson.parse(bytes(
            "{\"siteId\":\"" + SITE + "\",\"keyId\":\"k\",\"fingerprintDigestHex\":\"" + padding + "\"}")));
    }

    @Test void acceptsNestedWhitespaceButNotControlCharactersInStrings() {
        assertNotNull(SiteProtocolJson.parse(bytes(
            " { \"siteId\" : \"" + SITE + "\" , \"keyId\" : \"k\" } ")));
        assertNull(SiteProtocolJson.parse(bytes(
            "{\"siteId\":\"" + SITE + "\",\"keyId\":\"k\u0001\"}")));
        // tab must be escaped inside a string, not literal
        assertNull(SiteProtocolJson.parse(bytes(
            "{\"siteId\":\"" + SITE + "\",\"keyId\":\"k\tk\"}")));
    }

    @Test void refreshAcceptsAllThreeVersionCursors() {
        SiteProtocolJson.RefreshRequest parsed = SiteProtocolJson.parseRefresh(bytes(
            "{\"siteId\":\"" + SITE + "\",\"keyId\":\"k\",\"bindingVersion\":7,"
                + "\"subscriptionVersion\":4,\"tierRevision\":0}"));
        assertNotNull(parsed);
        assertEquals(7L, parsed.bindingVersion().longValue());
        assertEquals(4L, parsed.subscriptionVersion().longValue());
        assertEquals(0L, parsed.tierRevision().longValue(), "an empty catalog legitimately sits at 0");
        assertTrue(parsed.cursorsMatch(7, 4, 0));
        assertFalse(parsed.cursorsMatch(7, 4, 1), "a moved tier revision is a change");
        assertFalse(parsed.cursorsMatch(7, 5, 0), "a moved subscription version is a change");
    }

    @Test void refreshCursorsAreOptionalAndPartialOnesNeverMatch() {
        SiteProtocolJson.RefreshRequest bare = SiteProtocolJson.parseRefresh(bytes(
            "{\"siteId\":\"" + SITE + "\",\"keyId\":\"k\"}"));
        assertNotNull(bare, "a plain refresh must be accepted - the site has nothing to compare yet");
        assertNull(bare.bindingVersion());
        assertNull(bare.subscriptionVersion());
        assertNull(bare.tierRevision());
        assertFalse(bare.cursorsMatch(7, 4, 12), "unknown is not the same as equal");

        SiteProtocolJson.RefreshRequest partial = SiteProtocolJson.parseRefresh(bytes(
            "{\"siteId\":\"" + SITE + "\",\"keyId\":\"k\",\"bindingVersion\":7}"));
        assertNotNull(partial);
        assertFalse(partial.cursorsMatch(7, 4, 12));
    }

    @Test void refreshRejectsMalformedCursorsAndNonCursorKeys() {
        assertNull(SiteProtocolJson.parseRefresh(bytes(
            "{\"siteId\":\"" + SITE + "\",\"keyId\":\"k\",\"bindingVersion\":0}")), "version floor is 1");
        assertNull(SiteProtocolJson.parseRefresh(bytes(
            "{\"siteId\":\"" + SITE + "\",\"keyId\":\"k\",\"subscriptionVersion\":0}")));
        assertNull(SiteProtocolJson.parseRefresh(bytes(
            "{\"siteId\":\"" + SITE + "\",\"keyId\":\"k\",\"tierRevision\":\"12\"}")), "string is not a cursor");
        assertNull(SiteProtocolJson.parseRefresh(bytes(
            "{\"siteId\":\"" + SITE + "\",\"keyId\":\"k\",\"tierRevision\":-1}")), "negatives are not cursors");
        assertNull(SiteProtocolJson.parseRefresh(bytes(
            "{\"siteId\":\"" + SITE + "\",\"keyId\":\"k\",\"tierRevision\":1.0}")), "floats are not cursors");
        assertNull(SiteProtocolJson.parseRefresh(bytes(
            "{\"siteId\":\"" + SITE + "\",\"keyId\":\"k\",\"tierRevision\":12,\"tierRevision\":13}")), "duplicates");
        assertNull(SiteProtocolJson.parseRefresh(bytes(
            "{\"siteId\":\"" + SITE + "\",\"keyId\":\"k\",\"instances\":[]}")), "arrays are not protocol fields");
        // authorize/heartbeat do not learn the refresh-only keys; accepting them there would let a caller
        // smuggle cursors into a route that has no cursor semantics.
        assertNull(SiteProtocolJson.parse(bytes(
            "{\"siteId\":\"" + SITE + "\",\"keyId\":\"k\",\"subscriptionVersion\":4}")));
    }
}
