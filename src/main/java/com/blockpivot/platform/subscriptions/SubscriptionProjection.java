package com.blockpivot.platform.subscriptions;

import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Pure projection of the authoritative subscription state into the capability set a site may use.
 * Phase 6 will sign and cache this projection; this class only computes it deterministically from
 * the contract state machine so site/daemon behavior can be checked against a single source.
 */
public final class SubscriptionProjection {
    public record Projection(UUID siteId,SubscriptionStateMachine.State state,long subscriptionVersion,Instant computedAt,Instant validUntil,Set<String> capabilities) {
        public Projection {
            Objects.requireNonNull(siteId);Objects.requireNonNull(state);Objects.requireNonNull(computedAt);Objects.requireNonNull(validUntil);Objects.requireNonNull(capabilities);
            if(!validUntil.isAfter(computedAt))throw new IllegalArgumentException("Invalid projection window");
            // Sorted, not Set.copyOf. The projection is the object a site caches and compares against
            // its previous copy; Set.copyOf randomises iteration order per JVM run, so an unchanged
            // subscription produced different bytes on every restart and the cache could never match.
            java.util.TreeSet<String> ordered=new java.util.TreeSet<>(capabilities);
            capabilities=java.util.Collections.unmodifiableSet(ordered);
        }
    }
    private SubscriptionProjection() { }
    /** Computes a projection at now; validUntil is bounded by the state's next transition time when known. */
    public static Projection project(UUID siteId,SubscriptionStateMachine.Subscription subscription,Instant now,int maxValiditySeconds){
        Objects.requireNonNull(siteId);Objects.requireNonNull(subscription);Objects.requireNonNull(now);
        if(maxValiditySeconds<1||maxValiditySeconds>3600)throw new IllegalArgumentException("Invalid projection validity");
        SubscriptionStateMachine.State state=SubscriptionStateMachine.effectiveState(subscription,now);
        Set<SubscriptionStateMachine.Capability> capabilities=SubscriptionStateMachine.capabilities(state);
        Instant validUntil=now.plusSeconds(maxValiditySeconds);
        Instant next=nextTransition(subscription,state);
        if(next!=null&&next.isBefore(validUntil))validUntil=next;
        if(!validUntil.isAfter(now))validUntil=now.plusSeconds(1);
        Set<String> names=new java.util.LinkedHashSet<>();
        for(SubscriptionStateMachine.Capability capability:capabilities)names.add(capability.name());
        return new Projection(siteId,state,subscription.version(),now,validUntil,names);
    }
    /** True when the projection covers the requested capability and has not expired. */
    public static boolean allows(Projection projection,String capability,Instant now){
        if(projection==null||capability==null||now==null)return false;
        return !now.isAfter(projection.validUntil())&&projection.capabilities().contains(capability);
    }
    private static Instant nextTransition(SubscriptionStateMachine.Subscription subscription,SubscriptionStateMachine.State state){
        if(state==SubscriptionStateMachine.State.ACTIVE)return subscription.expiresAt();
        if(state==SubscriptionStateMachine.State.GRACE)return subscription.graceUntil();
        if(state==SubscriptionStateMachine.State.READ_ONLY)return subscription.readOnlyUntil();
        return null;
    }
}
