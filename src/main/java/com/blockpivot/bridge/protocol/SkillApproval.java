package com.blockpivot.bridge.protocol;

import java.time.Instant;

/** Bounded approval binding for a side-effecting skill invocation. */
public record SkillApproval(String approvalId, String approvedBy, Instant approvedAt, Instant expiresAt) {
    public SkillApproval {
        if (approvalId == null || approvalId.length() > 64 || approvedBy == null || approvedBy.length() > 64) throw new IllegalArgumentException("Invalid approval identity");
        if (approvedAt == null || expiresAt == null || !expiresAt.isAfter(approvedAt)) throw new IllegalArgumentException("Invalid approval times");
    }
}
