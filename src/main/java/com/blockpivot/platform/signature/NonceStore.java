package com.blockpivot.platform.signature;

import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;

/** In-process prototype nonce store; production must use PostgreSQL unique constraints across nodes. */
public final class NonceStore {
    private static final int MAX_ENTRIES=100_000;
    private final long retentionSeconds;
    private final ConcurrentHashMap<String,Long> seen=new ConcurrentHashMap<>();
    private long lastSweepSecond=Long.MIN_VALUE;
    public NonceStore(Duration retention){if(retention==null||retention.isZero()||retention.isNegative()||retention.toSeconds()<600)throw new IllegalArgumentException("Nonce retention must be at least 10 minutes");retentionSeconds=retention.toSeconds();}
    /** Hashes canonical 16-byte Base64URL nonce internally and atomically reserves it. */
    public boolean consumeNonce(String keyId,String nonce,long nowEpochSeconds){
        if(keyId==null||!keyId.matches("[A-Za-z0-9._-]{1,64}")||nowEpochSeconds<0)return false;byte[] bytes=null;
        try{bytes=java.util.Base64.getUrlDecoder().decode(nonce);if(bytes.length!=16||!java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes).equals(nonce))return false;return consumeDigest(keyId,HmacSignature.sha256Hex(bytes),nowEpochSeconds);}
        catch(RuntimeException e){return false;}finally{if(bytes!=null)java.util.Arrays.fill(bytes,(byte)0);}
    }
    private boolean consumeDigest(String keyId,String digest,long now){final long expiry;try{expiry=Math.addExact(now,retentionSeconds);}catch(ArithmeticException e){return false;}return reserveDigest(keyId,digest,expiry,now);}
    boolean consumeDigestForVerifier(String keyId,byte[] digest,java.time.Instant expiry,java.time.Instant now){if(keyId==null||!keyId.matches("[A-Za-z0-9._-]{1,64}")||digest==null||digest.length!=32||expiry==null||now==null||!expiry.isAfter(now))return false;return reserveDigest(keyId,java.util.HexFormat.of().formatHex(digest),expiry.getEpochSecond(),now.getEpochSecond());}
    private boolean reserveDigest(String keyId,String digest,long expiry,long now){
        if(now<0||expiry<=now)return false;
        String key=keyId+"|"+digest;
        synchronized(seen){
            // Sweeping the whole map on every call made consumption O(n) per request and O(n^2) to
            // fill; with the 100k ceiling that stalls the listener. Sweep at most once per second of
            // caller time so expired entries still free up without an unbounded per-call scan.
            if(now!=lastSweepSecond){
                seen.entrySet().removeIf(e->e.getValue()<=now);
                lastSweepSecond=now;
            }
            if(seen.containsKey(key)||seen.size()>=MAX_ENTRIES)return false;
            seen.put(key,expiry);return true;
        }
    }
    public int size(){return seen.size();}
}
