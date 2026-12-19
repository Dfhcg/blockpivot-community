package com.blockpivot.platform.users;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Panel seats per tier: free has two coarse roles, professional adds instance scoping,
 * commercial adds feature-point permissions. Only the primary account manages users.
 */
public final class PanelUserDirectory {
    public enum Role { PRIMARY, SECONDARY }
    public enum Tier { FREE, PROFESSIONAL, COMMERCIAL }

    public static final Set<String> SECONDARY_FORBIDDEN = Set.of(
        "users.manage", "plans.update", "memory.update", "frp.config", "mods.delete",
        "chunks.rollback", "files.batchDelete", "backup.restore", "bind.forceUnbind",
        "bot.credentials.update", "billing.refund", "audit.export");

    public static final Set<String> SECONDARY_ALLOWED = Set.of(
        "instances.view", "instances.start", "instances.stop", "instances.restart",
        "console.read", "backup.list", "bind.list");

    private final Tier tier;
    private final int seatLimit;
    private final Map<String, Account> accounts = new HashMap<>();

    public PanelUserDirectory(Tier tier) {
        Objects.requireNonNull(tier, "tier");
        this.tier = tier;
        this.seatLimit = switch (tier) {
            case FREE -> 2;
            case PROFESSIONAL -> 10;
            case COMMERCIAL -> Integer.MAX_VALUE;
        };
    }

    public Account createPrimary(String userId) {
        Objects.requireNonNull(userId, "userId");
        if (!accounts.isEmpty()) throw new IllegalStateException("primary account already exists");
        Account account = new Account(userId, Role.PRIMARY, Set.of(), Set.of());
        accounts.put(userId, account);
        return account;
    }

    public Account createSecondary(String userId, Set<String> instanceIds, Set<String> permissions) {
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(instanceIds, "instanceIds");
        Objects.requireNonNull(permissions, "permissions");
        if (accounts.isEmpty()) throw new IllegalStateException("create the primary account first");
        if (accounts.containsKey(userId)) throw new IllegalStateException("user id already exists");
        if (tier == Tier.FREE && !permissions.isEmpty()) {
            throw new IllegalArgumentException("free tier has coarse roles only");
        }
        if (accounts.size() >= seatLimit) throw new IllegalStateException("seat limit reached");
        for (String permission : permissions) {
            if (SECONDARY_FORBIDDEN.contains(permission)) throw new IllegalArgumentException("secondary may not hold " + permission);
            if (tier != Tier.COMMERCIAL && !SECONDARY_ALLOWED.contains(permission)) {
                throw new IllegalArgumentException("permission not available below commercial tier");
            }
        }
        Account account = new Account(userId, Role.SECONDARY, Set.copyOf(instanceIds), Set.copyOf(permissions));
        accounts.put(userId, account);
        return account;
    }

    public void delete(String userId) {
        Account account = accounts.get(Objects.requireNonNull(userId, "userId"));
        if (account == null) throw new IllegalArgumentException("unknown user");
        if (account.role() == Role.PRIMARY) throw new IllegalArgumentException("cannot delete the primary account");
        accounts.remove(userId);
    }

    public boolean canSee(String userId, String instanceId) {
        Account account = accounts.get(userId);
        if (account == null) return false;
        if (account.role() == Role.PRIMARY) return true;
        return account.instanceIds().contains(instanceId);
    }

    /** Primary may force-reset a secondary's password; a secondary may only change their own. */
    public void resetPassword(String actorId, String targetId, Instant now) {
        Account actor = accounts.get(actorId);
        Account target = accounts.get(targetId);
        if (actor == null || target == null) throw new IllegalArgumentException("unknown user");
        if (actor.role() != Role.PRIMARY && !actorId.equals(targetId)) {
            throw new SecurityException("only the primary account may reset other passwords");
        }
    }

    public List<Account> list(String actorId) {
        Account actor = accounts.get(actorId);
        if (actor == null) throw new IllegalArgumentException("unknown user");
        if (actor.role() == Role.PRIMARY) return List.copyOf(accounts.values());
        return accounts.values().stream().filter(a -> a.userId().equals(actorId)).toList();
    }

    public int seats() {
        return seatLimit;
    }

    public record Account(String userId, Role role, Set<String> instanceIds, Set<String> permissions) {
        public Account {
            Objects.requireNonNull(userId); Objects.requireNonNull(role);
            instanceIds = Set.copyOf(instanceIds); permissions = Set.copyOf(permissions);
        }
    }
}
