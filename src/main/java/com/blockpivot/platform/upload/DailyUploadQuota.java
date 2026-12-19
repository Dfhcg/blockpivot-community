package com.blockpivot.platform.upload;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class DailyUploadQuota {
    private final Map<String, Usage> usage = new ConcurrentHashMap<>();

    public boolean consume(String userId, long bytes, long dailyLimit, Instant now) {
        if (userId == null || bytes < 0 || dailyLimit < 0 || now == null) throw new IllegalArgumentException("invalid quota request");
        boolean[] accepted = new boolean[1];
        usage.compute(userId, (ignored, previous) -> {
            LocalDate today = now.atZone(ZoneOffset.UTC).toLocalDate();
            long used = previous != null && previous.day.equals(today) ? Math.min(previous.bytes, dailyLimit) : 0;
            if (bytes <= dailyLimit - used) {
                accepted[0] = true;
                return new Usage(today, used + bytes);
            }
            // A rejected request must not mutate recorded usage.
            return previous != null ? previous : new Usage(today, 0L);
        });
        return accepted[0];
    }

    public long remaining(String userId, long dailyLimit, Instant now) {
        Usage current = usage.get(userId);
        LocalDate today = now.atZone(ZoneOffset.UTC).toLocalDate();
        long used = current != null && current.day.equals(today) ? current.bytes : 0;
        return Math.max(0, dailyLimit - Math.min(used, dailyLimit));
    }

    private record Usage(LocalDate day, long bytes) {}
}
