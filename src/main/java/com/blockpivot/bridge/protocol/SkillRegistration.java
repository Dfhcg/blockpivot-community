package com.blockpivot.bridge.protocol;

import java.util.List;
import java.util.regex.Pattern;

/** Loader-supplied skill registration descriptor, restricted to a bounded JSON Schema subset. */
public record SkillRegistration(String schema, String skillId, String displayName, String description,
                                String inputSchema, Risk risk, List<String> permissions, boolean supportsRollback) {
    public enum Risk { read_only, reversible, high_risk }
    private static final Pattern SKILL_ID = Pattern.compile("[a-z][a-z0-9_.-]{0,95}");
    public SkillRegistration {
        if (!BridgeSchemas.SKILL_REGISTER.equals(schema)) throw new IllegalArgumentException("Invalid skill registration schema");
        if (skillId == null || !SKILL_ID.matcher(skillId).matches()) throw new IllegalArgumentException("Invalid skill id");
        if (displayName == null || displayName.isBlank() || displayName.length() > 128 || description == null || description.length() > 1024) throw new IllegalArgumentException("Invalid skill metadata");
        if (inputSchema == null || inputSchema.length() > 4096) throw new IllegalArgumentException("Invalid input schema");
        if (risk == null) throw new IllegalArgumentException("Skill risk is required");
        if (permissions == null || permissions.size() > 16 || permissions.stream().anyMatch(p -> p == null || p.length() > 96)) throw new IllegalArgumentException("Invalid skill permissions");
        permissions = List.copyOf(permissions);
    }
}
