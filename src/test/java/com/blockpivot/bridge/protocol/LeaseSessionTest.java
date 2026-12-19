package com.blockpivot.bridge.protocol;

import org.junit.jupiter.api.Test;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class LeaseSessionTest {
    @Test void onlyOneConcurrentHeartbeatCounterAccepted(){Instant now=Instant.parse("2026-12-15T00:00:00Z");var session=new LeaseSession(UUID.randomUUID(),now.plusSeconds(60),Clock.fixed(now,ZoneOffset.UTC),Duration.ofMinutes(1));var start=new CountDownLatch(1);var done=new CountDownLatch(32);var success=new AtomicInteger();UUID id=session.sessionId();
        for(int i=0;i<32;i++)new Thread(()->{try{start.await();if(session.accept(new HeartbeatRequest(BridgeSchemas.HEARTBEAT,id,1,"c".repeat(64),now)))success.incrementAndGet();}catch(InterruptedException e){Thread.currentThread().interrupt();}finally{done.countDown();}}).start();
        start.countDown();try{done.await();}catch(InterruptedException e){Thread.currentThread().interrupt();fail(e);}assertEquals(1,success.get());
    }
}
