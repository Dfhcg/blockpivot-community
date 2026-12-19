package com.blockpivot.platform.security;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Objects;
import java.util.UUID;

/** Minimal stateless session token prototype; production needs TLS, rotation, CSRF strategy and revocation/version lookup. */
public final class SessionTokens {
    @FunctionalInterface public interface AuthVersionLookup { long currentVersion(UUID accountId) throws Exception; }
    public record Session(UUID accountId,long authVersion,Instant issuedAt,Instant expiresAt) { }
    private static final long MAX_TTL_SECONDS=900;
    private final String keyId;private final byte[] secret;private final Duration ttl;
    public SessionTokens(String keyId,byte[] secret,Duration ttl){if(keyId==null||!keyId.matches("[A-Za-z0-9._-]{1,64}")||secret==null||secret.length<32||ttl==null||ttl.isNegative()||ttl.isZero()||ttl.toSeconds()<1||ttl.toMillis()%1000!=0||ttl.toSeconds()>MAX_TTL_SECONDS)throw new IllegalArgumentException("Invalid session token configuration");this.keyId=keyId;this.secret=secret.clone();this.ttl=ttl;}
    public String issue(UUID accountId,long authVersion,Instant now){Objects.requireNonNull(accountId);Objects.requireNonNull(now);if(authVersion<1)throw new IllegalArgumentException("Invalid auth version");long iat=now.getEpochSecond(),exp=Math.addExact(iat,ttl.toSeconds());String payload=keyId+"\n"+accountId+"\n"+authVersion+"\n"+iat+"\n"+exp;String encoded=Base64.getUrlEncoder().withoutPadding().encodeToString(payload.getBytes(StandardCharsets.UTF_8));byte[] mac=mac(encoded);try{return encoded+"."+Base64.getUrlEncoder().withoutPadding().encodeToString(mac);}finally{java.util.Arrays.fill(mac,(byte)0);}}
    public Session verify(String token,Instant now,AuthVersionLookup versions)throws Exception{Objects.requireNonNull(now);Objects.requireNonNull(versions);if(token==null||token.length()>1024)return null;int dot=token.indexOf('.');if(dot<=0||dot!=token.lastIndexOf('.'))return null;String encoded=token.substring(0,dot),sigText=token.substring(dot+1);byte[] actual=null,expected=null,payloadBytes=null;try{actual=Base64.getUrlDecoder().decode(sigText);if(actual.length!=32||!Base64.getUrlEncoder().withoutPadding().encodeToString(actual).equals(sigText))return null;expected=mac(encoded);if(!MessageDigest.isEqual(actual,expected))return null;payloadBytes=Base64.getUrlDecoder().decode(encoded);if(!Base64.getUrlEncoder().withoutPadding().encodeToString(payloadBytes).equals(encoded))return null;String payload=new String(payloadBytes,StandardCharsets.UTF_8);String[] p=payload.split("\\n",-1);if(p.length!=5||!p[0].equals(keyId))return null;UUID account=UUID.fromString(p[1]);long version=Long.parseLong(p[2]),iat=Long.parseLong(p[3]),exp=Long.parseLong(p[4]),nowSec=now.getEpochSecond();if(version<1||nowSec<0||iat<0||exp<0||iat>nowSec||exp<=nowSec||exp<=iat||exp-iat>MAX_TTL_SECONDS||nowSec-iat>MAX_TTL_SECONDS||exp-iat!=ttl.toSeconds())return null;if(versions.currentVersion(account)!=version)return null;return new Session(account,version,Instant.ofEpochSecond(iat),Instant.ofEpochSecond(exp));}catch(RuntimeException e){return null;}finally{if(actual!=null)java.util.Arrays.fill(actual,(byte)0);if(expected!=null)java.util.Arrays.fill(expected,(byte)0);if(payloadBytes!=null)java.util.Arrays.fill(payloadBytes,(byte)0);}}
    private byte[] mac(String encoded){try{Mac m=Mac.getInstance("HmacSHA256");m.init(new SecretKeySpec(secret,"HmacSHA256"));return m.doFinal(encoded.getBytes(StandardCharsets.US_ASCII));}catch(java.security.GeneralSecurityException e){throw new IllegalStateException(e);}}
}
