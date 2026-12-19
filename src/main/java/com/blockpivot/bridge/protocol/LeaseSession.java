package com.blockpivot.bridge.protocol;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/** In-memory single-session lease state; callers persist nothing except sanitized diagnostics. */
public final class LeaseSession {
    private final UUID sessionId;
    private final Instant expiresAt;
    private final Duration maxClockSkew;
    private final Clock clock;
    private final AtomicLong lastCounter = new AtomicLong();

    public LeaseSession(UUID sessionId, Instant expiresAt, Clock clock, Duration maxClockSkew) {
        this.sessionId=Objects.requireNonNull(sessionId);this.expiresAt=Objects.requireNonNull(expiresAt);this.clock=Objects.requireNonNull(clock);this.maxClockSkew=Objects.requireNonNull(maxClockSkew);
        if(maxClockSkew.isNegative()||maxClockSkew.isZero()||!expiresAt.isAfter(clock.instant()))throw new IllegalArgumentException("Invalid clock skew or expired lease");
    }
    public boolean accept(HeartbeatRequest heartbeat) {
        if(heartbeat==null||!sessionId.equals(heartbeat.sessionId())||!BridgeSchemas.HEARTBEAT.equals(heartbeat.schema()))return false;
        Instant now=clock.instant();if(!now.isBefore(expiresAt)||heartbeat.sentAt().isBefore(now.minus(maxClockSkew))||heartbeat.sentAt().isAfter(now.plus(maxClockSkew)))return false;
        long next=heartbeat.counter();while(true){long prior=lastCounter.get();if(next<=prior)return false;if(lastCounter.compareAndSet(prior,next))return true;}
    }
    public boolean acceptsTime(HeartbeatRequest heartbeat){if(heartbeat==null||!sessionId.equals(heartbeat.sessionId()))return false;Instant now=clock.instant();return now.isBefore(expiresAt)&&!heartbeat.sentAt().isBefore(now.minus(maxClockSkew))&&!heartbeat.sentAt().isAfter(now.plus(maxClockSkew));}
    public boolean isActive(){return clock.instant().isBefore(expiresAt);}
    public long lastCounter(){return lastCounter.get();}
    public UUID sessionId(){return sessionId;}
}
