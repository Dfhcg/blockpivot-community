package com.blockpivot.platform.signature;

import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.util.Base64;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class NonceStoreTest {
    @Test void atomicallyConsumesExactlyOnceAndExpires() throws Exception {
        var store = new NonceStore(Duration.ofMinutes(10));
        // consumeNonce takes a canonical base64url-encoded 16-byte nonce, not a hex digest: it
        // decodes the value, requires exactly 16 bytes, and rejects anything that does not
        // re-encode identically. A 64-char hex string is a malformed nonce and would be refused
        // before reaching the reservation logic, so the test must supply a real nonce to exercise
        // the single-use guarantee it is named for.
        byte[] raw = new byte[16];
        java.util.Arrays.fill(raw, (byte) 0x2a);
        String nonce = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        int contenders = 64; var start = new CountDownLatch(1); var done = new CountDownLatch(contenders); var successes = new AtomicInteger();
        for (int i=0;i<contenders;i++) new Thread(() -> { try { start.await(); if (store.consumeNonce("key_1", nonce, 1_800_000_000L)) successes.incrementAndGet(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } finally { done.countDown(); } }).start();
        start.countDown(); done.await(); assertEquals(1, successes.get());
        assertFalse(store.consumeNonce("key_1", nonce, 1_800_000_001L));
        assertTrue(store.consumeNonce("key_1", nonce, 1_800_000_601L));
    }

    @Test void rejectsMalformedNonces() {
        var store = new NonceStore(Duration.ofMinutes(10));
        // A hex digest is the wrong shape entirely. Accepting it would let one nonce have several
        // accepted spellings, defeating the canonical-encoding check that prevents that.
        assertFalse(store.consumeNonce("key_1", "a".repeat(64), 1_800_000_000L));
        // 15 and 17 bytes are not the required 16.
        assertFalse(store.consumeNonce("key_1", Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[15]), 1_800_000_000L));
        assertFalse(store.consumeNonce("key_1", Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[17]), 1_800_000_000L));
        // Padded base64 is not the canonical form and must not be treated as the same nonce.
        assertFalse(store.consumeNonce("key_1", Base64.getUrlEncoder().encodeToString(new byte[16]), 1_800_000_000L));
        // Bad key ids are refused rather than stored under an unexpected key.
        assertFalse(store.consumeNonce("bad key!", Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[16]), 1_800_000_000L));
        assertEquals(0, store.size());
    }
}
