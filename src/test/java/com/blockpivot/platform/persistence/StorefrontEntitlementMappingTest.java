package com.blockpivot.platform.persistence;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;

class StorefrontEntitlementMappingTest {
    private static final Instant NOW = Instant.parse("2026-06-01T00:00:00Z");

    // Mapping is a pure function of (tierCode, expiry); the JDBC shell around it is thin.
    @Test void freeWhenNoRowOrExpired() {
        JdbcStorefrontEntitlementReader.Row absent = null;
        assertEquals(Set.of("files.read", "files.write", "qq.binding", "login.plugin"),
            JdbcStorefrontEntitlementReader.capabilitiesFor(absent, NOW));
        var expired = new JdbcStorefrontEntitlementReader.Row("business", NOW.minusSeconds(1));
        assertEquals(JdbcStorefrontEntitlementReader.TierCode.FREE.capabilities(),
            JdbcStorefrontEntitlementReader.capabilitiesFor(expired, NOW));
        var fresh = new JdbcStorefrontEntitlementReader.Row("business", NOW.plusSeconds(3600));
        assertEquals(JdbcStorefrontEntitlementReader.TierCode.BUSINESS.capabilities(),
            JdbcStorefrontEntitlementReader.capabilitiesFor(fresh, NOW));
    }

    @Test void proAndBusinessCapabilitySetsGrowMonotonically() {
        var pro = JdbcStorefrontEntitlementReader.TierCode.PRO.capabilities();
        var business = JdbcStorefrontEntitlementReader.TierCode.BUSINESS.capabilities();
        assertTrue(business.containsAll(pro), "business tier is a superset of pro");
        assertTrue(pro.contains("onebot.adapter"));
        assertFalse(pro.contains("onebot.reverse_ws"), "reverse WS is commercial-only");
        assertTrue(business.contains("onebot.reverse_ws"));
        assertTrue(business.contains("onebot.markdown"));
    }

    @Test void unknownTierCodeIsRefusedNotGuessed() {
        assertThrows(IllegalStateException.class, () -> JdbcStorefrontEntitlementReader.TierCode.of("ultimate"));
    }

    @Test void rowRecordKeepsTierAndHorizon() {
        var row = new JdbcStorefrontEntitlementReader.Row("pro", NOW);
        assertEquals("pro", row.tierCode());
        assertEquals(NOW, row.expiresAt());
    }
}
