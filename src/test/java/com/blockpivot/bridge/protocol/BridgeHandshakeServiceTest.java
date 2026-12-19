package com.blockpivot.bridge.protocol;

import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class BridgeHandshakeServiceTest {
    private static final Instant NOW=Instant.parse("2026-12-15T00:00:00Z");
    private static String digest(Set<String> caps)throws Exception{return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(String.join("\n",new TreeSet<>(caps)).getBytes(StandardCharsets.UTF_8)));}
    @Test void negotiatesAdministratorIntersectionAndLeaseCounters()throws Exception{
        var granted=Set.of(BridgeCapabilities.PLAYER_INVENTORY_READ);var service=new BridgeHandshakeService(Clock.fixed(NOW,ZoneOffset.UTC),Duration.ofSeconds(90),30,8192,granted);
        var req=new HelloRequest(BridgeSchemas.HELLO,UUID.randomUUID(),LoaderKind.PAPER,"1.21.4","0.1.0",Set.of(BridgeCapabilities.PLAYER_INVENTORY_READ,BridgeCapabilities.SKILL_INVOKE),1);var response=service.hello(req);assertEquals(granted,response.grantedCapabilities());
        var wrong=new HeartbeatRequest(BridgeSchemas.HEARTBEAT,response.sessionId(),1,"f".repeat(64),NOW);assertFalse(service.heartbeat(wrong));
        var stale=new HeartbeatRequest(BridgeSchemas.HEARTBEAT,response.sessionId(),1,digest(granted),NOW.minusSeconds(301));assertFalse(service.heartbeat(stale));
        var beat=new HeartbeatRequest(BridgeSchemas.HEARTBEAT,response.sessionId(),1,digest(granted),NOW);assertTrue(service.heartbeat(beat));assertFalse(service.heartbeat(beat));assertEquals(1,service.activeSessions());service.revoke(response.sessionId());assertFalse(service.heartbeat(new HeartbeatRequest(BridgeSchemas.HEARTBEAT,response.sessionId(),2,digest(granted),NOW)));
    }
    @Test void rejectsUnsupportedSchemaCapabilitiesAndLimits(){assertThrows(IllegalArgumentException.class,()->new HelloRequest("wrong",UUID.randomUUID(),LoaderKind.PAPER,"1.21.4","1",Set.of(),1));assertThrows(IllegalArgumentException.class,()->new HelloRequest(BridgeSchemas.HELLO,UUID.randomUUID(),LoaderKind.PAPER,"1.21.4","1",Set.of("admin.root"),1));assertThrows(IllegalArgumentException.class,()->new BridgeHandshakeService(Clock.systemUTC(),Duration.ofSeconds(5),30,8192));}
    @Test void rejectsFutureHeartbeat()throws Exception{var service=new BridgeHandshakeService(Clock.fixed(NOW,ZoneOffset.UTC),Duration.ofSeconds(60),30,8192,Set.of());var req=new HelloRequest(BridgeSchemas.HELLO,UUID.randomUUID(),LoaderKind.FABRIC,"1.20.1","1",Set.of(),1);var r=service.hello(req);assertFalse(service.heartbeat(new HeartbeatRequest(BridgeSchemas.HEARTBEAT,r.sessionId(),1,digest(Set.of()),NOW.plusSeconds(301))));assertEquals(1,service.activeSessions());}
}
