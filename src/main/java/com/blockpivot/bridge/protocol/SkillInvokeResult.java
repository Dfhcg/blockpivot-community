package com.blockpivot.bridge.protocol;

/** Loader-neutral skill execution result with bounded output and optional single-use rollback token. */
public record SkillInvokeResult(String schema, String requestId, String status, String resultJson, String auditId, String rollbackToken) {
    public SkillInvokeResult {
        if (!BridgeSchemas.SKILL_RESULT.equals(schema)) throw new IllegalArgumentException("Invalid skill result schema");
        if (requestId == null || status == null || auditId == null || resultJson == null || resultJson.length() > 16384) throw new IllegalArgumentException("Invalid skill result fields");
        if (rollbackToken != null && rollbackToken.length() > 128) throw new IllegalArgumentException("Invalid rollback token");
    }
}
