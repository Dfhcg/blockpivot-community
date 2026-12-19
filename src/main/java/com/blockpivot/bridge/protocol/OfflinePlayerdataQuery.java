package com.blockpivot.bridge.protocol;

import java.util.Set;

/** Offline playerdata read request for a whitelisted section set. Never accepts file paths or raw NBT. */
public record OfflinePlayerdataQuery(String schema, String requestId, String playerId, Set<String> sections) {
    public static final Set<String> ALLOWED_SECTIONS = Set.of("inventory", "enderStorage", "locationSummary");
    public OfflinePlayerdataQuery {
        if (!BridgeSchemas.OFFLINE_PLAYERDATA_QUERY.equals(schema)) throw new IllegalArgumentException("Invalid offline query schema");
        if (requestId == null || !requestId.matches("[0-9a-fA-F-]{1,64}") || playerId == null || !playerId.matches("[0-9a-fA-F-]{1,64}")) throw new IllegalArgumentException("Invalid player or request id");
        if (sections == null || sections.isEmpty() || sections.size() > 8) throw new IllegalArgumentException("Invalid sections");
        for (String s : sections) if (s == null || !ALLOWED_SECTIONS.contains(s)) throw new IllegalArgumentException("Unsupported section");
        sections = Set.copyOf(sections);
    }
}
