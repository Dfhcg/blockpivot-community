package com.blockpivot.bridge.protocol;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

public final class RollingReplyLimiter {
    private static final Duration WINDOW = Duration.ofHours(1);
    private final Map<String, ArrayDeque<Instant>> events = new HashMap<>();

    public synchronized boolean allow(String relationshipId, boolean group, boolean botAdmin, Instant now) {
        Objects.requireNonNull(relationshipId, "relationshipId");
        Objects.requireNonNull(now, "now");
        ArrayDeque<Instant> queue = events.computeIfAbsent(relationshipId, ignored -> new ArrayDeque<>());
        Instant cutoff = now.minus(WINDOW);
        while (!queue.isEmpty() && !queue.peekFirst().isAfter(cutoff)) queue.removeFirst();
        int limit = group ? (botAdmin ? 50 : 5) : 4;
        if (queue.size() >= limit) return false;
        queue.addLast(now);
        return true;
    }
}
