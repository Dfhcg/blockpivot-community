package com.blockpivot.platform.session;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;

/**
 * Encrypted site projection cache prototype per phase 1 section 6: AES-256-GCM with a 96-bit
 * nonce, authenticated associated data tying the record to site and binding version, and record
 * fields fetched_at, valid_until, server_time, binding_version, subscription_version,
 * tier_revision, source_signature. Decryption failure, tampering or version rollback yields null
 * so the caller can fail closed; failed verification must never replace the cache.
 */
public final class ProjectionCache {
    public record Metadata(UUID siteId,long bindingVersion,long subscriptionVersion,long tierRevision,
                           Instant fetchedAt,Instant validUntil,Instant serverTime,byte[] sourceSignature) {
        public Metadata {
            Objects.requireNonNull(siteId);Objects.requireNonNull(fetchedAt);Objects.requireNonNull(validUntil);Objects.requireNonNull(serverTime);
            if(bindingVersion<1||subscriptionVersion<1||tierRevision<0)throw new IllegalArgumentException("Invalid cache version");
            if(sourceSignature==null||sourceSignature.length<1||sourceSignature.length>128)throw new IllegalArgumentException("Invalid signature");
            sourceSignature=sourceSignature.clone();
        }
    }
    private static final int NONCE_BYTES=12,TAG_BITS=128,KEY_BYTES=32,MAX_PLAINTEXT=64*1024;
    private static final SecureRandom RNG=new SecureRandom();
    private ProjectionCache() { }
    public static byte[] seal(byte[] key,Metadata metadata,byte[] plaintext)throws Exception {
        byte[] k=validateKey(key);
        if(metadata==null||plaintext==null||plaintext.length==0||plaintext.length>MAX_PLAINTEXT)throw new IllegalArgumentException("Invalid cache input");
        byte[] nonce=new byte[NONCE_BYTES];RNG.nextBytes(nonce);
        try{
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE,new SecretKeySpec(k,"AES"),new GCMParameterSpec(TAG_BITS,nonce));
            cipher.updateAAD(associatedData(metadata));
            byte[] ciphertext=cipher.doFinal(plaintext);
            return ByteBuffer.allocate(NONCE_BYTES+ciphertext.length).put(nonce).put(ciphertext).array();
        }finally{Arrays.fill(k,(byte)0);}
    }
    /** Returns plaintext only when authentication succeeds and metadata is well formed; otherwise null. */
    public record Opened(Metadata metadata,byte[] plaintext) { }
    public static Opened unseal(byte[] key,byte[] blob,Metadata expected)throws Exception {
        byte[] k=validateKey(key);
        if(blob==null||blob.length<=NONCE_BYTES+TAG_BITS/8||blob.length>NONCE_BYTES+TAG_BITS/8+MAX_PLAINTEXT||expected==null)return null;
        try{
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE,new SecretKeySpec(k,"AES"),new GCMParameterSpec(TAG_BITS,Arrays.copyOfRange(blob,0,NONCE_BYTES)));
            cipher.updateAAD(associatedData(expected));
            byte[] plaintext=cipher.doFinal(blob,NONCE_BYTES,blob.length-NONCE_BYTES);
            return new Opened(expected,plaintext);
        }catch(javax.crypto.AEADBadTagException failure){return null;}
        catch(java.security.GeneralSecurityException failure){return null;}
        finally{Arrays.fill(k,(byte)0);}
    }
    /** True when the incoming record would move any recorded version backwards. */
    public static boolean isRollback(Metadata current,Metadata incoming){
        if(current==null)return false;
        if(incoming==null)return true;
        return incoming.bindingVersion()<current.bindingVersion()
            ||incoming.subscriptionVersion()<current.subscriptionVersion()
            ||incoming.tierRevision()<current.tierRevision();
    }
    private static byte[] validateKey(byte[] key){
        if(key==null||key.length!=KEY_BYTES)throw new IllegalArgumentException("Projection cache key must be 256-bit");
        return key.clone();
    }
    private static byte[] associatedData(Metadata metadata){
        StringBuilder aad=new StringBuilder();
        aad.append("BP-PROJECTION-V1|").append(metadata.siteId()).append('|').append(metadata.bindingVersion()).append('|').append(metadata.subscriptionVersion()).append('|').append(metadata.tierRevision()).append('|').append(metadata.fetchedAt()).append('|').append(metadata.validUntil()).append('|').append(metadata.serverTime()).append('|');
        try{MessageDigest digest=MessageDigest.getInstance("SHA-256");digest.update(aad.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));digest.update(metadata.sourceSignature());return digest.digest();}
        catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
}
