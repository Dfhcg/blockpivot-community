package com.blockpivot.platform.session;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Site heartbeat/client prototype for phase 1 section 6: on each heartbeat the site asks the
 * platform for the authoritative projection, verifies that returned metadata does not roll back
 * cached binding/subscription/tier versions, verifies it does not move cached validity backwards,
 * and replaces the encrypted cache atomically only after all checks pass. A failed fetch or
 * rejected projection never overwrites the cache; offline degradation is evaluated separately by
 * {@link OfflineDegradation}.
 */
public final class SiteHeartbeatClient {
    public interface Transport {
        /** Must return a projection authenticated by the platform signature; may throw on network failure. */
        Fetched fetch(byte[] keyMaterial,Instant clientTime) throws Exception;
    }
    public record Fetched(UUID siteId,Instant serverTime,byte[] sourceSignature,ProjectionCache.Metadata metadata,byte[] plaintext) {
        public Fetched {
            Objects.requireNonNull(siteId);Objects.requireNonNull(serverTime);Objects.requireNonNull(sourceSignature);
            Objects.requireNonNull(metadata);Objects.requireNonNull(plaintext);
        }
    }
    public interface Cache {
        ProjectionCache.Opened load(byte[] key) throws Exception;
        boolean store(byte[] key,ProjectionCache.Metadata metadata,byte[] plaintext) throws Exception;
    }
    public record Outcome(Step step,String reason,Instant lastSuccessAt) { }
    public enum Step { SUCCESS, FETCH_FAILED, SITE_MISMATCH, SIGNATURE_MISSING, VERSION_ROLLBACK, STORE_FAILED, CLOCK_ROLLBACK }
    private final UUID expectedSiteId;
    private final byte[] key;
    private final Cache cache;
    private final Transport transport;
    private final Duration heartbeatInterval;
    private volatile Instant lastSuccessAt;
    private volatile ProjectionCache.Metadata lastMetadata;
    private volatile OfflineDegradation.HintSource hintSource;
    public SiteHeartbeatClient(UUID expectedSiteId,byte[] key,Cache cache,Transport transport,Duration heartbeatInterval){
        this.expectedSiteId=Objects.requireNonNull(expectedSiteId);
        if(key==null||key.length!=32)throw new IllegalArgumentException("Heartbeat key must be 256-bit");
        this.key=key.clone();
        this.cache=Objects.requireNonNull(cache);this.transport=Objects.requireNonNull(transport);this.heartbeatInterval=Objects.requireNonNull(heartbeatInterval);
        if(heartbeatInterval.isNegative()||heartbeatInterval.isZero()||heartbeatInterval.toHours()>24)throw new IllegalArgumentException("Invalid heartbeat interval");
    }
    public Instant lastSuccessAt(){return lastSuccessAt;}
    public ProjectionCache.Metadata lastMetadata(){return lastMetadata;}
    /** Runs one heartbeat. Never throws for transport failure and never overwrites the cache on rejection. */
    public Outcome heartbeat(Instant now){
        Objects.requireNonNull(now);
        // A clock that moved backwards invalidates freshness reasoning; reject before touching the cache
        // and never let lastSuccessAt regress.
        Instant previous=lastSuccessAt;
        if(previous!=null&&now.isBefore(previous))
            return new Outcome(Step.CLOCK_ROLLBACK,"clock_rollback",previous);
        Fetched fetched;
        try{fetched=transport.fetch(key,now);}
        catch(Exception failure){return new Outcome(Step.FETCH_FAILED,failure.getClass().getSimpleName(),lastSuccessAt);}
        if(fetched==null)return new Outcome(Step.FETCH_FAILED,"empty",lastSuccessAt);
        if(!expectedSiteId.equals(fetched.siteId())||!expectedSiteId.equals(fetched.metadata().siteId()))
            return new Outcome(Step.SITE_MISMATCH,"site",lastSuccessAt);
        if(fetched.sourceSignature()==null||fetched.sourceSignature().length==0||fetched.sourceSignature().length<32||!java.security.MessageDigest.isEqual(fetched.sourceSignature(),fetched.metadata().sourceSignature()))
            return new Outcome(Step.SIGNATURE_MISSING,"signature",lastSuccessAt);
        if(!ProjectionSignature.verify(key,fetched.metadata(),fetched.plaintext(),fetched.sourceSignature()))
            return new Outcome(Step.SIGNATURE_MISSING,"signature_invalid",lastSuccessAt);
        try{
            ProjectionCache.Opened current=cache.load(key);
            if(current!=null&&ProjectionCache.isRollback(current.metadata(),fetched.metadata()))
                return new Outcome(Step.VERSION_ROLLBACK,"rollback",lastSuccessAt);
            if(current!=null&&fetched.metadata().validUntil().isBefore(current.metadata().validUntil()))
                return new Outcome(Step.VERSION_ROLLBACK,"validity_rollback",lastSuccessAt);
            if(!cache.store(key,fetched.metadata(),fetched.plaintext()))
                return new Outcome(Step.VERSION_ROLLBACK,"store_rejected",lastSuccessAt);
        }catch(Exception failure){return new Outcome(Step.STORE_FAILED,failure.getClass().getSimpleName(),lastSuccessAt);}
        lastMetadata=fetched.metadata();lastSuccessAt=now;
        return new Outcome(Step.SUCCESS,"ok",lastSuccessAt);
    }
    public boolean isDue(Instant now){return lastSuccessAt==null||!now.isBefore(lastSuccessAt.plus(heartbeatInterval));}
    /**
     * Attaches the site-side reader of the cached projection body. The heartbeat client deliberately does
     * not know that format - it lives in {@code com.blockpivot.site.ProjectionSnapshot} - so without this
     * the degradation below answers from the connection timeline alone, which cannot see an expired
     * subscription. An attached source that throws (unreadable body, foreign site id) fails closed.
     */
    public void attachHintSource(OfflineDegradation.HintSource source){this.hintSource=source;}
    /** Evaluates offline state from the currently stored cache and last success. */
    public OfflineDegradation.Verdict degrade(Instant now){
        try{
            ProjectionCache.Opened current=cache.load(key);
            OfflineDegradation.SubscriptionHint hint=current==null||hintSource==null?null:hintSource.hint(current);
            return OfflineDegradation.evaluate(new OfflineDegradation.Inputs(lastSuccessAt,current==null?null:current.metadata().validUntil(),now,null,current!=null,lastSuccessAt!=null),OfflineDegradation.DEFAULT_POLICY,hint);
        }catch(Exception failure){return OfflineDegradation.Verdict.CONSERVATIVE;}
    }
}
