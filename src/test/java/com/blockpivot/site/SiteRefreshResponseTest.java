package com.blockpivot.site;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Strictness of the site-side refresh parser. This type is the last place a platform response is turned
 * into values the cache will trust, so every case where it must refuse rather than guess is asserted -
 * including the cases where refusing is the *less* convenient answer.
 */
class SiteRefreshResponseTest {

    private static final String SITE = "11111111-1111-4111-8111-111111111111";
    private static final String SIGNATURE = "ab".repeat(32);
    private static final String PROJECTION =
        Base64.getUrlEncoder().withoutPadding().encodeToString("{\"version\":1}".getBytes(StandardCharsets.UTF_8));

    /** Builds a well-formed authorized payload; each test mutates exactly one field. */
    private static String payload(String extra) {
        return "{\"data\":{\"authorized\":true,\"status\":\"active\",\"notChanged\":false,"
            + "\"etag\":\"\\\"deadbeef\\\"\",\"siteId\":\"" + SITE + "\","
            + "\"bindingVersion\":7,\"subscriptionVersion\":4,\"tierRevision\":12,"
            + "\"fetchedAt\":\"2026-12-17T05:00:00Z\",\"validUntil\":\"2026-12-17T05:15:00Z\","
            + "\"serverTime\":\"2026-12-17T05:00:00Z\",\"sourceSignature\":\"" + SIGNATURE + "\","
            + "\"projection\":\"" + PROJECTION + "\"" + (extra == null ? "" : "," + extra) + "},"
            + "\"traceId\":\"" + UUID.randomUUID() + "\"}";
    }

    private static SiteRefreshResponse parse(String json) {
        return SiteRefreshResponse.parse(json.getBytes(StandardCharsets.UTF_8));
    }

    @Test void parsesAWellFormedPayloadAndCopiesArrays() {
        SiteRefreshResponse parsed = parse(payload(null));
        assertNotNull(parsed, "the reference payload must parse");
        assertTrue(parsed.authorized());
        assertEquals("active", parsed.status());
        assertEquals(UUID.fromString(SITE), parsed.siteId());
        assertEquals(7L, parsed.bindingVersion());
        assertEquals(4L, parsed.subscriptionVersion());
        assertEquals(12L, parsed.tierRevision());
        assertEquals("2026-12-17T05:15:00Z", parsed.validUntil().toString());
        assertEquals(32, parsed.sourceSignature().length);
        assertEquals("{\"version\":1}", new String(parsed.projection(), StandardCharsets.UTF_8));
        byte[] first = parsed.projection();
        first[0] = (byte) 'X';
        assertEquals("{", new String(parsed.projection(), StandardCharsets.UTF_8).substring(0, 1),
            "mutating a returned array must not corrupt the cached copy");
    }

    @Test void unauthorizedPayloadIsARefusalWithoutMetadata() {
        SiteRefreshResponse refusal = parse("{\"data\":{\"authorized\":false,\"status\":\"suspended\","
            + "\"serverTime\":1769999999,\"bindingVersion\":2},\"traceId\":\"" + SITE + "\"}");
        assertNotNull(refusal);
        assertFalse(refusal.authorized());
        assertEquals("suspended", refusal.status());
        assertNull(refusal.projection());
        assertNull(refusal.sourceSignature());
    }

    @Test void refusesWhenProtocolFieldsAreMissingOrWronglyTyped() {
        assertNull(parse("{\"data\":{\"authorized\":true},\"traceId\":\"x\"}"), "no status");
        assertNull(parse("{\"traceId\":\"x\"}"), "no data object");
        assertNull(parse("{\"data\":\"flat\"}"), "data must be an object");
        assertNull(parse("{\"data\":{\"authorized\":\"true\",\"status\":\"active\"}}"),
            "a stringified boolean is not a boolean");
        for (String missing : new String[]{"\"bindingVersion\"", "\"subscriptionVersion\"", "\"tierRevision\"",
            "\"fetchedAt\"", "\"validUntil\"", "\"serverTime\"", "\"sourceSignature\"", "\"etag\"", "\"siteId\""}) {
            String json = payload(null).replace(missing, "\"unused_" + missing.substring(1, missing.length() - 1) + "\"");
            assertNull(parse(json), "removing " + missing + " must invalidate the payload");
        }
    }

    @Test void refusesValuesOutsideTheCacheFloors() {
        assertNull(parse(payload(null).replace("\"bindingVersion\":7", "\"bindingVersion\":0")));
        assertNull(parse(payload(null).replace("\"subscriptionVersion\":4", "\"subscriptionVersion\":0")));
        assertNull(parse(payload(null).replace("\"tierRevision\":12", "\"tierRevision\":-3")));
        assertNull(parse(payload(null).replace("\"siteId\":\"" + SITE + "\"", "\"siteId\":\"not-a-uuid\"")));
        assertNull(parse(payload(null).replace("\"sourceSignature\":\"" + SIGNATURE + "\"",
            "\"sourceSignature\":\"abcd\"")), "a truncated MAC must not be accepted");
        assertNull(parse(payload(null).replace("\"sourceSignature\":\"" + SIGNATURE + "\"",
            "\"sourceSignature\":\"" + "zz".repeat(32) + "\"")), "non-hex must not be accepted");
        assertNull(parse(payload(null).replace("\"validUntil\":\"2026-12-17T05:15:00Z\"",
            "\"validUntil\":\"2026-12-17T05:00:00Z\"")), "zero-length validity is not a projection");
        assertNull(parse(payload(null).replace("\"validUntil\":\"2026-12-17T05:15:00Z\"",
            "\"validUntil\":\"yesterday\"")), "unparsable instants must fail closed");
        assertNull(parse(payload(null).replace("\"validUntil\":\"2026-12-17T05:15:00Z\"",
            "\"validUntil\":\"2036-12-17T05:15:00Z\"")), "a decade-long window is not this protocol's");
    }

    @Test void notChangedAndContentAreMutuallyExclusive() {
        SiteRefreshResponse unchanged = parse(payload(null)
            .replace("\"notChanged\":false", "\"notChanged\":true")
            .replace("\"projection\":\"" + PROJECTION + "\"", "\"unused\":\"x\""));
        assertNotNull(unchanged, "an unchanged projection legitimately carries no content");
        assertTrue(unchanged.notChanged());
        assertNull(unchanged.projection());

        assertNull(parse(payload(null).replace("\"notChanged\":false", "\"notChanged\":true")),
            "the platform promises to omit content when nothing changed; both present is a protocol error");
    }

    @Test void ignoresUnknownFlatFieldsButNotStructuralDeviation() {
        // Forward compatibility: a new scalar field must not brick an older site.
        SiteRefreshResponse parsed = parse(payload("\"newField\":\"future\""));
        assertNotNull(parsed, "unknown scalar members are ignored");
        // And the underlying reader still refuses the things that would make ignoring unsafe.
        assertNull(parse(payload(null) + "trailing"));
        assertNull(parse(payload(null).replace("\"status\":\"active\"", "\"status\":\"active\",\"status\":\"x\"")));
        assertTrue(parsed.bindingVersion() > 0, "positive control that the extended payload still parsed fully");
    }
}
