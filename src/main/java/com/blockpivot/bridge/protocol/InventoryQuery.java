package com.blockpivot.bridge.protocol;

import java.util.UUID;

public record InventoryQuery(String schema, UUID requestId, UUID playerId, boolean includeEnderStorage) {
    public InventoryQuery {
        if(!BridgeSchemas.INVENTORY_QUERY.equals(schema)||requestId==null||playerId==null)throw new IllegalArgumentException("Invalid inventory query");
    }
}
