package com.blockpivot.platform.session;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Offline degradation per contract §6, including the phase-6 correction that an expired projection
 * restricts a site to GRACE rather than READ_ONLY, and that the last known subscription can be the
 * stricter of the two clocks.
 */
class OfflineDegradationTest {
    private static final Instant T0 = Instant.parse("2030-01-01T00:00:00Z");
    private static final OfflineDegradation.Policy POLICY = OfflineDegradation.DEFAULT_POLICY;

    private static OfflineDegradation.Inputs inputs(Instant now, boolean synced, boolean intact,
                                                    Instant last, Instant validUntil) {
        return new OfflineDegradation.Inputs(last, validUntil, now, null, intact, synced);
    }

    private static OfflineDegradation.Verdict verdictAt(Instant now,
                                                        OfflineDegradation.SubscriptionHint hint) {
        return OfflineDegradation.evaluate(inputs(now, true, true, T0, T0.plusSeconds(900)), POLICY, hint);
    }

    @Test void activeWithinHeartbeat() {
        assertEquals(OfflineDegradation.Verdict.ACTIVE,
            OfflineDegradation.evaluate(inputs(T0, true, true, T0, T0.plusSeconds(900)), POLICY));
        assertTrue(OfflineDegradation.grantsCommercialCapabilities(OfflineDegradation.Verdict.ACTIVE));
    }

    /**
     * The corrected half of the timeline: a stale projection means the cached answer is no longer current
     * (restrict it), not that the site has run out of disconnect grace (which is 72 hours away). A short
     * network fault must not take console access away from a site with a paid, unexpired subscription.
     */
    @Test void projectionExpiryRestrictsToGraceRatherThanSkippingToReadOnly() {
        assertEquals(OfflineDegradation.Verdict.GRACE,
            OfflineDegradation.evaluate(inputs(T0.plusSeconds(600), true, true, T0, T0.plusSeconds(900)), POLICY),
            "heartbeat due");
        assertEquals(OfflineDegradation.Verdict.GRACE,
            OfflineDegradation.evaluate(inputs(T0.plusSeconds(901), true, true, T0, T0.plusSeconds(900)), POLICY),
            "projection expired, disconnect grace still open");
        assertEquals(OfflineDegradation.Verdict.GRACE,
            OfflineDegradation.evaluate(inputs(T0.plus(Duration.ofHours(71)), true, true, T0, T0.plusSeconds(900)), POLICY),
            "one hour before the grace boundary the site is still in grace");
        assertFalse(OfflineDegradation.grantsCommercialCapabilities(OfflineDegradation.Verdict.GRACE),
            "grace never grants commercial capability changes");
    }

    @Test void disconnectGraceThenLocked() {
        assertEquals(OfflineDegradation.Verdict.READ_ONLY,
            OfflineDegradation.evaluate(inputs(T0.plus(Duration.ofHours(72)), true, true, T0, T0.plusSeconds(900)), POLICY));
        assertEquals(OfflineDegradation.Verdict.LOCKED,
            OfflineDegradation.evaluate(inputs(T0.plus(Duration.ofDays(30)), true, true, T0, T0.plusSeconds(900)), POLICY));
        assertEquals(OfflineDegradation.Verdict.LOCKED,
            OfflineDegradation.evaluate(inputs(T0.plus(Duration.ofDays(400)), true, true, T0, T0.plusSeconds(900)), POLICY),
            "a long outage does not cycle back to read-only");
    }

