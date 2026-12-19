package com.blockpivot.daemon.security;

import org.junit.jupiter.api.Test;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class AdminApprovalVerifierTest {
    @Test void proofBindsActionSubjectAndIsSingleUse() {
        byte[] secret = new byte[32]; java.util.Arrays.fill(secret, (byte) 11);
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        var verifier = new AdminApprovalVerifier(secret, Clock.fixed(now, ZoneOffset.UTC), Duration.ofMinutes(2));
        UUID id = UUID.randomUUID();
        String proof = verifier.issue("instance.stop", "sha256:subject", id);
        assertTrue(verifier.verifyAndConsume(proof, "instance.stop", "sha256:subject", id));
        assertFalse(verifier.verifyAndConsume(proof, "instance.stop", "sha256:subject", id));
        assertFalse(verifier.verifyAndConsume(proof, "instance.start", "sha256:subject", id));
        assertFalse(verifier.verifyAndConsume(proof, "instance.stop", "different-subject", id));
    }

    @Test void proofReplayIsAtomicUnderConcurrency() throws Exception {
        byte[] secret=new byte[32];java.util.Arrays.fill(secret,(byte)5);var verifier=new AdminApprovalVerifier(secret,Clock.systemUTC(),Duration.ofMinutes(2));UUID id=UUID.randomUUID();String proof=verifier.issue("instance.stop","subject",id);
        var start=new java.util.concurrent.CountDownLatch(1);var done=new java.util.concurrent.CountDownLatch(32);var successes=new java.util.concurrent.atomic.AtomicInteger();
        for(int n=0;n<32;n++)new Thread(()->{try{start.await();if(verifier.verifyAndConsume(proof,"instance.stop","subject",id))successes.incrementAndGet();}catch(InterruptedException e){Thread.currentThread().interrupt();}finally{done.countDown();}}).start();
        start.countDown();done.await();assertEquals(1,successes.get());
    }

    @Test void rejectsExpiredProofAndWrongApprovalId() {
        byte[] secret = new byte[32]; java.util.Arrays.fill(secret, (byte) 3);
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        UUID id = UUID.randomUUID();
        var before = new AdminApprovalVerifier(secret, Clock.fixed(now, ZoneOffset.UTC), Duration.ofSeconds(2));
        String proof = before.issue("console.input", "target", id);
        var after = new AdminApprovalVerifier(secret, Clock.fixed(now.plusSeconds(3), ZoneOffset.UTC), Duration.ofSeconds(2));
        assertFalse(after.verifyAndConsume(proof, "console.input", "target", id));
        assertFalse(before.verifyAndConsume(proof, "console.input", "target", UUID.randomUUID()));
    }
}
