package com.blockpivot.bridge.protocol;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

/** Daemon-issued bounded lease and negotiated capability projection. */
public record HelloResponse(UUID sessionId, Instant serverTime, int heartbeatSeconds, Instant leaseExpiresAt,
                            Set<String> grantedCapabilities, int maxMessageBytes) {
    public HelloResponse {
        if (sessionId == null || serverTime == null || leaseExpiresAt == null || !leaseExpiresAt.isAfter(serverTime)) throw new IllegalArgumentException("Invalid lease timestamps");
        if (heartbeatSeconds < 5 || heartbeatSeconds > 300 || maxMessageBytes < 256 || maxMessageBytes > 65536) throw new IllegalArgumentException("Invalid negotiated limits");
        if (grantedCapabilities == null || grantedCapabilities.size() > 32 || grantedCapabilities.stream().anyMatch(c -> !BridgeCapabilities.allowed(c))) throw new IllegalArgumentException("Invalid granted capabilities");
        grantedCapabilities = Set.copyOf(grantedCapabilities);
    }
}
