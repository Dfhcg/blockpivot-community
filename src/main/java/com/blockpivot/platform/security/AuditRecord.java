package com.blockpivot.platform.security;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;

public record AuditRecord(String actorId, String sourceIp, String action, String target,
                          Map<String, String> parameterSummary, Instant occurredAt,
                          String result, String rollbackToken) {
    public AuditRecord {
        Objects.requireNonNull(actorId, "actorId");
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(occurredAt, "occurredAt");
        Objects.requireNonNull(result, "result");
        parameterSummary = Map.copyOf(parameterSummary == null ? Map.of() : parameterSummary);
        if (sourceIp != null && sourceIp.length() > 64) throw new IllegalArgumentException("sourceIp too long");
    }
}
