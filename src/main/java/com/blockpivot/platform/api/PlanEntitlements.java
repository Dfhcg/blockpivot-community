package com.blockpivot.platform.api;

import java.util.Objects;

public record PlanEntitlements(Plan plan) {
    public enum Plan { FREE, PROFESSIONAL, COMMERCIAL }

    public PlanEntitlements {
        Objects.requireNonNull(plan, "plan");
    }

    public boolean allows(Feature feature) {
        Objects.requireNonNull(feature, "feature");
        return switch (feature) {
            case FILE_MANAGEMENT, QQ_BINDING, LOGIN_PLUGIN -> true;
            case ONEBOT_ADAPTER, MOD_TOGGLE, MEMORY_UPDATE, CHUNK_REPAIR, CHUNK_ROLLBACK,
                 FRP_TUNNELS, CUSTOM_BIND_LIMIT, MULTI_USER_ROLES -> plan != Plan.FREE;
            case ONEBOT_REVERSE_WS, ONEBOT_MARKDOWN, MOD_DELETE, AI_OPERATIONS,
                 MAP_3D, FINE_GRAINED_PERMISSIONS, UNLIMITED_BACKUPS -> plan == Plan.COMMERCIAL;
        };
    }

    public int frpTunnelLimit() {
        return switch (plan) {
            case FREE -> 2;
            case PROFESSIONAL -> 20;
            case COMMERCIAL -> Integer.MAX_VALUE;
        };
    }

    public long maxUploadFileBytes() {
        return plan == Plan.FREE ? 1_048_000_000L : 5_000_000_000L;
    }

    public long dailyUploadBytes() {
        return plan == Plan.FREE ? 1_000_000_000L : 20_000_000_000L;
    }

    public int backupRetentionCount() {
        return switch (plan) {
            case FREE -> 10;
            case PROFESSIONAL -> 30;
            case COMMERCIAL -> Integer.MAX_VALUE;
        };
    }

    public int panelSeatLimit() {
        return switch (plan) {
            case FREE -> 2;
            case PROFESSIONAL -> 10;
            case COMMERCIAL -> Integer.MAX_VALUE;
        };
    }

    public enum Feature {
        FILE_MANAGEMENT,
        QQ_BINDING,
        LOGIN_PLUGIN,
        ONEBOT_ADAPTER,
        MOD_TOGGLE,
        MEMORY_UPDATE,
        CHUNK_REPAIR,
        CHUNK_ROLLBACK,
        FRP_TUNNELS,
        CUSTOM_BIND_LIMIT,
        MULTI_USER_ROLES,
        ONEBOT_REVERSE_WS,
        ONEBOT_MARKDOWN,
        MOD_DELETE,
        AI_OPERATIONS,
        MAP_3D,
        FINE_GRAINED_PERMISSIONS,
        UNLIMITED_BACKUPS
    }
}
