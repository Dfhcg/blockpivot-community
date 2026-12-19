package com.blockpivot.platform.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Projection key derivation and the unsigned/seal pairing that {@code POST /v1/site/refresh} relies on.
 *
 * <p>The derivation exists so a signature made for request authentication cannot be reused as a
 * projection signature, and so neither key is the raw provisioned secret. Both platform and site call
 * this same function; if the two ever diverge, every heartbeat fails verification, which is the loud
 * direction of failure. The tests below pin the exact expected digest so a change is deliberate.
 */
class ProjectionSignatureDerivationTest {

    private static final UUID SITE = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final Instant FETCHED = Instant.parse("2026-12-17T05:00:00Z");
    private static final Instant VALID_UNTIL = FETCHED.plusSeconds(900);

    private static byte[] filled(byte value) {
        byte[] out = new byte[32];
        Arrays.fill(out, value);
        return out;
    }

    @Test void derivesDeterministicallyAndSeparatelyFromTheRequestSecret() {
        byte[] secret = filled((byte) 9);
        byte[] first = ProjectionSignature.deriveProjectionKey(secret);
        byte[] second = ProjectionSignature.deriveProjectionKey(secret.clone());
        assertEquals(32, first.length);
        assertTrue(Arrays.equals(first, second), "derivation must be reproducible across calls and JVMs");
        assertFalse(Arrays.equals(first, secret),
            "the projection key must not be the request secret; that would merge two signature purposes");
        assertFalse(Arrays.equals(first, ProjectionSignature.deriveProjectionKey(filled((byte) 10))),
            "different site secrets must derive different projection keys");
    }

    @Test void rejectsWeakSecrets() {
        assertThrows(IllegalArgumentException.class, () -> ProjectionSignature.deriveProjectionKey(new byte[31]));
        assertThrows(NullPointerException.class, () -> ProjectionSignature.deriveProjectionKey(null));
    }

    /**
     * The exact digest for a fixed input. This is a regression pin, not a vector from a specification:
     * if it changes, the platform and every cached site projection change together and old caches stop
     * verifying - which is precisely why the value should never move by accident.
     */
    @Test void derivationVectorIsPinned() {
        // Literal produced once by running the implementation; if this fails, the derivation changed, which
        // invalidates every projection the site has cached. Changing it must be a deliberate act.
        assertEquals("32fa1258f8045742e7edd1b5816380112a1ad5cda430b3dddab2b8e7b0ecec9c",
            java.util.HexFormat.of().formatHex(ProjectionSignature.deriveProjectionKey(filled((byte) 9))));
        assertEquals("edef71ecb43179a469e6f4add39d5e5857c7c543446f9208c49938371f1627d0",
            java.util.HexFormat.of().formatHex(ProjectionSignature.deriveProjectionKey(filled((byte) 1))));
    }

    @Test void sealProducesMetadataThatVerifiesAndPlaceholderNeverLeaksIntoInput() {
        byte[] key = ProjectionSignature.deriveProjectionKey(filled((byte) 9));
        byte[] plaintext = "{\"version\":1}".getBytes(StandardCharsets.UTF_8);
        ProjectionCache.Metadata unsigned = ProjectionSignature.unsigned(SITE, 7L, 4L, 12L,
            FETCHED, VALID_UNTIL, FETCHED);
        assertTrue(Arrays.equals(new byte[32], unsigned.sourceSignature()),
            "unsigned metadata carries a placeholder until seal replaces it");
        ProjectionCache.Metadata sealed = ProjectionSignature.seal(key, unsigned, plaintext);
        assertEquals(32, sealed.sourceSignature().length);
        assertEquals(7L, sealed.bindingVersion());
        assertEquals(VALID_UNTIL, sealed.validUntil());
        assertTrue(ProjectionSignature.verify(key, sealed, plaintext, sealed.sourceSignature()));

        // The placeholder must not be part of the MAC input: re-signing the same fields with a different
        // placeholder has to produce the identical signature.
        ProjectionCache.Metadata otherPlaceholder = new ProjectionCache.Metadata(SITE, 7L, 4L, 12L,
            FETCHED, VALID_UNTIL, FETCHED, filled((byte) 77));
        assertTrue(Arrays.equals(sealed.sourceSignature(),
            ProjectionSignature.sign(key, otherPlaceholder, plaintext)),
            "the signature field itself must not be signed");
    }

    @Test void everySignedMetadataFieldIsTamperEvident() {
        byte[] key = ProjectionSignature.deriveProjectionKey(filled((byte) 9));
        byte[] plaintext = "{\"version\":1}".getBytes(StandardCharsets.UTF_8);
        ProjectionCache.Metadata sealed = ProjectionSignature.seal(key,
            ProjectionSignature.unsigned(SITE, 7L, 4L, 12L, FETCHED, VALID_UNTIL, FETCHED), plaintext);
        byte[] signature = sealed.sourceSignature();
        assertTrue(ProjectionSignature.verify(key, sealed, plaintext, signature), "positive control");

        assertFalse(ProjectionSignature.verify(key, new ProjectionCache.Metadata(SITE, 8L, 4L, 12L,
            FETCHED, VALID_UNTIL, FETCHED, signature), plaintext, signature), "binding version is signed");
        assertFalse(ProjectionSignature.verify(key, new ProjectionCache.Metadata(SITE, 7L, 5L, 12L,
            FETCHED, VALID_UNTIL, FETCHED, signature), plaintext, signature), "subscription version is signed");
        assertFalse(ProjectionSignature.verify(key, new ProjectionCache.Metadata(SITE, 7L, 4L, 13L,
            FETCHED, VALID_UNTIL, FETCHED, signature), plaintext, signature), "tier revision is signed");
        assertFalse(ProjectionSignature.verify(key, new ProjectionCache.Metadata(SITE, 7L, 4L, 12L,
            FETCHED.plusSeconds(60), VALID_UNTIL, FETCHED, signature), plaintext, signature), "fetchedAt is signed");
        assertFalse(ProjectionSignature.verify(key, new ProjectionCache.Metadata(SITE, 7L, 4L, 12L,
            FETCHED, VALID_UNTIL.plusSeconds(86_400), FETCHED, signature), plaintext, signature),
            "validUntil is signed - extending a grace window must not be forgeable");
        assertFalse(ProjectionSignature.verify(key, new ProjectionCache.Metadata(SITE, 7L, 4L, 12L,
            FETCHED, VALID_UNTIL, FETCHED.plusSeconds(1), signature), plaintext, signature), "serverTime is signed");
        assertFalse(ProjectionSignature.verify(key, sealed,
            "{\"version\":2}".getBytes(StandardCharsets.UTF_8), signature), "content is signed by hash");
        assertFalse(ProjectionSignature.verify(ProjectionSignature.deriveProjectionKey(filled((byte) 10)),
            sealed, plaintext, signature), "another site's key must not verify");
    }
}
