package com.blockpivot.bridge.protocol;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

public final class OfficialMessageDeduplicator {
    private static final Duration RETENTION = Duration.ofHours(24);
    private final ConcurrentHashMap<Key, Instant> seen = new ConcurrentHashMap<>();

    public boolean firstDelivery(String officialId, Instant timestamp, Instant now) {
        Objects.requireNonNull(officialId, "officialId");
        Objects.requireNonNull(timestamp, "timestamp");
        Objects.requireNonNull(now, "now");
        seen.entrySet().removeIf(entry -> !entry.getValue().plus(RETENTION).isAfter(now));
        return seen.putIfAbsent(new Key(officialId, timestamp), now) == null;
    }

    private record Key(String id, Instant timestamp) {}
}
