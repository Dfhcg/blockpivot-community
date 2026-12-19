package com.blockpivot.platform.bind;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * QQ OpenID to player bindings for one instance. Free tier never enforces a per-QQ cap;
 * professional tiers may set one. Group membership is authoritative: leaving the group unbinds.
 */
public final class BindingDirectory {
    private final int maxPlayersPerQq; // Integer.MAX_VALUE means unlimited
    private final Map<String, List<Binding>> byOpenId = new HashMap<>();
    private final Map<String, Binding> byPlayerUuid = new HashMap<>();
    private final Map<String, String> memberGroup = new HashMap<>();

    public BindingDirectory(int maxPlayersPerQq) {
        if (maxPlayersPerQq < 1) throw new IllegalArgumentException("cap must be positive");
        this.maxPlayersPerQq = maxPlayersPerQq;
    }

    /** Two-step rebind: the group request creates a pending claim the player must confirm in game. */
    public Binding bind(String openId, String playerUuid, String playerName, String groupId, Instant now) {
        Objects.requireNonNull(openId, "openId");
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(groupId, "groupId");
        Objects.requireNonNull(now, "now");
        if (memberGroup.containsKey(openId) && !groupId.equals(memberGroup.get(openId))) {
            throw new IllegalStateException("rebind requires the in-game confirmation flow");
        }
        Binding existing = byPlayerUuid.get(playerUuid);
        if (existing != null && !existing.openId().equals(openId)) {
            throw new IllegalStateException("game id already bound to another QQ");
        }
        List<Binding> bindings = byOpenId.get(openId);
        if (bindings != null && bindings.stream().noneMatch(b -> b.playerUuid().equals(playerUuid))
            && bindings.size() >= maxPlayersPerQq) {
            throw new IllegalStateException("binding cap reached for this QQ");
        }
        Binding binding = new Binding(openId, playerUuid, playerName, groupId, now);
        byOpenId.computeIfAbsent(openId, ignored -> new ArrayList<>()).removeIf(b -> b.playerUuid().equals(playerUuid));
        byOpenId.get(openId).add(binding);
        byPlayerUuid.put(playerUuid, binding);
        memberGroup.put(openId, groupId);
        return binding;
    }

    public void confirmRebind(String openId, String playerUuid, String playerName, String groupId, Instant now) {
        memberGroup.remove(openId);
        bind(openId, playerUuid, playerName, groupId, now);
    }

    public Optional<Binding> bindingOf(String playerUuid) {
        return Optional.ofNullable(byPlayerUuid.get(playerUuid));
    }

    public List<Binding> bindingsOf(String openId) {
        return List.copyOf(byOpenId.getOrDefault(openId, List.of()));
    }

    /** Leaving the group unbinds everything for that QQ. Returns the removed bindings for audit. */
    public List<Binding> onLeftGroup(String openId) {
        Objects.requireNonNull(openId, "openId");
        List<Binding> removed = byOpenId.remove(openId);
        if (removed == null) return List.of();
        removed.forEach(b -> byPlayerUuid.remove(b.playerUuid()));
        memberGroup.remove(openId);
        return List.copyOf(removed);
    }

    public int cap() {
        return maxPlayersPerQq;
    }

    public record Binding(String openId, String playerUuid, String playerName, String groupId, Instant boundAt) {}
}
