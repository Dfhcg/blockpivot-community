package com.blockpivot.bridge.protocol;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record InventoryResult(String schema, UUID requestId, UUID playerId, boolean online, Instant capturedAt,
                              List<Slot> items) {
    public record Slot(int slot, PlayerItem item) { public Slot { if(slot<0||slot>255||item==null)throw new IllegalArgumentException("Invalid inventory slot"); } }
    public InventoryResult {
        if(!BridgeSchemas.INVENTORY_RESULT.equals(schema)||requestId==null||playerId==null||capturedAt==null)throw new IllegalArgumentException("Invalid inventory result");
        if(items==null||items.size()>256)throw new IllegalArgumentException("Inventory exceeds protocol limit");items=List.copyOf(items);
    }
}
