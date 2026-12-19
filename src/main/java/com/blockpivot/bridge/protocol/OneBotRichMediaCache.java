package com.blockpivot.bridge.protocol;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * file_info cache honouring the official ttl: entries expire 60 seconds early and
 * the caller must re-upload afterwards.
 */
public final class OneBotRichMediaCache {
    private final Map<String, Entry> entries = new ConcurrentHashMap<>();

    public void store(String fileKey, String fileInfo, Instant expiresAt) {
        Objects.requireNonNull(fileKey, "fileKey");
        Objects.requireNonNull(fileInfo, "fileInfo");
        Objects.requireNonNull(expiresAt, "expiresAt");
        entries.put(fileKey, new Entry(fileInfo, expiresAt.minusSeconds(60)));
    }

    public String lookup(String fileKey, Instant now) {
        Objects.requireNonNull(fileKey, "fileKey");
        Objects.requireNonNull(now, "now");
        Entry entry = entries.get(fileKey);
        if (entry == null) return null;
        if (!entry.expiresAt().isAfter(now)) {
            entries.remove(fileKey);
            return null;
        }
        return entry.fileInfo();
    }

    private record Entry(String fileInfo, Instant expiresAt) {}
}
