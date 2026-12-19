package com.blockpivot.platform.security;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

public final class VirtualIdRegistry {
    private final String instanceId;
    private final Map<String, Long> idsByOpenId = new HashMap<>();
    private final Map<Long, String> openIdsById = new HashMap<>();

    public VirtualIdRegistry(String instanceId) {
        this.instanceId = Objects.requireNonNull(instanceId, "instanceId");
        if (instanceId.isBlank()) throw new IllegalArgumentException("instanceId is blank");
    }

    public synchronized long idFor(String openId) {
        Objects.requireNonNull(openId, "openId");
        if (openId.isBlank()) throw new IllegalArgumentException("openId is blank");
        Long existing = idsByOpenId.get(openId);
        if (existing != null) return existing;
        long candidate = hash(instanceId, openId);
        while (openIdsById.containsKey(candidate) && !openIdsById.get(candidate).equals(openId)) {
            candidate = candidate == Long.MAX_VALUE ? Long.MIN_VALUE : candidate + 1;
        }
        idsByOpenId.put(openId, candidate);
        openIdsById.put(candidate, openId);
        return candidate;
    }

    public synchronized String openIdFor(long virtualId) {
        return openIdsById.get(virtualId);
    }

    private static long hash(String instanceId, String openId) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest((instanceId + "\0" + openId).getBytes(StandardCharsets.UTF_8));
            long value = ByteBuffer.wrap(hash).getLong() & Long.MAX_VALUE;
            return value == 0 ? 1 : value;
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
