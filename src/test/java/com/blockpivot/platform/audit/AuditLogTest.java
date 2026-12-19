package com.blockpivot.platform.audit;

import org.junit.jupiter.api.Test;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class AuditLogTest {
    @Test void rejectsSecretBearingMetadataAndRetainsBoundedEntries() {
        var log = new AuditLog(2);
        assertThrows(IllegalArgumentException.class, () -> log.record("a", "s", "card.redeem", "card", "id", "ok", "t", Map.of("cardCode", "do-not-store")));
        assertThrows(IllegalArgumentException.class, () -> log.record("a", "s", "card.redeem", "card", "id", "ok", "t", Map.of("reason_code", "token=leak")));
        log.record("a", "s", "binding.activate", "site", "id", "ok", "t", Map.of("version", "3"));
        log.record("a", "s", "subscription.change", "subscription", "id", "ok", "t", Map.of());
        log.record("a", "s", "tier.update", "tier", "id", "ok", "t", Map.of());
        assertEquals(2, log.snapshot().size());
        assertEquals("tier.update", log.snapshot().get(1).action());
    }
}
