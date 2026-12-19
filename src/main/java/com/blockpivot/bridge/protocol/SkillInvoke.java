package com.blockpivot.bridge.protocol;

/** Bounded skill invocation envelope. argumentsJson is a bounded JSON document; rollback is never automatic. */
public record SkillInvoke(String schema, String requestId, String skillId, String actorId, String argumentsJson, SkillApproval approval) {
    public SkillInvoke {
        if (!BridgeSchemas.SKILL_INVOKE.equals(schema)) throw new IllegalArgumentException("Invalid skill invoke schema");
        if (requestId == null || requestId.length() > 64 || skillId == null || actorId == null || actorId.length() > 64) throw new IllegalArgumentException("Invalid skill invoke identity");
        if (argumentsJson == null || argumentsJson.length() > 8192) throw new IllegalArgumentException("Invalid arguments");
    }
}
