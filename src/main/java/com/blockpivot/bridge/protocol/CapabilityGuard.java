package com.blockpivot.bridge.protocol;

import java.util.HashSet;
import java.util.Set;

/** Server-side authorization check for bridge operations; never trusts plugin-declared capabilities alone. */
public final class CapabilityGuard {
    private CapabilityGuard() { }

    /** Throws BridgeProtocolException("CAPABILITY_UNAVAILABLE") when the granted set lacks the required capability. */
    public static void require(Set<String> granted, String capability) {
        if (capability == null || !BridgeCapabilities.allowed(capability)) throw new IllegalArgumentException("Unknown capability");
        if (granted == null || !new HashSet<>(granted).contains(capability)) {
            throw new BridgeProtocolException("CAPABILITY_UNAVAILABLE", "Capability is not granted for this session");
        }
    }
}
