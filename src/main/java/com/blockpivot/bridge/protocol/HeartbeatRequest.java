package com.blockpivot.bridge.protocol;

import java.time.Instant;
import java.util.UUID;

/** Monotonic heartbeat counter; contains no player/game state or commercial fields. */
public record HeartbeatRequest(String schema,UUID sessionId,long counter,String capabilityDigest,Instant sentAt){
    public HeartbeatRequest{if(!BridgeSchemas.HEARTBEAT.equals(schema)||sessionId==null||counter<1||sentAt==null)throw new IllegalArgumentException("Invalid heartbeat");if(capabilityDigest==null||!capabilityDigest.matches("[0-9a-f]{64}"))throw new IllegalArgumentException("Invalid capability digest");}
}
