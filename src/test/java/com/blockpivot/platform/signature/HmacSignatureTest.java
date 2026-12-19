package com.blockpivot.platform.signature;

import org.junit.jupiter.api.Test;
import java.time.Duration;
import static org.junit.jupiter.api.Assertions.*;

class HmacSignatureTest {
    @Test void canonicalizesQueryAndVerifiesBodyAndTime() {
        byte[] key = new byte[32]; java.util.Arrays.fill(key, (byte) 7);
        long now = 1_800_000_000L; String nonce = HmacSignature.newNonce(); byte[] body = "{\"a\":1}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        assertEquals(16, java.util.Base64.getUrlDecoder().decode(nonce).length);
        String sig = HmacSignature.sign("POST", "/v1/cards/redeem", "b=2&a=1", now, nonce, body, "k1", key);
        assertTrue(HmacSignature.verify("POST", "/v1/cards/redeem", "a=1&b=2", now, nonce, body, "k1", sig, key, now));
        assertFalse(HmacSignature.verify("POST", "/v1/cards/redeem", "a=1&b=3", now, nonce, body, "k1", sig, key, now));
        assertFalse(HmacSignature.verify("POST", "/v1/cards/redeem", "a=1&b=2", now, nonce, body, "k1", sig, key, now + 301));
        assertFalse(HmacSignature.verify("POST", "/v1/cards/redeem", "a=1&b=2", now, "not-a-nonce", body, "k1", sig, key, now));
        assertThrows(IllegalArgumentException.class, () -> HmacSignature.canonicalQuery("a=1&a=2"));
        assertThrows(IllegalArgumentException.class, () -> HmacSignature.canonicalQuery("bad=%Q0"));
        assertThrows(IllegalArgumentException.class, () -> HmacSignature.canonicalQuery("a=1&%61=2"));
        assertThrows(IllegalArgumentException.class, () -> HmacSignature.canonicalQuery("a=%C0%AF"));
        assertThrows(IllegalArgumentException.class, () -> HmacSignature.canonicalString("GET", "/v1/./admin", "", now, nonce, body, "k1"));
        assertThrows(IllegalArgumentException.class, () -> HmacSignature.canonicalString("GET", "/v1/%2e%2e/admin", "", now, nonce, body, "k1"));
    }
    @Test void nonceStoreIsAtomicAndExpires() {
        var store = new NonceStore(Duration.ofMinutes(10)); String nonce = HmacSignature.newNonce();
        assertTrue(store.consumeNonce("k1", nonce, 1_800_000_000L));
        assertFalse(store.consumeNonce("k1", nonce, 1_800_000_001L));
        assertTrue(store.consumeNonce("k1", nonce, 1_800_000_601L));
        assertFalse(store.consumeNonce("k1", "bad", 1_800_000_000L));
    }
}
