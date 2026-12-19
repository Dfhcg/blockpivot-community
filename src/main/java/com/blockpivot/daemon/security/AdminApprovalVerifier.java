package com.blockpivot.daemon.security;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Short-lived single-use HMAC approval proof. */
public final class AdminApprovalVerifier {
    private static final int MAX_USED=50_000;
    private final byte[] secret;private final Clock clock;private final Duration maxAge;private final ConcurrentHashMap<UUID,Long> used=new ConcurrentHashMap<>();
    private final ApprovalReplayStore replayStore;
    private long lastPruneSecond=Long.MIN_VALUE;
    public AdminApprovalVerifier(byte[] source,Clock clock,Duration maxAge){this(source,clock,maxAge,null);}
    /** @param replayStore optional durable store; when present a consumed id survives restarts while unexpired. */
    public AdminApprovalVerifier(byte[] source,Clock clock,Duration maxAge,ApprovalReplayStore replayStore){
        if(source==null||source.length<32)throw new IllegalArgumentException("Approval secret must be at least 256 bits");if(maxAge==null||maxAge.isZero()||maxAge.isNegative()||maxAge.toSeconds()<1)throw new IllegalArgumentException("Approval lifetime must be at least one second");secret=source.clone();this.clock=Objects.requireNonNull(clock);this.maxAge=maxAge;
        this.replayStore=replayStore;
        if(replayStore!=null){
            ApprovalReplayStore.Loaded loaded=replayStore.load();
            if(loaded.clean())for(ApprovalReplayStore.Entry entry:loaded.entries())used.putIfAbsent(entry.id(),entry.expiryEpochSeconds());
        }
    }
    public String issue(String action,String subject,UUID id){validateBinding(action,subject,id);long issued=clock.instant().getEpochSecond();return issued+"."+Base64.getUrlEncoder().withoutPadding().encodeToString(mac(payload(action,subject,id,issued)));}
    public boolean verifyAndConsume(String token,String action,String subject,UUID id){if(token==null||token.length()>256||id==null||!validBinding(action,subject))return false;String[] p=token.split("\\.",-1);if(p.length!=2||!p[0].matches("[0-9]{1,12}"))return false;byte[] supplied=null;try{long issued=Long.parseLong(p[0]),now=clock.instant().getEpochSecond();if(issued<0||issued>now+30||issued<now-maxAge.toSeconds())return false;supplied=Base64.getUrlDecoder().decode(p[1]);if(supplied.length!=32||!MessageDigest.isEqual(mac(payload(action,subject,id,issued)),supplied))return false;long expiry=Math.addExact(issued,maxAge.toSeconds());synchronized(used){
                // Pruning the whole map on every call was O(n) per approval and O(n^2) overall; at the
                // 50k ceiling that stalls the admin path. Prune at most once per second of clock time.
                if(now!=lastPruneSecond){used.entrySet().removeIf(e->e.getValue()<now);lastPruneSecond=now;}
                if(used.size()>=MAX_USED)return false;if(used.putIfAbsent(id,expiry)!=null)return false;
                if(replayStore!=null){try{replayStore.append(new ApprovalReplayStore.Entry(id,expiry),now);}catch(java.io.IOException failure){used.remove(id);return false;}}
                return true;}}catch(RuntimeException e){return false;}finally{if(supplied!=null)java.util.Arrays.fill(supplied,(byte)0);}}
    /** Returns the configured lifetime in seconds for callers that need to advertise expiry. */
    public long maxAgeSeconds(){return maxAge.toSeconds();}
    /** Number of approval ids currently tracked as consumed (bounded by MAX_USED). */
    public int trackedConsumedCount(){return used.size();}
    private static void validateBinding(String action,String subject,UUID id){if(id==null||!validBinding(action,subject))throw new IllegalArgumentException("Invalid approval binding");}
    private static boolean validBinding(String action,String subject){return action!=null&&subject!=null&&action.length()<=64&&subject.length()<=128&&action.indexOf('\n')<0&&subject.indexOf('\n')<0&&action.indexOf('\r')<0&&subject.indexOf('\r')<0;}
    private static String payload(String a,String s,UUID id,long t){return "BP-ADMIN-APPROVAL-V1\n"+a+"\n"+s+"\n"+id+"\n"+t;}
    private byte[] mac(String text){try{Mac m=Mac.getInstance("HmacSHA256");m.init(new SecretKeySpec(secret,"HmacSHA256"));return m.doFinal(text.getBytes(StandardCharsets.UTF_8));}catch(Exception e){throw new IllegalStateException("Approval verifier unavailable",e);}}
}
