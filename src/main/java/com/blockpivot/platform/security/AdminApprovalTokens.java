package com.blockpivot.platform.security;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Objects;
import java.util.UUID;

/** Single-use, principal/action/subject/payload-bound HMAC approval proof prototype. */
public final class AdminApprovalTokens {
    @FunctionalInterface public interface ApprovalReservation { boolean consume(UUID approvalId, Instant expiresAt, Instant now) throws Exception; }
    public enum Result { APPROVED, INVALID, REPLAY }
    private static final long MAX_TTL=300;
    private final String keyId;private final byte[] secret;private final Duration ttl;private final SecureRandom random=new SecureRandom();private final ApprovalReservation reservations;
    public AdminApprovalTokens(String keyId,byte[] secret,Duration ttl,ApprovalReservation reservations){if(keyId==null||!keyId.matches("[A-Za-z0-9._-]{1,64}")||secret==null||secret.length<32||ttl==null||ttl.isZero()||ttl.isNegative()||ttl.toSeconds()<1||ttl.toMillis()%1000!=0||ttl.toSeconds()>MAX_TTL)throw new IllegalArgumentException("Invalid approval configuration");this.keyId=keyId;this.secret=secret.clone();this.ttl=ttl;this.reservations=Objects.requireNonNull(reservations);}
    public String issue(UUID approver,UUID actor,String action,String subjectId,byte[] payload,Instant now){Objects.requireNonNull(approver);Objects.requireNonNull(actor);Objects.requireNonNull(now);validateBinding(action,subjectId,payload);if(approver.equals(actor))throw new IllegalArgumentException("Approver must differ from actor");byte[] idBytes=new byte[16];random.nextBytes(idBytes);UUID approvalId=uuid(idBytes);java.util.Arrays.fill(idBytes,(byte)0);long issued=now.getEpochSecond(),expires=Math.addExact(issued,ttl.toSeconds());String material=keyId+"\n"+approvalId+"\n"+approver+"\n"+actor+"\n"+action+"\n"+subjectId+"\n"+HmacDigest.sha256(payload)+"\n"+issued+"\n"+expires;byte[] materialBytes=material.getBytes(StandardCharsets.UTF_8);try{String encoded=Base64.getUrlEncoder().withoutPadding().encodeToString(materialBytes);byte[] mac=mac(encoded);try{return encoded+"."+Base64.getUrlEncoder().withoutPadding().encodeToString(mac);}finally{java.util.Arrays.fill(mac,(byte)0);}}finally{java.util.Arrays.fill(materialBytes,(byte)0);}}
    public Result consume(String token,UUID approver,UUID actor,String action,String subjectId,byte[] payload,Instant now)throws Exception{Objects.requireNonNull(now);validateBinding(action,subjectId,payload);if(token==null||token.length()>2048)return Result.INVALID;int dot=token.indexOf('.');if(dot<=0||dot!=token.lastIndexOf('.'))return Result.INVALID;String encoded=token.substring(0,dot),sig=token.substring(dot+1);byte[] supplied=null,expected=null,raw=null;try{supplied=Base64.getUrlDecoder().decode(sig);if(supplied.length!=32||!Base64.getUrlEncoder().withoutPadding().encodeToString(supplied).equals(sig))return Result.INVALID;expected=mac(encoded);if(!MessageDigest.isEqual(expected,supplied))return Result.INVALID;raw=Base64.getUrlDecoder().decode(encoded);if(!Base64.getUrlEncoder().withoutPadding().encodeToString(raw).equals(encoded))return Result.INVALID;String text=new String(raw,StandardCharsets.UTF_8);String[] p=text.split("\\n",-1);if(p.length!=9||!p[0].equals(keyId)||!p[3].equals(String.valueOf(actor))||!p[4].equals(action)||!p[5].equals(subjectId)||!p[6].equals(HmacDigest.sha256(payload)))return Result.INVALID;UUID id=UUID.fromString(p[1]),grantor=UUID.fromString(p[2]);if(!grantor.equals(approver)||approver.equals(actor))return Result.INVALID;long issued=Long.parseLong(p[7]),expires=Long.parseLong(p[8]),current=now.getEpochSecond();if(issued>current||expires<=current||expires<=issued||expires-issued>MAX_TTL||current-issued>MAX_TTL)return Result.INVALID;return reservations.consume(id,Instant.ofEpochSecond(expires),now)?Result.APPROVED:Result.REPLAY;}catch(RuntimeException e){return Result.INVALID;}finally{if(supplied!=null)java.util.Arrays.fill(supplied,(byte)0);if(expected!=null)java.util.Arrays.fill(expected,(byte)0);if(raw!=null)java.util.Arrays.fill(raw,(byte)0);}}
    private static void validateBinding(String action,String subject,byte[] payload){if(action==null||!action.matches("[a-z][a-z0-9._-]{0,95}")||subject==null||subject.isBlank()||subject.length()>256||subject.codePoints().anyMatch(Character::isISOControl)||payload==null||payload.length>65536)throw new IllegalArgumentException("Invalid approval binding");}
    private byte[] mac(String value){try{Mac m=Mac.getInstance("HmacSHA256");m.init(new SecretKeySpec(secret,"HmacSHA256"));return m.doFinal(value.getBytes(StandardCharsets.US_ASCII));}catch(java.security.GeneralSecurityException e){throw new IllegalStateException(e);}}
    private static UUID uuid(byte[] b){long msb=0,lsb=0;for(int i=0;i<8;i++)msb=(msb<<8)|(b[i]&255L);for(int i=8;i<16;i++)lsb=(lsb<<8)|(b[i]&255L);msb=(msb&0xffffffffffff0fffL)|0x4000;lsb=(lsb&0x3fffffffffffffffL)|0x8000000000000000L;return new UUID(msb,lsb);}
    private static final class HmacDigest{static String sha256(byte[] b){try{return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));}catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}}}
}
