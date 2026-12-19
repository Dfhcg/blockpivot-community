package com.blockpivot.bridge.protocol;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** In-memory hello/lease service. Credentials and RBAC belong to the daemon boundary. */
public final class BridgeHandshakeService {
    private static final int MAX_SESSIONS=10_000;
    private final Clock clock;private final Duration leaseDuration;private final int heartbeatSeconds,maxMessageBytes;
    private final Set<String> administratorGranted;
    private final Map<UUID,LeaseSession> sessions=new ConcurrentHashMap<>();
    private final Map<UUID,String> sessionCapabilityDigests=new ConcurrentHashMap<>();
    /** Last clock second at which expired sessions were swept; see sweepExpired(). */
    private long lastSweepSecond=Long.MIN_VALUE;
    /**
     * Removes expired sessions at most once per clock second. Sweeping on every hello made session
     * registration O(n) per call and O(n^2) to fill, so a busy daemon would slow every new handshake
     * as the session table grew.
     */
    private void sweepExpired(){
        long nowSecond=clock.instant().getEpochSecond();
        if(nowSecond==lastSweepSecond)return;
        sessions.entrySet().removeIf(e->{boolean expired=!e.getValue().isActive();if(expired)sessionCapabilityDigests.remove(e.getKey());return expired;});
        lastSweepSecond=nowSecond;
    }
    public BridgeHandshakeService(Clock clock,Duration leaseDuration,int heartbeatSeconds,int maxMessageBytes){this(clock,leaseDuration,heartbeatSeconds,maxMessageBytes,BridgeCapabilities.allowedValues());}
    public BridgeHandshakeService(Clock clock,Duration leaseDuration,int heartbeatSeconds,int maxMessageBytes,Set<String> administratorGranted){
        this.clock=java.util.Objects.requireNonNull(clock);this.leaseDuration=java.util.Objects.requireNonNull(leaseDuration);this.heartbeatSeconds=heartbeatSeconds;this.maxMessageBytes=maxMessageBytes;
        if(heartbeatSeconds<5||heartbeatSeconds>300||leaseDuration.compareTo(Duration.ofSeconds(heartbeatSeconds))<0||leaseDuration.compareTo(Duration.ofMinutes(5))>0||maxMessageBytes<256||maxMessageBytes>65536)throw new IllegalArgumentException("Invalid handshake limits");
        if(administratorGranted==null)throw new IllegalArgumentException("Administrator capability grant is required");this.administratorGranted=Set.copyOf(administratorGranted);
        if(this.administratorGranted.size()>32||this.administratorGranted.stream().anyMatch(c->!BridgeCapabilities.allowed(c)))throw new IllegalArgumentException("Invalid administrator capability grant");
    }
    public HelloResponse hello(HelloRequest request){
        if(request==null)throw new BridgeProtocolException("VALIDATION_FAILED","Hello request is required");
        synchronized(sessions){sweepExpired();if(sessions.size()>=MAX_SESSIONS)throw new BridgeProtocolException("CAPACITY_REACHED","Bridge session capacity reached");
            Instant now=clock.instant(),expiry=now.plus(leaseDuration);UUID id=UUID.randomUUID();Set<String> granted=CapabilityPolicy.negotiate(request.capabilities(),administratorGranted);sessions.put(id,new LeaseSession(id,expiry,clock,Duration.ofMinutes(5)));sessionCapabilityDigests.put(id,digestCapabilities(granted));return new HelloResponse(id,now,heartbeatSeconds,expiry,granted,maxMessageBytes);}
    }
    public boolean heartbeat(HeartbeatRequest heartbeat){if(heartbeat==null)return false;LeaseSession session=sessions.get(heartbeat.sessionId());if(session==null)return false;String expected=sessionCapabilityDigests.get(heartbeat.sessionId());if(expected==null||!MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),heartbeat.capabilityDigest().getBytes(StandardCharsets.US_ASCII))||!session.acceptsTime(heartbeat))return false;boolean accepted=session.accept(heartbeat);if(!session.isActive()){sessions.remove(heartbeat.sessionId(),session);sessionCapabilityDigests.remove(heartbeat.sessionId());}return accepted;}
    private static String digestCapabilities(Set<String> capabilities){try{return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(String.join("\n",new TreeSet<>(capabilities)).getBytes(StandardCharsets.UTF_8)));}catch(java.security.GeneralSecurityException e){throw new IllegalStateException(e);}}
    public void revoke(UUID id){if(id!=null){sessions.remove(id);sessionCapabilityDigests.remove(id);}}
    public int activeSessions(){synchronized(sessions){sweepExpired();return sessions.size();}}
}
