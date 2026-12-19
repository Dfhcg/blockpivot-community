package com.blockpivot.bridge.protocol;

import org.junit.jupiter.api.Test;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;

class CapabilityGuardTest {
    @Test void requiresExactGrantedCapability() {
        assertDoesNotThrow(() -> CapabilityGuard.require(Set.of(BridgeCapabilities.PLAYER_INVENTORY_READ), BridgeCapabilities.PLAYER_INVENTORY_READ));
        var e = assertThrows(BridgeProtocolException.class, () -> CapabilityGuard.require(Set.of(), BridgeCapabilities.SKILL_INVOKE));
        assertEquals("CAPABILITY_UNAVAILABLE", e.code());
    }
}
