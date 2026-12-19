package com.blockpivot.daemon.security;

import java.security.SecureRandom;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Short-lived, single-use WebSocket ticket bound to an instance and expiry. */
public final class WebSocketTickets {
    private static final int MAX_TICKETS = 10_000;
    private static final long TTL_NANOS = 60_000_000_000L;
    private final SecureRandom random = new SecureRandom();
    private final ConcurrentHashMap<String, Ticket> tickets = new ConcurrentHashMap<>();
    private final java.util.function.LongSupplier nanoClock;
    private record Ticket(UUID instanceId, long expiresAtNanos) { }

    public WebSocketTickets(){this(System::nanoTime);}
    /** @param nanoClock monotonic clock in nanoseconds, injectable for deterministic expiry tests */
    public WebSocketTickets(java.util.function.LongSupplier nanoClock){this.nanoClock=Objects.requireNonNull(nanoClock,"nanoClock");}

    public String issue(UUID instanceId) {
        Objects.requireNonNull(instanceId, "instanceId");
        long now = nanoClock.getAsLong();
        synchronized (tickets) {
            tickets.entrySet().removeIf(e -> e.getValue().expiresAtNanos <= now);
            if (tickets.size() >= MAX_TICKETS) throw new IllegalStateException("WebSocket ticket capacity reached");
            byte[] bytes = new byte[32];
            random.nextBytes(bytes);
            String value = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
            tickets.put(value, new Ticket(instanceId, now + TTL_NANOS));
            return value;
        }
    }

    /** Consumes a ticket; returns the bound instance only for a valid, unexpired, first use. */
    public UUID consume(String token, UUID expectedInstance) {
        if (token == null || token.length() > 128 || expectedInstance == null) return null;
        synchronized (tickets) {
            Ticket ticket = tickets.get(token);
            if (ticket == null) return null;
            if (ticket.expiresAtNanos <= nanoClock.getAsLong()) { tickets.remove(token); return null; }
            if (!ticket.instanceId.equals(expectedInstance)) return null;
            return tickets.remove(token) == null ? null : ticket.instanceId;
        }
    }

    public int size() { return tickets.size(); }
}
