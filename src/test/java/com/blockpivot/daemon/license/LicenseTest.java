package com.blockpivot.daemon.license;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import static org.junit.jupiter.api.Assertions.*;

class LicenseTest {
    private static final Instant NOW = Instant.parse("2026-06-01T00:00:00Z");

    private static KeyPair keypair() throws Exception {
        return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    }

    private static String issue(KeyPair pair, String plan, int seats, Instant expires) throws Exception {
        String payload = "code=C123|plan=" + plan + "|seats=" + seats
            + "|expires=" + expires + "|issued=" + NOW + "|nonce=abc";
        Signature signer = Signature.getInstance("Ed25519");
        signer.initSign(pair.getPrivate());
        signer.update(payload.getBytes(StandardCharsets.UTF_8));
        String sig = Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign());
        String body = Base64.getUrlEncoder().withoutPadding().encodeToString(payload.getBytes(StandardCharsets.UTF_8));
        return "BP1-" + body + "." + sig;
    }

    private static LicenseVerifier verifier(KeyPair pair) {
        return new LicenseVerifier(pair.getPublic().getEncoded(), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test void validCodeVerifiesAndCarriesPlanAndSeats() throws Exception {
        KeyPair pair = keypair();
        String code = issue(pair, "business", 20, NOW.plus(Duration.ofDays(30)));
        var result = verifier(pair).verify(code);
        assertTrue(result.valid(), result.reason());
        assertEquals("business", result.license().plan());
        assertEquals(20, result.license().seats());
    }

    @Test void expiredCodeIsRejected() throws Exception {
        KeyPair pair = keypair();
        String code = issue(pair, "pro", 8, NOW.minusSeconds(1));
        var result = verifier(pair).verify(code);
        assertFalse(result.valid());
        assertTrue(result.reason().contains("过期"));
    }

    @Test void tamperedPayloadIsRejected() throws Exception {
        KeyPair pair = keypair();
        String code = issue(pair, "pro", 8, NOW.plus(Duration.ofDays(10)));
        // 换掉 payload（提权到 business 99 席），签名不再匹配
        String[] parts = code.substring(4).split("\\.");
        String forgedPayload = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(("code=C123|plan=business|seats=99|expires=" + NOW.plus(Duration.ofDays(10)) + "|issued=" + NOW + "|nonce=abc").getBytes(StandardCharsets.UTF_8));
        String forged = "BP1-" + forgedPayload + "." + parts[1];
        assertFalse(verifier(pair).verify(forged).valid());
    }

    @Test void wrongKeyIsRejected() throws Exception {
        KeyPair signer = keypair();
        KeyPair other = keypair();
        String code = issue(signer, "pro", 5, NOW.plus(Duration.ofDays(10)));
        assertFalse(verifier(other).verify(code).valid());
    }

    @Test void malformedCodesAreRejected() {
        LicenseVerifier v = verifierQuiet();
        assertFalse(v.verify("").valid());
        assertFalse(v.verify("garbage").valid());
        assertFalse(v.verify("BP1-notbase64.notbase64").valid());
    }

    private static LicenseVerifier verifierQuiet() {
        try {
            return new LicenseVerifier(keypair().getPublic().getEncoded(), Clock.fixed(NOW, ZoneOffset.UTC));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test void storeRoundTripsAndReportsExpiry(@TempDir Path dir) throws Exception {
        LicenseStore store = new LicenseStore(dir.resolve("license.json"));
        assertNull(store.load());
        var activated = new LicenseStore.Activated("C123", "pro", 8, NOW.plus(Duration.ofDays(365)), NOW);
        store.save(activated);
        var loaded = store.load();
        assertNotNull(loaded);
        assertEquals("pro", loaded.plan());
        assertEquals(8, loaded.seats());
        assertFalse(loaded.expired(NOW));
        assertTrue(loaded.expired(NOW.plus(Duration.ofDays(400))));
    }
}
