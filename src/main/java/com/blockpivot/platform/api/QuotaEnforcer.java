package com.blockpivot.platform.api;

import java.time.Duration;
import java.util.Objects;

public final class QuotaEnforcer {
    public enum Decision { ALLOW, DENY }
    public record Request(long requestedBytes, long currentBytes, long dailyLimit) {
        public Request {
            if (requestedBytes < 0 || currentBytes < 0 || dailyLimit < 0) throw new IllegalArgumentException("negative quota value");
        }
    }

    public Decision upload(Request request) {
        Objects.requireNonNull(request, "request");
        return request.requestedBytes() <= request.dailyLimit() - Math.min(request.currentBytes(), request.dailyLimit())
            ? Decision.ALLOW : Decision.DENY;
    }

    public Decision frpTunnelCount(int current, int requested, PlanEntitlements plan) {
        Objects.requireNonNull(plan, "plan");
        if (current < 0 || requested < 0) throw new IllegalArgumentException("negative tunnel count");
        return requested <= plan.frpTunnelLimit() - Math.min(current, plan.frpTunnelLimit())
            ? Decision.ALLOW : Decision.DENY;
    }

    public Duration minBackupInterval(PlanEntitlements.Plan plan) {
        Objects.requireNonNull(plan, "plan");
        return plan == PlanEntitlements.Plan.FREE ? Duration.ofMinutes(5)
            : plan == PlanEntitlements.Plan.PROFESSIONAL ? Duration.ofHours(1) : Duration.ZERO;
    }
}
