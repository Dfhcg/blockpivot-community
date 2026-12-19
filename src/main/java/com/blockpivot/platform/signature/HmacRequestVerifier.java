package com.blockpivot.platform.signature;

import java.time.Instant;
import java.util.Objects;

/** Coordinates key resolution, HMAC verification, and atomic nonce reservation in that order. */
public final class HmacRequestVerifier {
    @FunctionalInterface public interface SecretResolver { byte[] resolve(String keyId); }
    @FunctionalInterface public interface NonceReservation { boolean reserve(String keyId, byte[] sha256Nonce, Instant expiresAt, Instant now) throws Exception; }
    public enum Result { ACCEPTED, INVALID, REPLAY }
    private final SecretResolver secrets;
    private final NonceReservation nonces;
    public HmacRequestVerifier(SecretResolver secrets, NonceReservation nonces) { this.secrets=Objects.requireNonNull(secrets);this.nonces=Objects.requireNonNull(nonces); }

    /** Returns INVALID for unknown keys and bad signatures without disclosing which check failed. */
    public Result verifyAndConsume(String method,String canonicalPath,String rawQuery,long timestamp,String nonce,byte[] body,String keyId,String signature,Instant now) throws Exception {
        Objects.requireNonNull(now);
        byte[] secret=secrets.resolve(keyId);
        if(secret==null)return Result.INVALID;
        // Clone so the wipe below never destroys a long-lived keyring entry handed back by the resolver.
        secret=secret.clone();
        try {
            long nowEpoch=now.getEpochSecond();
            if(!HmacSignature.verify(method,canonicalPath,rawQuery,timestamp,nonce,body,keyId,signature,secret,nowEpoch))return Result.INVALID;
        } finally { java.util.Arrays.fill(secret,(byte)0); }
        byte[] nonceBytes;
        try { nonceBytes=java.util.Base64.getUrlDecoder().decode(nonce); }
        catch(IllegalArgumentException e){return Result.INVALID;}
        byte[] digest;
        try { digest=java.security.MessageDigest.getInstance("SHA-256").digest(nonceBytes); }
        catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
        java.util.Arrays.fill(nonceBytes,(byte)0);
        try {
            Instant expiry=now.plusSeconds(600);
            return nonces.reserve(keyId,digest,expiry,now)?Result.ACCEPTED:Result.REPLAY;
        } finally { java.util.Arrays.fill(digest,(byte)0); }
    }

    public static NonceReservation jdbc(com.blockpivot.platform.persistence.JdbcNonceRepository repository) {
        Objects.requireNonNull(repository);
        return repository::consume;
    }

    public static NonceReservation inMemory(NonceStore store) {
        Objects.requireNonNull(store);
        return (keyId,digest,expiry,now)-> {
            byte[] nonceDigest=digest.clone();
            try { return store.consumeDigestForVerifier(keyId,nonceDigest,expiry,now); }
            finally { java.util.Arrays.fill(nonceDigest,(byte)0); }
        };
    }
}
