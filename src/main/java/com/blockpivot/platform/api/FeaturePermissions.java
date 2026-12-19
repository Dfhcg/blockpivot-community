package com.blockpivot.platform.api;

import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;

public record FeaturePermissions(Set<Permission> permissions) {
    public FeaturePermissions {
        Objects.requireNonNull(permissions, "permissions");
        permissions = Set.copyOf(permissions);
    }

    public boolean allows(Permission permission) {
        return permissions.contains(Objects.requireNonNull(permission, "permission"));
    }

    public static FeaturePermissions all() {
        return new FeaturePermissions(EnumSet.allOf(Permission.class));
    }

    public enum Permission {
        FILES_READ, FILES_WRITE, FILES_DELETE,
        MODS_TOGGLE, MODS_DELETE, MEMORY_UPDATE,
        FRP_CONFIG, CHUNKS_SCAN, CHUNKS_REPAIR, CHUNKS_ROLLBACK,
        BACKUP_CREATE, BACKUP_RESTORE, BACKUP_DELETE,
        BIND_TOGGLE, BIND_UNBIND,
        BOT_CONFIG, BOT_SEND, USERS_MANAGE, AUDIT_READ, PLANS_MANAGE
    }
}
