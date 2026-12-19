package com.blockpivot.site;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.blockpivot.platform.session.OfflineDegradation;
import com.blockpivot.platform.session.ProjectionCache;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Reading the cached projection body well enough to degrade on it, and refusing to read it otherwise.
 *
 * <p>The interesting cases are the refusals: a body this type cannot interpret must not turn into "the
 * subscription is fine", because that is the one answer that lets a site keep running commercial
 * capabilities on evidence it never actually read.
 */
class ProjectionSnapshotTest {

    private static final UUID SITE = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID OTHER = UUID.fromString("99999999-9999-4999-8999-999999999999");
    private static final Instant EXPIRES = Instant.parse("2030-01-01T00:00:00Z");
    private static final Instant GRACE = Instant.parse("2030-01-08T00:00:00Z");
    private static final Instant HORIZON = Instant.parse("2030-02-07T00:00:00Z");

    private static String text(String value) {
        return value == null ? "null" : "\"" + value + "\"";
    }

    private static String subscription(String status, Instant expiresAt, Instant graceUntil, Instant readOnlyUntil) {
        return "{\"status\":\"" + status + "\",\"expiresAt\":\"" + expiresAt + "\",\"graceUntil\":"
            + text(graceUntil == null ? null : graceUntil.toString()) + ",\"readOnlyUntil\":"
            + text(readOnlyUntil == null ? null : readOnlyUntil.toString()) + ",\"version\":4}";
    }

    private static String body(int version, String bindingStatus, String subscriptionSection) {
        return "{\"version\":" + version + ",\"siteId\":\"" + SITE + "\",\"binding\":{\"status\":\""
            + bindingStatus + "\",\"version\":7,\"graceDays\":7,\"fingerprintDigestHex\":null},\"subscription\":"
            + subscriptionSection + ",\"tiers\":[]}";
    }

