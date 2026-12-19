package com.blockpivot.bridge.protocol;

import java.time.Instant;
import java.util.List;

/** Bounded read-only projection of offline player data; raw NBT is never exposed. */
public record OfflinePlayerdataResult(String schema, String requestId, String playerId, boolean online,
                                       String sourceVersion, Instant capturedAt, List<PlayerItem> inventory,
                                       String locationSummary) {
    public OfflinePlayerdataResult {
        if (!BridgeSchemas.OFFLINE_PLAYERDATA_RESULT.equals(schema)) throw new IllegalArgumentException("Invalid offline result schema");
        if (requestId == null || playerId == null || sourceVersion == null || sourceVersion.length() > 128 || capturedAt == null) throw new IllegalArgumentException("Invalid offline result fields");
        if (inventory == null || inventory.size() > 256) throw new IllegalArgumentException("Inventory exceeds protocol limit");
        if (locationSummary != null && locationSummary.length() > 512) throw new IllegalArgumentException("Location summary too long");
        inventory = List.copyOf(inventory);
    }
}
