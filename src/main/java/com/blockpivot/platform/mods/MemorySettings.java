package com.blockpivot.platform.mods;

import java.util.Objects;

/** Structured JVM memory settings; no shell string assembly. */
public record MemorySettings(int initialMb, int maximumMb) {
    public static final int MIN_MB = 64;

    public MemorySettings {
        if (initialMb < MIN_MB) throw new IllegalArgumentException("initial memory below minimum");
        if (maximumMb < initialMb) throw new IllegalArgumentException("maximum memory below initial memory");
    }

    public static MemorySettings bounded(int initialMb, int maximumMb, long hostMemoryBytes, long cgroupLimitBytes) {
        long capBytes = Math.min(hostMemoryBytes, cgroupLimitBytes > 0 ? cgroupLimitBytes : hostMemoryBytes);
        if (capBytes <= 0) throw new IllegalArgumentException("memory cap must be positive");
        int capMb = (int) Math.max(MIN_MB, capBytes / (1024 * 1024));
        if (maximumMb > capMb) throw new IllegalArgumentException("maximum memory exceeds host/cgroup cap");
        return new MemorySettings(initialMb, maximumMb);
    }

    public String toArgumentPair() {
        return "-Xms" + initialMb + "M -Xmx" + maximumMb + "M";
    }
}
