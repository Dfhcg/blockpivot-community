package com.blockpivot.platform.session;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * Offline degradation evaluator per phase 1 section 6. Inputs are the last successful platform
 * contact, cached projection validity, and the current clock. Any missing, corrupted or
 * clock-rolled-back signal degrades to a stricter state (fail-closed); this class does not extend
 * an existing subscription and never unlocks a platform-revoked binding.
 *
 * Defaults (product policy, deployments may tighten but not silently loosen): heartbeat 5 min,
 * projection validity 15 min, disconnect grace 72 h, then read_only, locked after 30 days
 * without authentication.
 *
 * <p><b>Two independent clocks, and the stricter one wins.</b> The connection timeline says what the site
 * may assume about its own authorisation while it cannot reach the platform. The last known subscription
 * says what the entitlement was worth when it was last confirmed. The contract asks for the stricter of
 * the two (断连期间按最后已知订阅剩余有效期取更严格者), and that is what
 * {@link SubscriptionHint} carries.
 *
 * <p><b>Projection expiry means GRACE, not READ_ONLY (phase 6 correction).</b> An earlier revision
 * answered READ_ONLY as soon as {@code valid_until} passed - 15 minutes by default - which left the
 * documented 72-hour disconnect grace with no window to mean anything, and took console access away from
 * a site with a paid, unexpired subscription during a short network fault. Projection validity governs how
 * current the cached answer is (so: restricted), not whether the site may keep running what it already
 * has, which is precisely what grace is for. READ_ONLY still arrives at 72 hours of failed contact, or
 * sooner if the subscription's own horizon says so.
 */
