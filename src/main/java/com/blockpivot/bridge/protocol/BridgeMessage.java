package com.blockpivot.bridge.protocol;

import java.time.Instant;
import java.util.UUID;

/** Minimal protocol envelope. Business/commercial authority is deliberately absent. */
public record BridgeMessage(String schema, UUID requestId, Instant sentAt) {
    public BridgeMessage {
        // Segments may not be empty: "bp..test/1" has a stray dot and is not a valid schema name.
        if (schema == null || schema.length() > 96 || !schema.matches("bp\\.[a-z0-9-]+(\\.[a-z0-9-]+)*/[1-9][0-9]*")) throw new IllegalArgumentException("Invalid schema");
        if (requestId == null || sentAt == null) throw new IllegalArgumentException("requestId and sentAt are required");
    }
}
