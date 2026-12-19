package com.blockpivot.platform.security;

import java.time.Instant;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Small fail-closed authorization policy core; authentication/session and grant persistence are external. */
public final class PlatformRbac {
    public enum Role {
        PLATFORM_ADMIN, SITE_ADMIN, SITE_OPERATOR, SITE_VIEWER, SITE_SERVICE;
        /** Returns null for unknown codes so persistence layers can fail closed instead of throwing. */
        public static Role fromCode(String code) {
            for (Role role : values()) if (role.name().equals(code)) return role;
            return null;
        }
    }
    public enum Permission {
        ACCOUNT_READ, TIER_READ, TIER_WRITE, SITE_READ, SITE_BINDING_WRITE,
        CARD_READ, CARD_ISSUE, CARD_VOID, SUBSCRIPTION_READ, SUBSCRIPTION_ADJUST,
        ORDER_READ, ORDER_MARK_PAID, AUDIT_READ, SITE_HEARTBEAT
    }
    public enum Decision { ALLOW, DENY_INACTIVE, DENY_EXPIRED, DENY_SCOPE, DENY_PERMISSION }
    public record Grant(Role role, UUID siteId, Instant expiresAt) {
        public Grant { Objects.requireNonNull(role); if (role == Role.PLATFORM_ADMIN && siteId != null) throw new IllegalArgumentException("Platform role must be global"); if (role != Role.PLATFORM_ADMIN && siteId == null) throw new IllegalArgumentException("Site role requires site scope"); }
    }
    public record Principal(UUID accountId, boolean active, Set<Grant> grants) {
        public Principal {
            Objects.requireNonNull(accountId);
            // Sorted copy, not Set.copyOf. Set.copyOf (and Set.of) randomise iteration order between
            // JVM runs, so two processes holding the same grants emitted them in different orders -
            // which leaks into audit text and any response that echoes the grant list. Sorting here
            // fixes it for every producer rather than for one persistence layer.
            Set<Grant> source = Objects.requireNonNull(grants);
            java.util.TreeSet<Grant> ordered = new java.util.TreeSet<>(java.util.Comparator
                .comparing((Grant g) -> g.role().name())
                .thenComparing(g -> g.siteId() == null ? "" : g.siteId().toString())
                .thenComparing(g -> g.expiresAt() == null ? "" : g.expiresAt().toString()));
            ordered.addAll(source);
            grants = java.util.Collections.unmodifiableSet(ordered);
        }
    }
    private PlatformRbac() { }

    public static Decision authorize(Principal principal, UUID targetSite, Permission permission, Instant now) {
        Objects.requireNonNull(principal); Objects.requireNonNull(permission); Objects.requireNonNull(now);
        if (!principal.active()) return Decision.DENY_INACTIVE;
        boolean expiredRelevant = false, hasMatchingScope = false;
        for (Grant grant : principal.grants()) {
            boolean scopeMatches = grant.role() == Role.PLATFORM_ADMIN || Objects.equals(grant.siteId(), targetSite);
            if (!scopeMatches) continue;
            hasMatchingScope = true;
            if (grant.expiresAt() != null && !now.isBefore(grant.expiresAt())) { expiredRelevant = true; continue; }
            if (allows(grant.role(), permission)) return Decision.ALLOW;
        }
        if (expiredRelevant) return Decision.DENY_EXPIRED;
        if (!hasMatchingScope && !principal.grants().isEmpty()) return Decision.DENY_SCOPE;
        return Decision.DENY_PERMISSION;
    }

    public static void require(Principal principal, UUID targetSite, Permission permission, Instant now) {
        Decision d = authorize(principal, targetSite, permission, now);
        if (d != Decision.ALLOW) throw new AuthorizationDeniedException(d);
    }

    /** Only platform administrators may create/revoke platform-global roles; local admins stay within their site. */
    public static boolean mayManageGrant(Principal actor, UUID targetSite, Role roleToGrant, Instant now) {
        if (actor == null || !actor.active() || roleToGrant == null) return false;
        if (roleToGrant == Role.PLATFORM_ADMIN) return authorize(actor, null, Permission.ACCOUNT_READ, now) == Decision.ALLOW
                && actor.grants().stream().anyMatch(g -> g.role() == Role.PLATFORM_ADMIN && (g.expiresAt() == null || now.isBefore(g.expiresAt())));
        return authorize(actor, targetSite, Permission.SITE_BINDING_WRITE, now) == Decision.ALLOW;
    }

    private static boolean allows(Role role, Permission p) {
        return switch (role) {
            case PLATFORM_ADMIN -> true;
            case SITE_ADMIN -> EnumSet.of(Permission.ACCOUNT_READ, Permission.TIER_READ, Permission.SITE_READ, Permission.SITE_BINDING_WRITE, Permission.CARD_READ, Permission.CARD_ISSUE, Permission.CARD_VOID, Permission.SUBSCRIPTION_READ, Permission.SUBSCRIPTION_ADJUST, Permission.ORDER_READ, Permission.AUDIT_READ, Permission.SITE_HEARTBEAT).contains(p);
            case SITE_OPERATOR -> EnumSet.of(Permission.TIER_READ, Permission.SITE_READ, Permission.CARD_READ, Permission.SUBSCRIPTION_READ, Permission.ORDER_READ).contains(p);
            case SITE_VIEWER -> EnumSet.of(Permission.ACCOUNT_READ, Permission.TIER_READ, Permission.SITE_READ, Permission.CARD_READ, Permission.SUBSCRIPTION_READ, Permission.ORDER_READ, Permission.AUDIT_READ).contains(p);
            case SITE_SERVICE -> EnumSet.of(Permission.SITE_HEARTBEAT, Permission.TIER_READ, Permission.SUBSCRIPTION_READ).contains(p);
        };
    }

    public static final class AuthorizationDeniedException extends SecurityException {
        private static final long serialVersionUID = 1L;
        private final Decision decision;
        public AuthorizationDeniedException(Decision decision) { super("Authorization denied"); this.decision = Objects.requireNonNull(decision); }
        public Decision decision() { return decision; }
    }
}
