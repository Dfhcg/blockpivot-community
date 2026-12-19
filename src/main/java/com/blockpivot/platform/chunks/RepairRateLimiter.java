package com.blockpivot.platform.chunks;

import java.util.Objects;

/** Tiered repair throughput policy: free is deliberately slow. */
public final class RepairRateLimiter {
    public enum Tier { FREE, PROFESSIONAL, COMMERCIAL }
    public record Policy(int workers, int regionLimit, double refillPerSecond) {
        public Policy {
            if (workers < 1 || regionLimit < 1 || refillPerSecond <= 0) throw new IllegalArgumentException("invalid repair policy");
        }
    }

    public Policy policyFor(Tier tier, int cpuCores) {
        Objects.requireNonNull(tier, "tier");
        if (cpuCores < 1) throw new IllegalArgumentException("cpuCores must be positive");
        return switch (tier) {
            case FREE -> new Policy(1, 1, 0.25);
            case PROFESSIONAL -> new Policy(Math.max(1, cpuCores - 1), Integer.MAX_VALUE, 20.0);
            case COMMERCIAL -> new Policy(Integer.MAX_VALUE, Integer.MAX_VALUE, Double.MAX_VALUE);
        };
    }
}
