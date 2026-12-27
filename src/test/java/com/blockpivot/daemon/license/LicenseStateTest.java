package com.blockpivot.daemon.license;

import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.time.Instant;
import static org.junit.jupiter.api.Assertions.*;

class LicenseStateTest {
    private static final Instant NOW = Instant.parse("2026-06-01T00:00:00Z");
    private final LicenseState state = new LicenseState();

    private LicenseStore.Activated act(Instant expires) {
        return new LicenseStore.Activated("C1", "pro", 8, expires, NOW.minus(Duration.ofDays(30)));
    }

    @Test void activeWhenUnexpired() {
        var d = state.evaluate(act(NOW.plus(Duration.ofDays(10))), true, LicenseState.Online.DISABLED, null, NOW);
        assertEquals(LicenseState.Status.ACTIVE, d.status());
        assertTrue(d.fullFeatured());
        assertEquals("pro", d.plan());
    }

    @Test void graceWithinSevenDaysAfterExpiry() {
        var d = state.evaluate(act(NOW.minus(Duration.ofDays(3))), true, LicenseState.Online.DISABLED, null, NOW);
        assertEquals(LicenseState.Status.GRACE, d.status());
        assertTrue(d.fullFeatured(), "grace keeps full features");
    }

    @Test void communityWhenGraceExhausted() {
        var d = state.evaluate(act(NOW.minus(Duration.ofDays(8))), true, LicenseState.Online.DISABLED, null, NOW);
        assertEquals(LicenseState.Status.COMMUNITY, d.status());
        assertFalse(d.fullFeatured());
    }

    @Test void noActivationIsCommunity() {
        var d = state.evaluate(null, false, LicenseState.Online.DISABLED, null, NOW);
        assertEquals(LicenseState.Status.COMMUNITY, d.status());
    }

    @Test void tamperedOfflineIsCommunityEvenUnexpired() {
        var d = state.evaluate(act(NOW.plus(Duration.ofDays(10))), false, LicenseState.Online.DISABLED, null, NOW);
        assertEquals(LicenseState.Status.COMMUNITY, d.status());
    }

    @Test void onlineRevocationDowngradesImmediately() {
        var d = state.evaluate(act(NOW.plus(Duration.ofDays(10))), true, LicenseState.Online.INVALID, null, NOW);
        assertEquals(LicenseState.Status.COMMUNITY, d.status(), "online INVALID overrides offline");
    }

    @Test void onlineUnreachableFallsBackToOffline() {
        var d = state.evaluate(act(NOW.plus(Duration.ofDays(10))), true, LicenseState.Online.UNREACHABLE, null, NOW);
        assertEquals(LicenseState.Status.ACTIVE, d.status(), "offline decides when online is unreachable");
    }

    @Test void onlineValidUsesAuthoritativeExpiry() {
        // 离线仍有效，但在线权威过期时间已过（含宽限）→ 应按在线时间降级
        var activated = act(NOW.plus(Duration.ofDays(30)));
        var onlineExpiry = NOW.minus(Duration.ofDays(10));
        var d = state.evaluate(activated, true, LicenseState.Online.VALID, onlineExpiry, NOW);
        assertEquals(LicenseState.Status.COMMUNITY, d.status());
    }
}
