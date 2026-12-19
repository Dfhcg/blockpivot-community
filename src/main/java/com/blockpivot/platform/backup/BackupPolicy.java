package com.blockpivot.platform.backup;

import java.time.Duration;
import java.util.Objects;

public record BackupPolicy(Duration interval, int retentionCount, boolean offsite) {
    public BackupPolicy {
        Objects.requireNonNull(interval, "interval");
        if (interval.isNegative() || retentionCount < 1) throw new IllegalArgumentException("invalid backup policy");
    }

    public static BackupPolicy forTier(Tier tier, Duration requestedInterval, int requestedRetention) {
        Objects.requireNonNull(tier, "tier");
        Objects.requireNonNull(requestedInterval, "requestedInterval");
        Duration min = switch (tier) {
            case FREE -> Duration.ofMinutes(5);
            case PROFESSIONAL -> Duration.ofHours(1);
            case COMMERCIAL -> Duration.ZERO;
        };
        int max = switch (tier) {
            case FREE -> 10;
            case PROFESSIONAL -> 30;
            case COMMERCIAL -> Integer.MAX_VALUE;
        };
        Duration interval = requestedInterval.compareTo(min) < 0 ? min : requestedInterval;
        int retention = Math.min(Math.max(requestedRetention, 1), max);
        return new BackupPolicy(interval, retention, tier != Tier.FREE);
    }

    public enum Tier { FREE, PROFESSIONAL, COMMERCIAL }
}
