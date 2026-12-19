package com.blockpivot.platform.subscriptions;

import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Server-side subscription state machine per phase 1 section 5: active/grace/read_only/locked/cancelled.
 * Transitions advance forward only; renewal is an explicit event, never a local rollback. Cancelled is a
 * terminal intent: the subscription still degrades by time into grace/read_only but never returns to active.
 */
public final class SubscriptionStateMachine {
    public enum State { ACTIVE, GRACE, READ_ONLY, LOCKED, CANCELLED }
    public enum Event { EXPIRE, GRACE_EXPIRE, RENEW, CONFIRM_ACTIVE, SUSPEND, LOCK, CANCEL }
    public record Subscription(UUID id,State state,Instant expiresAt,Instant graceUntil,Instant readOnlyUntil,long version) {
        public Subscription { Objects.requireNonNull(id);Objects.requireNonNull(state);Objects.requireNonNull(expiresAt);
            if(version<1)throw new IllegalArgumentException("Invalid subscription version");
            if(state==State.GRACE&&graceUntil==null)throw new IllegalArgumentException("Grace state requires graceUntil");
            if(state==State.READ_ONLY&&readOnlyUntil==null)throw new IllegalArgumentException("Read-only state requires readOnlyUntil"); }
    }
    private static final Set<State> ACTIVE_CAPABLE=Set.of(State.ACTIVE);
    private SubscriptionStateMachine() { }
    /** Server-time derived state when no explicit event intervenes: expiry moves active→grace→read_only→locked (after readOnlyUntil). */
    public static State effectiveState(Subscription subscription,Instant now){
        Objects.requireNonNull(subscription);Objects.requireNonNull(now);
        if(now.isBefore(subscription.expiresAt()))return subscription.state==State.CANCELLED?State.CANCELLED:State.ACTIVE;
        if(subscription.state==State.LOCKED||subscription.state==State.CANCELLED&&subscription.graceUntil==null&&subscription.readOnlyUntil==null)return subscription.state;
        if(subscription.graceUntil!=null&&now.isBefore(subscription.graceUntil))return subscription.state==State.LOCKED?State.LOCKED:State.GRACE;
        if(subscription.readOnlyUntil!=null&&now.isBefore(subscription.readOnlyUntil))return subscription.state==State.LOCKED?State.LOCKED:State.READ_ONLY;
        return subscription.state==State.LOCKED?State.LOCKED:State.LOCKED;
    }
    /** Applies an explicit event; returns the updated subscription or null when the transition is illegal (fail-closed). */
    public static Subscription apply(Subscription current,Event event,Instant now,Instant expiresAt,Instant graceUntil,Instant readOnlyUntil){
        Objects.requireNonNull(current);Objects.requireNonNull(event);Objects.requireNonNull(now);
        switch(event){
            case RENEW:case CONFIRM_ACTIVE:
                if(current.state==State.LOCKED)return null;
                if(current.state==State.CANCELLED)return null;
                if(expiresAt==null||!expiresAt.isAfter(now))return null;
                return new Subscription(current.id(),State.ACTIVE,expiresAt,graceUntil,readOnlyUntil,current.version()+1);
            case EXPIRE:
                // Guard on the recorded state plus the clock, not on effectiveState. Deriving the
                // guard from effectiveState was wrong in both directions: while the subscription
                // was still active effectiveState returned ACTIVE, so EXPIRE was accepted and
                // silently moved a paid-up subscriber into GRACE with expiresAt rewritten to the
                // current instant; once the expiry had genuinely passed effectiveState already
                // returned GRACE, so the guard rejected the one case this event exists for.
                // The original expiresAt is preserved so the paid-for billing period stays on
                // record rather than being overwritten by the moment the sweep ran.
                if(current.state!=State.ACTIVE)return null;
                if(now.isBefore(current.expiresAt()))return null;
                if(graceUntil==null||!graceUntil.isAfter(now))return null;
                return new Subscription(current.id(),State.GRACE,current.expiresAt(),graceUntil,readOnlyUntil,current.version()+1);
            case GRACE_EXPIRE:
                // Same reasoning as EXPIRE: the stored state must still be GRACE and the grace
                // window must actually have elapsed. effectiveState would already report
                // READ_ONLY here, which is exactly why it cannot be the guard.
                if(current.state!=State.GRACE)return null;
                if(current.graceUntil()!=null&&now.isBefore(current.graceUntil()))return null;
                if(readOnlyUntil==null||!readOnlyUntil.isAfter(now))return null;
                return new Subscription(current.id(),State.READ_ONLY,current.expiresAt(),now,readOnlyUntil,current.version()+1);
            case SUSPEND:{
                if(effectiveState(current,now)==State.LOCKED)return null;
                Instant effectiveReadOnly=readOnlyUntil!=null?readOnlyUntil:current.readOnlyUntil();
                if(effectiveReadOnly==null)return null;
                if(current.state()==State.READ_ONLY&&effectiveReadOnly.equals(current.readOnlyUntil()))return null;
                return new Subscription(current.id(),State.READ_ONLY,current.expiresAt(),graceUntil,effectiveReadOnly,current.version()+1);}
            case LOCK:
                if(current.state()==State.LOCKED)return null;
                return new Subscription(current.id(),State.LOCKED,current.expiresAt(),graceUntil,readOnlyUntil,current.version()+1);
            case CANCEL:
                if(current.state()==State.LOCKED||current.state()==State.CANCELLED)return null;
                return new Subscription(current.id(),State.CANCELLED,current.expiresAt(),graceUntil,readOnlyUntil,current.version()+1);
            default:return null;
        }
    }
    /** Server-enforced capability buckets per contract section 5; callers must not map client hints. */
    public static Set<Capability> capabilities(State state){
        Objects.requireNonNull(state);
        switch(state){
            case ACTIVE:return Set.of(Capability.PURCHASE,Capability.CREATE_INSTANCE,Capability.WRITE_COMMANDS,Capability.MODIFY_CONFIG,Capability.REDEEM_CARD,Capability.VIEW_DATA,Capability.EXPORT_DATA);
            case GRACE:return Set.of(Capability.VIEW_DATA,Capability.EXPORT_DATA,Capability.CONTINUE_INSTANCES);
            case READ_ONLY:return Set.of(Capability.VIEW_DATA,Capability.EXPORT_DATA);
            case LOCKED:return Set.of(Capability.ADMIN_EXPORT);
            case CANCELLED:return Set.of(Capability.VIEW_DATA,Capability.EXPORT_DATA);
            default:return Set.of();
        }
    }
    public enum Capability { PURCHASE,CREATE_INSTANCE,WRITE_COMMANDS,MODIFY_CONFIG,REDEEM_CARD,VIEW_DATA,EXPORT_DATA,CONTINUE_INSTANCES,ADMIN_EXPORT }
}