public final class OfflineDegradation {
    public enum Verdict { ACTIVE, GRACE, READ_ONLY, LOCKED, CLOCK_ROLLBACK, CONSERVATIVE }
    public record Inputs(Instant lastSuccessAt, Instant projectionValidUntil, Instant now, Instant persistedMaxNow, boolean cacheIntact, boolean everSynced) {
        public Inputs {
            Objects.requireNonNull(now);
        }
    }
    public record Policy(Duration heartbeatInterval, Duration projectionTtl, Duration disconnectGrace, Duration lockAfter) {
        public Policy {
            Objects.requireNonNull(heartbeatInterval);Objects.requireNonNull(projectionTtl);Objects.requireNonNull(disconnectGrace);Objects.requireNonNull(lockAfter);
            if(heartbeatInterval.isNegative()||heartbeatInterval.isZero()||heartbeatInterval.toMinutes()>60)throw new IllegalArgumentException("Invalid heartbeat interval");
            if(projectionTtl.isNegative()||projectionTtl.isZero()||projectionTtl.toMinutes()>24*60)throw new IllegalArgumentException("Invalid projection ttl");
            if(disconnectGrace.isNegative()||disconnectGrace.isZero()||disconnectGrace.toHours()>30*24)throw new IllegalArgumentException("Invalid disconnect grace");
            if(lockAfter.isNegative()||lockAfter.isZero()||lockAfter.compareTo(disconnectGrace)<=0)throw new IllegalArgumentException("Invalid lock-after period");
        }
    }
    /**
     * What the last known signed projection says about the entitlement itself.
     *
     * <p>{@code expiresAt} may be null when the projection carried no subscription row; then only
     * {@code floor} has something to say (a binding the platform had already suspended or revoked). The
     * instants are stored horizons, never derived ones - a read_only row without a horizon is a parse
     * failure at the caller, not a licence to pick a date here.
     *
     * <p>{@code floor} is the state the last known statuses impose regardless of the clock, restricted to
     * ACTIVE/READ_ONLY/LOCKED: "the platform's last word was hold or stop". GRACE is deliberately not
     * expressible as a floor, because grace is a time window and belongs to the timeline side.
     */
    public record SubscriptionHint(Instant expiresAt, Instant graceUntil, Instant readOnlyUntil, Verdict floor) {
        public SubscriptionHint {
            if (floor == null) floor = Verdict.ACTIVE;
            if (floor != Verdict.ACTIVE && floor != Verdict.READ_ONLY && floor != Verdict.LOCKED) {
                throw new IllegalArgumentException("Hint floor must be ACTIVE, READ_ONLY or LOCKED");
            }
            if (expiresAt == null && (graceUntil != null || readOnlyUntil != null)) {
                throw new IllegalArgumentException("A horizon requires an expiry to be relative to");
            }
            if (graceUntil != null && graceUntil.isBefore(expiresAt)) {
                throw new IllegalArgumentException("Grace cannot end before expiry");
            }
            if (readOnlyUntil != null && readOnlyUntil.isBefore(expiresAt)) {
                throw new IllegalArgumentException("Read-only horizon cannot precede expiry");
            }
        }
    }
    /**
     * Reads the entitlement constraint out of a cache entry. Implemented by the site layer, which owns the
     * projection body format; the evaluator stays format-agnostic. Throwing means "the stored body cannot be
     * interpreted", which callers must treat as fail-closed rather than as "no constraint".
     */
    @FunctionalInterface
    public interface HintSource { SubscriptionHint hint(ProjectionCache.Opened cached) throws Exception; }
    public static final Policy DEFAULT_POLICY=new Policy(Duration.ofMinutes(5),Duration.ofMinutes(15),Duration.ofHours(72),Duration.ofDays(30));
    private OfflineDegradation() { }
    /** Connection-timeline evaluation only, for callers holding no entitlement information. */
    public static Verdict evaluate(Inputs inputs,Policy policy){return evaluate(inputs,policy,null);}
    /**
     * Evaluates offline safety. Never returns ACTIVE when evidence is missing, corrupt, or rolled back,
     * and never returns something more permissive than the last known subscription allows.
     */
    public static Verdict evaluate(Inputs inputs,Policy policy,SubscriptionHint subscription){
        Objects.requireNonNull(inputs);Objects.requireNonNull(policy);
        if(!inputs.everSynced())return Verdict.CONSERVATIVE;
        if(!inputs.cacheIntact())return Verdict.CONSERVATIVE;
        if(inputs.persistedMaxNow()!=null&&inputs.now().isBefore(inputs.persistedMaxNow()))return Verdict.CLOCK_ROLLBACK;
        if(inputs.lastSuccessAt()==null)return Verdict.CONSERVATIVE;
        long sinceContact=Duration.between(inputs.lastSuccessAt(),inputs.now()).toSeconds();
        if(sinceContact<0)return Verdict.CLOCK_ROLLBACK;
        Verdict connection;
        if(sinceContact>=policy.lockAfter().toSeconds())connection=Verdict.LOCKED;
        else if(sinceContact>=policy.disconnectGrace().toSeconds())connection=Verdict.READ_ONLY;
        else if(sinceContact>=policy.heartbeatInterval().toSeconds()
            ||(inputs.projectionValidUntil()!=null&&!inputs.now().isBefore(inputs.projectionValidUntil())))connection=Verdict.GRACE;
        else connection=Verdict.ACTIVE;
        if(subscription==null)return connection;
        return stricter(connection,entitlement(subscription,inputs.now()));
    }
    /**
     * The state the stored subscription implies right now, mirroring
     * {@code SubscriptionStateMachine.effectiveState}: before expiry nothing is lost; after expiry the
     * grace window, then the read-only horizon, then locked. Expired with no horizons at all is locked,
     * not "unknown, so allow it".
     */
    private static Verdict entitlement(SubscriptionHint hint,Instant now){
        Verdict derived;
        if(hint.expiresAt()==null||now.isBefore(hint.expiresAt()))derived=Verdict.ACTIVE;
        else if(hint.graceUntil()!=null&&now.isBefore(hint.graceUntil()))derived=Verdict.GRACE;
        else if(hint.readOnlyUntil()!=null&&now.isBefore(hint.readOnlyUntil()))derived=Verdict.READ_ONLY;
        else derived=Verdict.LOCKED;
        // The floor is where the platform's last word was already "hold" or "stop": suspended, revoked,
        // cancelled or locked. Clock reasoning cannot lift it.
        return stricter(hint.floor(),derived);
    }
    /** The stricter of two verdicts. The fail-closed specials always win over the four commercial states. */
    public static Verdict stricter(Verdict left,Verdict right){
        return rank(left)>=rank(right)?left:right;
    }
    private static int rank(Verdict verdict){
        Objects.requireNonNull(verdict);
        return switch(verdict){
            case ACTIVE->0;
            case GRACE->1;
            case READ_ONLY->2;
            case LOCKED->3;
            case CLOCK_ROLLBACK,CONSERVATIVE->4;
        };
    }
    /** Whether a state allows commercial capabilities to be treated as live. */
    public static boolean grantsCommercialCapabilities(Verdict verdict){return verdict==Verdict.ACTIVE;}
}
