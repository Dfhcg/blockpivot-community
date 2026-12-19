package com.blockpivot.daemon.security;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Objects;

/** Constant-time API-key verifier. Production deployments should persist verifier material, not plaintext. */
public final class ApiKeyAuthenticator {
    private static final SecureRandom RNG=new SecureRandom();private static final int ITERATIONS=210_000,KEY_BITS=256,MAX_KEY_CHARS=512;
    private final byte[] salt,verifier;
    public ApiKeyAuthenticator(String key,byte[] suppliedSalt){Objects.requireNonNull(key,"cleartextKey");Objects.requireNonNull(suppliedSalt,"salt");if(suppliedSalt.length<16)throw new IllegalArgumentException("Salt must contain at least 128 bits");if(key.isEmpty()||key.length()>MAX_KEY_CHARS)throw new IllegalArgumentException("Invalid API key length");salt=suppliedSalt.clone();verifier=derive(key.toCharArray(),salt);}
    private ApiKeyAuthenticator(byte[] salt,byte[] verifier){if(salt==null||verifier==null||salt.length<16||verifier.length!=KEY_BITS/8)throw new IllegalArgumentException("Invalid verifier material");this.salt=salt.clone();this.verifier=verifier.clone();}
    public static String generateKey(){byte[] bytes=new byte[32];RNG.nextBytes(bytes);try{return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);}finally{Arrays.fill(bytes,(byte)0);}}
    public static ApiKeyAuthenticator fromStoredVerifier(String saltHex,String verifierHex){return new ApiKeyAuthenticator(HexFormat.of().parseHex(saltHex),HexFormat.of().parseHex(verifierHex));}
    public static StoredVerifier createStored(String cleartextKey){Objects.requireNonNull(cleartextKey);if(cleartextKey.isEmpty()||cleartextKey.length()>MAX_KEY_CHARS)throw new IllegalArgumentException("Invalid API key length");byte[] s=new byte[16];RNG.nextBytes(s);byte[] v=derive(cleartextKey.toCharArray(),s);try{return new StoredVerifier(HexFormat.of().formatHex(s),HexFormat.of().formatHex(v));}finally{Arrays.fill(v,(byte)0);Arrays.fill(s,(byte)0);}}
    public static ApiKeyAuthenticator fromEnvironmentKey(String key,String saltHex){byte[] s=HexFormat.of().parseHex(Objects.requireNonNull(saltHex));try{return new ApiKeyAuthenticator(key,s);}finally{Arrays.fill(s,(byte)0);}}
    public boolean authenticate(String candidate){if(candidate==null||candidate.isEmpty()||candidate.length()>MAX_KEY_CHARS)return false;byte[] actual=derive(candidate.toCharArray(),salt);try{return MessageDigest.isEqual(verifier,actual);}finally{Arrays.fill(actual,(byte)0);}}
    private static byte[] derive(char[] input,byte[] s){PBEKeySpec spec=new PBEKeySpec(input,s,ITERATIONS,KEY_BITS);try{return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();}catch(Exception e){throw new IllegalStateException("API key verifier unavailable",e);}finally{spec.clearPassword();Arrays.fill(input,'\0');}}
    public record StoredVerifier(String saltHex,String verifierHex) { }
}