    private static byte[] utf8(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static ProjectionCache.Opened cached(byte[] plaintext) {
        return new ProjectionCache.Opened(new ProjectionCache.Metadata(SITE, 7, 4, 9,
            EXPIRES, EXPIRES.plusSeconds(900), EXPIRES, new byte[32]), plaintext);
    }

    @Test void readsTheFieldsTheSiteActsOn() {
        byte[] body = utf8(body(2, "active", subscription("active", EXPIRES, GRACE, HORIZON)));
        ProjectionSnapshot snapshot = ProjectionSnapshot.parse(body);
        assertNotNull(snapshot, "a well-formed v2 body must parse");
        assertEquals(2, snapshot.version());
        assertEquals(SITE, snapshot.siteId());
        assertEquals("active", snapshot.bindingStatus());
        assertEquals("active", snapshot.subscription().status());
        assertEquals(EXPIRES, snapshot.subscription().expiresAt());
        assertEquals(GRACE, snapshot.subscription().graceUntil());
        assertEquals(HORIZON, snapshot.subscription().readOnlyUntil());
        assertNotNull(snapshot.hint(), "an active subscription must preserve its horizons for offline evaluation");
    }

    /** A platform upgrade may add members; refusing a body over data the site does not read would be self-harm. */
    @Test void ignoresMembersItDoesNotConsume() {
        byte[] body = utf8("{\"version\":2,\"future\":{\"also\":\"fine\"},\"siteId\":\"" + SITE
            + "\",\"binding\":{\"status\":\"active\",\"version\":7,\"graceDays\":7,\"fingerprintDigestHex\":null},"
            + "\"subscription\":" + subscription("active", EXPIRES, GRACE, null) + ",\"tiers\":[]}");
        assertNotNull(ProjectionSnapshot.parse(body));
    }

    @Test void versionOneBodiesRemainReadable() {
        byte[] body = utf8("{\"version\":1,\"siteId\":\"" + SITE + "\",\"binding\":{\"status\":\"active\"},"
            + "\"subscription\":{\"status\":\"active\",\"expiresAt\":\"" + EXPIRES + "\",\"graceUntil\":null,\"version\":4}}");
        ProjectionSnapshot snapshot = ProjectionSnapshot.parse(body);
        assertNotNull(snapshot, "a cache written before the horizon column must still degrade on its own terms");
        assertEquals(1, snapshot.version());
        assertNull(snapshot.subscription().readOnlyUntil());
    }

    /** A v2 body that omits the field is a shape violation, not an absent horizon. */
    @Test void versionTwoBodiesMustStateTheHorizonField() {
        byte[] body = utf8("{\"version\":2,\"siteId\":\"" + SITE + "\",\"binding\":{\"status\":\"active\"},"
            + "\"subscription\":{\"status\":\"active\",\"expiresAt\":\"" + EXPIRES + "\",\"graceUntil\":null,\"version\":4}}");
        assertNull(ProjectionSnapshot.parse(body), "a v2 body without readOnlyUntil is not the shape it claims");
    }

    @Test void unusableBodiesParseToNull() {
        for (byte[] body : new byte[][]{
            null,
            new byte[0],
            utf8("not json"),
            utf8("{\"version\":2,"),
            utf8("{\"version\":3,\"siteId\":\"" + SITE + "\",\"binding\":{\"status\":\"active\"},\"subscription\":null}"),
            utf8(body(2, "active", subscription("active", EXPIRES, GRACE, HORIZON)).replace(
                "\"siteId\":\"" + SITE + "\"", "\"siteId\":\"nope\"")),
            utf8(body(2, "active", subscription("active", EXPIRES, GRACE, HORIZON)).replace(
                "\"siteId\":\"" + SITE + "\",", "")),
            utf8(body(2, "borrowed", subscription("active", EXPIRES, GRACE, HORIZON))),
            utf8(body(2, "active", subscription("refunded", EXPIRES, GRACE, HORIZON))),
            utf8(body(2, "active", subscription("active", EXPIRES, GRACE, HORIZON).replace(
                "\"expiresAt\":\"" + EXPIRES + "\"", "\"expiresAt\":\"yesterday\""))),
            utf8(body(2, "active", subscription("active", EXPIRES, GRACE, HORIZON).replace(
                "\"graceUntil\":\"" + GRACE + "\"", "\"graceUntil\":7"))),
            utf8(body(2, "active", subscription("grace", EXPIRES, null, null))),
            utf8(body(2, "active", subscription("read_only", EXPIRES, null, null))),
            utf8(body(2, "active", subscription("read_only", EXPIRES, null, EXPIRES.minusSeconds(60)))),
            utf8("{\"version\":\"2\",\"siteId\":\"" + SITE + "\",\"binding\":{\"status\":\"active\"},\"subscription\":null}"),
            utf8("[1,2,3]"),
            utf8(body(2, "active", "\"a string\"")),
            // JsonValues rejects duplicate members, so a body that names subscription twice cannot smuggle a second row.
            utf8(body(2, "active", subscription("active", EXPIRES, GRACE, HORIZON)).replace(
                "\"tiers\":[]", "\"tiers\":[],\"subscription\":null"))}) {
            assertNull(ProjectionSnapshot.parse(body), "must not parse: "
                + (body == null ? "null" : new String(body, StandardCharsets.UTF_8)));
        }
    }

    @Test void expiredSubscriptionBecomesAHorizonTheEvaluatorCanUse() {
        byte[] body = utf8(body(2, "active", subscription("active", EXPIRES, GRACE, HORIZON)));
        OfflineDegradation.SubscriptionHint hint = ProjectionSnapshot.parse(body).hint();
        assertNotNull(hint);
        assertEquals(EXPIRES, hint.expiresAt());
        assertEquals(GRACE, hint.graceUntil());
        assertEquals(HORIZON, hint.readOnlyUntil());
        assertEquals(OfflineDegradation.Verdict.ACTIVE, hint.floor());
        // And the evaluator acts on it: long after the horizon the site is locked even though it talked to
        // the platform a minute ago.
        assertEquals(OfflineDegradation.Verdict.LOCKED, OfflineDegradation.evaluate(
            new OfflineDegradation.Inputs(HORIZON.plusSeconds(60), HORIZON.plusSeconds(90_000),
                HORIZON.plusSeconds(120), null, true, true),
            OfflineDegradation.DEFAULT_POLICY, hint));
    }

    @Test void bindingAndSubscriptionStatusesSetTheFloor() {
        assertEquals(OfflineDegradation.Verdict.READ_ONLY,
            ProjectionSnapshot.parse(utf8(body(2, "suspended", subscription("active",
                EXPIRES.plusSeconds(86_400 * 365), null, null)))).hint().floor());
        assertEquals(OfflineDegradation.Verdict.READ_ONLY,
            ProjectionSnapshot.parse(utf8(body(2, "pending", subscription("active",
                EXPIRES.plusSeconds(86_400 * 365), null, null)))).hint().floor(),
            "a never-activated binding grants nothing, offline or not");
        assertEquals(OfflineDegradation.Verdict.LOCKED,
            ProjectionSnapshot.parse(utf8(body(2, "revoked", subscription("active",
                EXPIRES.plusSeconds(86_400 * 365), null, null)))).hint().floor());
        assertEquals(OfflineDegradation.Verdict.LOCKED,
            ProjectionSnapshot.parse(utf8(body(2, "active", subscription("cancelled",
                EXPIRES.plusSeconds(86_400 * 365), null, null)))).hint().floor());
        assertEquals(OfflineDegradation.Verdict.LOCKED,
            ProjectionSnapshot.parse(utf8(body(2, "active", subscription("locked",
                EXPIRES.plusSeconds(86_400 * 365), null, null)))).hint().floor());
    }

    @Test void aRevokedBindingWithoutAnySubscriptionStillLocks() {
        ProjectionSnapshot snapshot = ProjectionSnapshot.parse(utf8(body(2, "revoked", "null")));
        assertNotNull(snapshot, "\"no subscription\" is a legitimate projection");
        assertNull(snapshot.subscription());
        OfflineDegradation.SubscriptionHint hint = snapshot.hint();
        assertNotNull(hint, "the revocation alone is a statement");
        assertNull(hint.expiresAt());
        assertEquals(OfflineDegradation.Verdict.LOCKED, hint.floor());
        assertEquals(OfflineDegradation.Verdict.LOCKED, OfflineDegradation.evaluate(
            new OfflineDegradation.Inputs(EXPIRES, EXPIRES.plusSeconds(900), EXPIRES.plusSeconds(30),
                null, true, true), OfflineDegradation.DEFAULT_POLICY, hint),
            "a fresh heartbeat cannot un-revoke a binding the platform revoked");
    }

    @Test void anActiveBindingWithoutASubscriptionSaysNothing() {
        ProjectionSnapshot snapshot = ProjectionSnapshot.parse(utf8(body(2, "active", "null")));
        assertNull(snapshot.hint());
        assertEquals(OfflineDegradation.Verdict.ACTIVE, OfflineDegradation.evaluate(
            new OfflineDegradation.Inputs(EXPIRES, EXPIRES.plusSeconds(900), EXPIRES.plusSeconds(30),
                null, true, true), OfflineDegradation.DEFAULT_POLICY, snapshot.hint()));
    }

    @Test void hintSourceRefusesForeignAndUnreadableCaches() throws Exception {
        OfflineDegradation.HintSource source = ProjectionSnapshot.hintSource(SITE);
        assertNotNull(source.hint(cached(utf8(body(2, "active",
            subscription("active", EXPIRES.plusSeconds(86_400 * 30), null, null))))),
            "an active subscription must preserve its expiry for offline evaluation");
        assertEquals(EXPIRES, source.hint(cached(utf8(body(2, "active",
            subscription("active", EXPIRES, GRACE, HORIZON))))).expiresAt());

        OfflineDegradation.HintSource forOtherSite = ProjectionSnapshot.hintSource(OTHER);
        assertThrows(IllegalStateException.class, () -> forOtherSite.hint(cached(utf8(body(2, "active",
            subscription("active", EXPIRES, GRACE, HORIZON))))), "a body naming another site is not this site's evidence");
        assertThrows(IllegalStateException.class, () -> source.hint(cached(utf8("junk"))));
        assertThrows(IllegalStateException.class, () -> source.hint(null));
        assertThrows(IllegalArgumentException.class, () -> ProjectionSnapshot.hintSource(null));
    }

    @Test void recordsRejectInvalidConstruction() {
        assertThrows(IllegalArgumentException.class, () -> new ProjectionSnapshot(3, SITE, "active", null));
        assertThrows(IllegalArgumentException.class, () -> new ProjectionSnapshot(2, null, "active", null));
        assertThrows(IllegalArgumentException.class, () -> new ProjectionSnapshot(2, SITE, "unknown", null));
        assertThrows(IllegalArgumentException.class, () -> new ProjectionSnapshot.Subscription(
            "read_only", EXPIRES, null, null));
        assertThrows(IllegalArgumentException.class, () -> new ProjectionSnapshot.Subscription(
            "active", EXPIRES, GRACE, EXPIRES.minusSeconds(60)));
        assertThrows(IllegalArgumentException.class, () -> new ProjectionSnapshot.Subscription(
            "active", null, null, null));
    }
}
