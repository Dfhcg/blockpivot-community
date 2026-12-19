package com.blockpivot.bridge.protocol;

import org.junit.jupiter.api.Test;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;

class SkillRegistryTest {
    private static final Instant NOW = Instant.parse("2026-12-15T00:00:00Z");
    @Test void validatesOfflineQuerySectionsAndSkillBoundaries() {
        // The record requires requestId/playerId to match [0-9a-fA-F-]{1,64}; "r"/"p" are rejected by
        // the id check before the section check ever runs, so the assertion below passed for the
        // wrong reason. Use hex ids so the unsupported-section branch is what actually throws.
        assertThrows(IllegalArgumentException.class, () -> new OfflinePlayerdataQuery(BridgeSchemas.OFFLINE_PLAYERDATA_QUERY, "a1", "b2", Set.of("arbitrary")));
        var query = new OfflinePlayerdataQuery(BridgeSchemas.OFFLINE_PLAYERDATA_QUERY, "a1", "b2", Set.of("inventory"));
        assertEquals(1, query.sections().size());
        var registration = new SkillRegistration(BridgeSchemas.SKILL_REGISTER, "world.inspect", "Inspect", "Read-only inspect", "{}", SkillRegistration.Risk.read_only, java.util.List.of(), true);
        var registry = new SkillRegistry();
        registry.register("s", registration, Set.of(BridgeCapabilities.SKILL_REGISTER));
        assertThrows(BridgeProtocolException.class, () -> registry.invoke(new SkillInvoke(BridgeSchemas.SKILL_INVOKE, "r", "world.inspect", "a", "{}", null), "s", Clock.fixed(NOW, ZoneOffset.UTC), (d, i) -> "{}"));
    }
    @Test void highRiskSkillRequiresUnexpiredApproval() {
        var registry = new SkillRegistry();
        var registration = new SkillRegistration(BridgeSchemas.SKILL_REGISTER, "world.risky", "Risky", "High risk", "{}", SkillRegistration.Risk.high_risk, java.util.List.of(), false);
        registry.register("s", registration, Set.of(BridgeCapabilities.SKILL_REGISTER, BridgeCapabilities.SKILL_INVOKE));
        var invoke = new SkillInvoke(BridgeSchemas.SKILL_INVOKE, "r", "world.risky", "a", "{}", new SkillApproval("id", "admin", NOW.minusSeconds(10), NOW.plusSeconds(60)));
        assertEquals("ok", registry.invoke(invoke, "s", Clock.fixed(NOW, ZoneOffset.UTC), (d, i) -> "{}").status());
    }
}
