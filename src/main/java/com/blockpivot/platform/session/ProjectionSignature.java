package com.blockpivot.platform.session;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Objects;

/**
 * Phase 6 projection signature prototype (HMAC-SHA-256, constant-time compare) per phase 1
 * section 8. The signed canonical input covers site id, binding/subscription/tier versions,
 * fetched_at, valid_until, server_time and the plaintext payload hash so neither metadata nor
 * capability set can be altered without detection. This is a symmetric HMAC applied at the
 * site/platform boundary; key provisioning and rotation are deployment concerns.
 */
public final class ProjectionSignature {
    public static final String ALGORITHM="BP-PROJECTION-HMAC-SHA256-V1";
    /** Domain-separation label: the projection key must never be the same bytes as the request key. */
    private static final String KEY_LABEL="BP-PROJECTION-KEY-V1";
    private ProjectionSignature() { }
    /**
     * Derives the projection signing key from the site's provisioned request secret.
     *
     * <p>The contract has one secret per site key, and reusing those exact bytes as the projection MAC
     * key would let a signature produced for one purpose be replayed as a signature for the other.
     * Derivation is a single HMAC (no HKDF needed for one 256-bit output): key = site secret,
     * message = a fixed label. Both ends must call this same method; it is deterministic for a given
     * secret and yields 32 bytes.
     */
    public static byte[] deriveProjectionKey(byte[] siteSecret){
        Objects.requireNonNull(siteSecret);
        if(siteSecret.length<32)throw new IllegalArgumentException("Site secret must be at least 256 bits");
        try{
            Mac mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(siteSecret,"HmacSHA256"));
            return mac.doFinal((KEY_LABEL+"|"+ALGORITHM).getBytes(StandardCharsets.UTF_8));
        }catch(java.security.GeneralSecurityException failure){throw new IllegalStateException(failure);}
    }
    /**
     * Builds metadata with a placeholder signature so it can be handed to {@link #sign}. The canonical
     * input covers the metadata fields and the plaintext hash - not the signature field itself - so the
     * placeholder never reaches the MAC; it exists only because the record requires a non-null value.
     */
    public static ProjectionCache.Metadata unsigned(java.util.UUID siteId,long bindingVersion,long subscriptionVersion,
            long tierRevision,java.time.Instant fetchedAt,java.time.Instant validUntil,java.time.Instant serverTime){
        return new ProjectionCache.Metadata(siteId,bindingVersion,subscriptionVersion,tierRevision,fetchedAt,validUntil,serverTime,new byte[32]);
    }
    /** Returns {@code unsigned} with its signature field replaced by the real projection signature. */
    public static ProjectionCache.Metadata seal(byte[] key,ProjectionCache.Metadata unsigned,byte[] plaintext){
        Objects.requireNonNull(unsigned);
        byte[] signature=sign(key,unsigned,plaintext);
        return new ProjectionCache.Metadata(unsigned.siteId(),unsigned.bindingVersion(),unsigned.subscriptionVersion(),
            unsigned.tierRevision(),unsigned.fetchedAt(),unsigned.validUntil(),unsigned.serverTime(),signature);
    }
    public static byte[] sign(byte[] key,ProjectionCache.Metadata metadata,byte[] plaintext){
        Objects.requireNonNull(key);Objects.requireNonNull(metadata);Objects.requireNonNull(plaintext);
        if(key.length<32)throw new IllegalArgumentException("Projection signing key must be at least 256 bits");
        try{
            Mac mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key,"HmacSHA256"));
            return mac.doFinal(canonical(metadata,plaintext).getBytes(StandardCharsets.UTF_8));
        }catch(java.security.GeneralSecurityException failure){throw new IllegalStateException(failure);}
    }
    /** Constant-time comparison; malformed or short signatures return false. */    public static boolean verify(byte[] key,ProjectionCache.Metadata metadata,byte[] plaintext,byte[] signature){
        if(key==null||key.length<32||metadata==null||plaintext==null||signature==null||signature.length!=32)return false;
        byte[] expected=sign(key,metadata,plaintext);
        try{return MessageDigest.isEqual(expected,signature);}finally{Arrays.fill(expected,(byte)0);}
    }
    private static String canonical(ProjectionCache.Metadata metadata,byte[] plaintext){
        return ALGORITHM
            +"\n"+metadata.siteId()
            +"\n"+metadata.bindingVersion()
            +"\n"+metadata.subscriptionVersion()
            +"\n"+metadata.tierRevision()
            +"\n"+metadata.fetchedAt()
            +"\n"+metadata.validUntil()
            +"\n"+metadata.serverTime()
            +"\n"+HexFormat.of().formatHex(sha256(plaintext));
    }
    private static byte[] sha256(byte[] value){
        try{return MessageDigest.getInstance("SHA-256").digest(value);}
        catch(java.security.NoSuchAlgorithmException failure){throw new IllegalStateException(failure);}
    }
}
