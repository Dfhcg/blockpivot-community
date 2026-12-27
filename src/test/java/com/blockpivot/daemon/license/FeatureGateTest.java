package com.blockpivot.daemon.license;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import static org.junit.jupiter.api.Assertions.*;

class FeatureGateTest {
    private static LicenseState.Decision active(String plan) {
        return new LicenseState.Decision(LicenseState.Status.ACTIVE, plan, 8,
            Instant.parse("2027-01-01T00:00:00Z"), Instant.parse("2027-01-08T00:00:00Z"), "有效");
    }

    @Test void communityTierOnlyFreeFeatures() {
        var gate = new FeatureGate(active("community"));
        assertTrue(gate.allows(FeatureGate.Feature.FILE_MANAGEMENT));
        assertTrue(gate.allows(FeatureGate.Feature.FRP_TUNNELS));
        assertFalse(gate.allows(FeatureGate.Feature.MOD_TOGGLE));
        assertFalse(gate.allows(FeatureGate.Feature.AI_OPERATIONS));
    }

    @Test void proTierAddsOperationalFeaturesNotBusiness() {
        var gate = new FeatureGate(active("pro"));
        assertTrue(gate.allows(FeatureGate.Feature.MOD_TOGGLE));
        assertTrue(gate.allows(FeatureGate.Feature.ONEBOT_ADAPTER));
        assertFalse(gate.allows(FeatureGate.Feature.AI_OPERATIONS));
        assertFalse(gate.allows(FeatureGate.Feature.ONEBOT_REVERSE_WS));
        assertEquals("business", gate.requiredTierFor(FeatureGate.Feature.AI_OPERATIONS));
    }

    @Test void businessTierUnlocksEverything() {
        var gate = new FeatureGate(active("business"));
        for (FeatureGate.Feature f : FeatureGate.Feature.values()) {
            assertTrue(gate.allows(f), "business should allow " + f);
        }
    }

    @Test void graceKeepsPurchasedTierFeatures() {
        var grace = new LicenseState.Decision(LicenseState.Status.GRACE, "business", 20,
            Instant.parse("2026-01-01T00:00:00Z"), Instant.parse("2026-01-08T00:00:00Z"), "宽限");
        var gate = new FeatureGate(grace);
        assertEquals("business", gate.effectiveTier());
        assertTrue(gate.allows(FeatureGate.Feature.AI_OPERATIONS), "grace keeps full features");
    }

    @Test void communityStatusForcesCommunityRegardlessOfPlan() {
        var downgraded = new LicenseState.Decision(LicenseState.Status.COMMUNITY, "community", 0, null, null, "过期");
        var gate = new FeatureGate(downgraded);
        assertEquals("community", gate.effectiveTier());
        assertFalse(gate.allows(FeatureGate.Feature.MOD_TOGGLE));
    }
}