    @Test void missingCacheRollbackAndClockDriftAreStrict() {
        assertEquals(OfflineDegradation.Verdict.CONSERVATIVE,
            OfflineDegradation.evaluate(inputs(T0, false, true, T0, T0.plusSeconds(900)), POLICY));
        assertEquals(OfflineDegradation.Verdict.CONSERVATIVE,
            OfflineDegradation.evaluate(inputs(T0, true, false, T0, T0.plusSeconds(900)), POLICY));
        var rolledBack = new OfflineDegradation.Inputs(T0, T0.plusSeconds(900), T0.plusSeconds(60),
            T0.plusSeconds(600), true, true);
        assertEquals(OfflineDegradation.Verdict.CLOCK_ROLLBACK, OfflineDegradation.evaluate(rolledBack, POLICY));
        // The same fail-closed verdicts have to survive a hint that looks permissive.
        OfflineDegradation.SubscriptionHint fresh = new OfflineDegradation.SubscriptionHint(
            T0.plus(Duration.ofDays(30)), null, null, OfflineDegradation.Verdict.ACTIVE);
        assertEquals(OfflineDegradation.Verdict.CONSERVATIVE,
            OfflineDegradation.evaluate(inputs(T0, true, false, T0, T0.plusSeconds(900)), POLICY, fresh),
            "a broken cache is not forgiven by an unexpired subscription");
        assertEquals(OfflineDegradation.Verdict.CLOCK_ROLLBACK,
            OfflineDegradation.evaluate(rolledBack, POLICY, fresh));
    }

    /** The subscription clock can be stricter than the connection clock, and only ever stricter. */
    @Test void expiredSubscriptionOverridesAnOpenDisconnectGrace() {
        var hint = new OfflineDegradation.SubscriptionHint(
            T0, T0.plus(Duration.ofHours(1)), T0.plus(Duration.ofHours(25)), OfflineDegradation.Verdict.ACTIVE);
        assertEquals(OfflineDegradation.Verdict.GRACE, verdictAt(T0.plusSeconds(60), hint),
            "expired but inside the stored grace window");
        assertEquals(OfflineDegradation.Verdict.READ_ONLY, verdictAt(T0.plus(Duration.ofHours(2)), hint),
            "grace window elapsed, read-only horizon not");
        assertEquals(OfflineDegradation.Verdict.LOCKED, verdictAt(T0.plus(Duration.ofHours(26)), hint),
            "past the read-only horizon the site is locked, while disconnect grace would still allow read-only");
        assertEquals(OfflineDegradation.Verdict.ACTIVE,
            OfflineDegradation.evaluate(inputs(T0.minusSeconds(1), true, true, T0.minusSeconds(1),
                T0.plusSeconds(899)), POLICY, hint),
            "positive control: before expiry the hint changes nothing");
    }

    @Test void expiredWithoutHorizonsIsLockedRatherThanUnknown() {
        var noHorizons = new OfflineDegradation.SubscriptionHint(T0, null, null, OfflineDegradation.Verdict.ACTIVE);
        assertEquals(OfflineDegradation.Verdict.LOCKED, verdictAt(T0.plusSeconds(60), noHorizons),
            "expired with no grace and no read-only horizon cannot be read as 'still fine'");
        var graceOnly = new OfflineDegradation.SubscriptionHint(T0, T0.plus(Duration.ofHours(1)), null,
            OfflineDegradation.Verdict.ACTIVE);
        assertEquals(OfflineDegradation.Verdict.LOCKED, verdictAt(T0.plus(Duration.ofHours(2)), graceOnly),
            "after grace with no stated read-only horizon the site stops rather than guesses");
    }

    /** "The platform's last word was hold or stop" is not something elapsed offline time can undo. */
    @Test void floorsSurviveAFreshContactAndAnUnexpiredSubscription() {
        Instant far = T0.plus(Duration.ofDays(365));
        assertEquals(OfflineDegradation.Verdict.READ_ONLY,
            verdictAt(T0, new OfflineDegradation.SubscriptionHint(far, null, null, OfflineDegradation.Verdict.READ_ONLY)),
            "a suspended binding holds at read-only even seconds after a successful heartbeat");
        assertEquals(OfflineDegradation.Verdict.LOCKED,
            verdictAt(T0, new OfflineDegradation.SubscriptionHint(far, null, null, OfflineDegradation.Verdict.LOCKED)),
            "a revoked binding or cancelled subscription cannot be unlocked by reconnecting");
        assertEquals(OfflineDegradation.Verdict.LOCKED,
            verdictAt(T0.plus(Duration.ofHours(73)),
                new OfflineDegradation.SubscriptionHint(far, null, null, OfflineDegradation.Verdict.LOCKED)),
            "the floor also wins over the connection timeline");
    }

