package com.blockpivot.platform.api;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PlanEntitlementsTest {
    @Test void freeAndPaidLimitsMatchContract() {
        var free = new PlanEntitlements(PlanEntitlements.Plan.FREE);
        var pro = new PlanEntitlements(PlanEntitlements.Plan.PROFESSIONAL);
        var business = new PlanEntitlements(PlanEntitlements.Plan.COMMERCIAL);
        assertTrue(free.allows(PlanEntitlements.Feature.FILE_MANAGEMENT));
        assertFalse(free.allows(PlanEntitlements.Feature.ONEBOT_ADAPTER));
        assertTrue(pro.allows(PlanEntitlements.Feature.ONEBOT_ADAPTER));
        assertFalse(pro.allows(PlanEntitlements.Feature.ONEBOT_REVERSE_WS));
        assertTrue(business.allows(PlanEntitlements.Feature.ONEBOT_REVERSE_WS));
        assertEquals(2, free.frpTunnelLimit());
        assertEquals(2, free.panelSeatLimit());
        assertEquals(10, free.backupRetentionCount());
        assertEquals(5_000_000_000L, pro.maxUploadFileBytes());
    }
}
