package com.blockpivot.daemon.security;

import java.net.InetAddress;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** Bounded per-address fixed-window limiter for the prototype HTTP listener. */
public final class AddressRateLimiter {
    private static final int MAX_KEYS = 10_000;
    private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();
    private final int maxRequests;
    private final long windowNanos;
    private final AtomicLong rejected=new AtomicLong();
    public AddressRateLimiter(int maxRequests, Duration window) {
        if (maxRequests < 1 || window == null || window.isZero() || window.isNegative()) throw new IllegalArgumentException("Invalid rate limit");
        long nanos;
        try { nanos = window.toNanos(); } catch (ArithmeticException e) { nanos = Long.MAX_VALUE; }
        if (nanos <= 0) throw new IllegalArgumentException("Rate limit window is too small");
        this.maxRequests = maxRequests; this.windowNanos = nanos;
    }
    public boolean allow(InetAddress address) {
        if (address == null) { rejected.incrementAndGet(); return false; }
        long now = System.nanoTime(); String key = address.getHostAddress();
        Window w = windows.get(key);
        if (w == null) {
            synchronized (windows) {
                w = windows.get(key);
                if (w == null) {
                    if (windows.size() >= MAX_KEYS) {
                        windows.entrySet().removeIf(e -> now - e.getValue().started > windowNanos);
                        if (windows.size() >= MAX_KEYS) { rejected.incrementAndGet(); return false; }
                    }
                    w = new Window(now); windows.put(key, w);
                }
            }
        }
        synchronized (w) {
            if (now - w.started >= windowNanos) { w.started = now; w.count = 0; }
            boolean allowed=++w.count<=maxRequests;if(!allowed)rejected.incrementAndGet();return allowed;
        }
    }
    public long rejectedCount(){return rejected.get();}
    public int trackedAddressCount(){return windows.size();}
    private static final class Window { private long started; private int count; private Window(long started) { this.started = started; } }
}