    @Test void hintWithoutSubscriptionDataLeavesTheTimelineAlone() {
        var floorOnly = new OfflineDegradation.SubscriptionHint(null, null, null, OfflineDegradation.Verdict.ACTIVE);
        assertEquals(OfflineDegradation.Verdict.ACTIVE, verdictAt(T0, floorOnly));
        assertEquals(OfflineDegradation.Verdict.GRACE,
            OfflineDegradation.evaluate(inputs(T0.plusSeconds(901), true, true, T0, T0.plusSeconds(900)), POLICY, floorOnly),
            "no subscription row means no entitlement constraint, not a free pass");
    }

    @Test void hintRejectsInconsistentDataAndNonFloorVerdicts() {
        assertThrows(IllegalArgumentException.class, () -> new OfflineDegradation.SubscriptionHint(
            T0, T0.minusSeconds(1), null, OfflineDegradation.Verdict.ACTIVE), "grace ending before expiry");
        assertThrows(IllegalArgumentException.class, () -> new OfflineDegradation.SubscriptionHint(
            T0, null, T0.minusSeconds(1), OfflineDegradation.Verdict.ACTIVE), "horizon before expiry");
        assertThrows(IllegalArgumentException.class, () -> new OfflineDegradation.SubscriptionHint(
            null, T0, null, OfflineDegradation.Verdict.ACTIVE), "a horizon needs an expiry to be relative to");
        assertThrows(IllegalArgumentException.class, () -> new OfflineDegradation.SubscriptionHint(
            T0, null, null, OfflineDegradation.Verdict.CONSERVATIVE), "a floor must be a commercial state");
        assertThrows(IllegalArgumentException.class, () -> new OfflineDegradation.SubscriptionHint(
            T0, null, null, OfflineDegradation.Verdict.GRACE), "grace is a window, not a floor");
        assertEquals(OfflineDegradation.Verdict.ACTIVE,
            new OfflineDegradation.SubscriptionHint(T0, null, null, null).floor(), "null floor means no floor");
    }

    @Test void stricterOrdersTheCommercialLadderAndKeepsSpecialsLast() {
        assertEquals(OfflineDegradation.Verdict.LOCKED,
            OfflineDegradation.stricter(OfflineDegradation.Verdict.READ_ONLY, OfflineDegradation.Verdict.LOCKED));
        assertEquals(OfflineDegradation.Verdict.LOCKED,
            OfflineDegradation.stricter(OfflineDegradation.Verdict.LOCKED, OfflineDegradation.Verdict.GRACE));
        assertEquals(OfflineDegradation.Verdict.CONSERVATIVE,
            OfflineDegradation.stricter(OfflineDegradation.Verdict.ACTIVE, OfflineDegradation.Verdict.CONSERVATIVE));
        assertEquals(OfflineDegradation.Verdict.CLOCK_ROLLBACK,
            OfflineDegradation.stricter(OfflineDegradation.Verdict.CLOCK_ROLLBACK, OfflineDegradation.Verdict.LOCKED));
        assertEquals(OfflineDegradation.Verdict.GRACE,
            OfflineDegradation.stricter(OfflineDegradation.Verdict.GRACE, OfflineDegradation.Verdict.GRACE));
    }

    @Test void projectionCacheRoundTripAndTamperFailClosed() throws Exception {
        byte[] key = new byte[32];
        for (int i = 0; i < key.length; i++) key[i] = (byte) (i + 1);
        UUID site = UUID.randomUUID();
        var metadata = new ProjectionCache.Metadata(site, 3, 7, 2, T0, T0.plusSeconds(900), T0, new byte[32]);
        byte[] blob = ProjectionCache.seal(key, metadata, new byte[]{1, 2, 3, 4});
        var opened = ProjectionCache.unseal(key, blob, metadata);
        assertTrue(opened != null);
        assertArrayEquals(new byte[]{1, 2, 3, 4}, opened.plaintext());
        blob[blob.length - 1] ^= 1;
        assertNull(ProjectionCache.unseal(key, blob, metadata));
        // Rollback guard never accepts a lower recorded version.
        var lower = new ProjectionCache.Metadata(site, 3, 6, 2, T0, T0.plusSeconds(900), T0, new byte[32]);
        assertTrue(ProjectionCache.isRollback(metadata, lower));
        assertFalse(ProjectionCache.isRollback(metadata, metadata));
    }
}
