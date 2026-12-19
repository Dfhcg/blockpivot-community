package com.blockpivot.platform.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.blockpivot.platform.api.TierCatalog;
import com.blockpivot.platform.signature.HmacRequestVerifier;
import com.blockpivot.platform.signature.HmacSignature;
import com.blockpivot.platform.signature.ResponseSigner;
import com.blockpivot.platform.sites.SiteBindingDirectory;
import com.blockpivot.site.PlatformClient;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * End-to-end coverage of the site machine protocol over the real {@link PlatformHttpApi}, driven by the
 * real {@link PlatformClient}: request signatures are checked by the production verifier, and every
 * response is checked by the production response-signature path. A stub HTTP layer here would have
 * proven nothing about the wiring that actually ships.
 *
 * <p>These endpoints did not exist before: the contract asks for {@code POST /v1/site/authorize} and
 * {@code POST /v1/site/heartbeat}, while the dispatcher answered 405 to every non-GET method beyond
 * login and grant administration.
 */
class SiteMachineEndpointTest {

    private static final UUID SITE_A = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID SITE_B = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final byte[] RESPONSE_KEY = filled((byte) 11);

    private static final String KEY_ACTIVE = "key_active";
    private static final String KEY_SUSPENDED = "key_suspended";
    private static final String KEY_FINGERPRINT = "key_fingerprint";
    private static final String KEY_ORPHAN = "key_orphan"; // secret known, binding absent
    private static final String DIGEST = "ab".repeat(32);

    private static byte[] filled(byte value) {
        byte[] out = new byte[32];
        java.util.Arrays.fill(out, value);
        return out;
    }

    /** In-memory directory that records every last_seen write, so "heartbeat only touches" is observable. */
    private static final class Memory implements SiteBindingDirectory {
        final Map<String, KeyBinding> bindings = new LinkedHashMap<>();
        final List<String> touches = new ArrayList<>();

        Memory() {
            bindings.put(KEY_ACTIVE, new KeyBinding(SITE_A, KEY_ACTIVE, "active", null, 3, 7L, null));
            bindings.put(KEY_SUSPENDED, new KeyBinding(SITE_B, KEY_SUSPENDED, "suspended", null, 5, 2L,
                Instant.ofEpochSecond(1_700_000_000L)));
            bindings.put(KEY_FINGERPRINT, new KeyBinding(SITE_A, KEY_FINGERPRINT, "active", DIGEST, 3, 4L, null));
        }

        @Override public KeyBinding findByKeyId(String keyId) { return bindings.get(keyId); }

        @Override public boolean touchLastSeen(UUID siteId, String keyId, Instant at) {
            KeyBinding binding = bindings.get(keyId);
            if (binding == null || !binding.authorising() || !binding.siteId().equals(siteId)) return false;
            touches.add(keyId);
            bindings.put(keyId, new KeyBinding(binding.siteId(), binding.keyId(), binding.status(),
                binding.fingerprintDigestHex(), binding.graceDays(), binding.version(), at));
            return true;
        }
    }

    private static final class Harness implements AutoCloseable {
        final PlatformHttpApi api;
        final Memory directory;
        final Set<String> reservedNonces = new HashSet<>();

        Harness(Memory directory) throws IOException {
            this.directory = directory;
            HmacRequestVerifier verifier = new HmacRequestVerifier(SiteMachineEndpointTest::secretFor,
                (keyId, digest, expiresAt, now) ->
                    reservedNonces.add(java.util.HexFormat.of().formatHex(digest)));
            api = new PlatformHttpApi(verifier, keyId -> null, new TierCatalog(List::of),
                new PlatformRateLimiter(10_000, Duration.ofSeconds(60)),
                new ResponseSigner(RESPONSE_KEY), null, null, null,
                new LoginFailureTracker(5, 900), null, null,
                new InetSocketAddress("127.0.0.1", 0));
            api.attachSiteMachine(directory);
            api.start();
        }

        PlatformClient client(String keyId) {
            return new PlatformClient(URI.create("http://127.0.0.1:" + api.address().getPort()),
                keyId, secretFor(keyId), RESPONSE_KEY, Duration.ofSeconds(5));
        }

        @Override public void close() { api.stop(); }
    }

    /** Secrets the verifier can resolve. KEY_ORPHAN has a secret but deliberately no binding row. */
    private static byte[] secretFor(String keyId) {
        if (keyId == null) return null;
        switch (keyId) {
            case KEY_ACTIVE: return filled((byte) 1);
            case KEY_SUSPENDED: return filled((byte) 2);
            case KEY_FINGERPRINT: return filled((byte) 3);
            case KEY_ORPHAN: return filled((byte) 4);
            default: return null;
        }
    }

    private static String body(String keyId, UUID siteId, String fingerprint, Long version) {
        StringBuilder json = new StringBuilder("{\"siteId\":\"").append(siteId)
            .append("\",\"keyId\":\"").append(keyId).append('"');
        if (fingerprint != null) json.append(",\"fingerprintDigestHex\":\"").append(fingerprint).append('"');
        if (version != null) json.append(",\"bindingVersion\":").append(version);
        return json.append('}').toString();
    }

    @Test void authorizeReturnsAuthoritativeStateAndIsResponseSigned() throws Exception {
        Memory directory = new Memory();
        try (Harness harness = new Harness(directory)) {
            PlatformClient client = harness.client(KEY_ACTIVE);
            try {
                PlatformClient.Response response = client.send("POST", "/v1/site/authorize", null,
                    body(KEY_ACTIVE, SITE_A, null, null).getBytes(StandardCharsets.UTF_8), Map.of());
                assertEquals(200, response.status(), "body was: " + response.bodyText());
                // Positive control for the whole file: if response signing were skipped on this route
                // the client would have thrown, and every assertion below would be unreachable.
                assertTrue(response.signatureVerified(), "machine responses must be signed");
                String text = response.bodyText();
                assertTrue(text.contains("\"authorized\":true"), text);
                assertTrue(text.contains("\"status\":\"active\""), text);
                assertTrue(text.contains("\"bindingVersion\":7"), text);
                assertTrue(text.contains("\"graceDays\":3"), text);
                assertTrue(text.contains("\"serverTime\""), text);
                assertTrue(text.startsWith("{\"data\":"), "must use the platform data envelope: " + text);
                assertTrue(text.contains("\"traceId\""), text);
                // The contract forbids game data in these responses.
                assertFalse(text.contains("player"), text);
            } finally {
                client.close();
            }
        }
    }

    @Test void heartbeatMovesLastSeenAndReportsIt() throws Exception {
        Memory directory = new Memory();
        try (Harness harness = new Harness(directory)) {
            PlatformClient client = harness.client(KEY_ACTIVE);
            try {
                long before = Instant.now().getEpochSecond();
                PlatformClient.Response response = client.send("POST", "/v1/site/heartbeat", null,
                    body(KEY_ACTIVE, SITE_A, null, 7L).getBytes(StandardCharsets.UTF_8), Map.of());
                assertTrue(response.signatureVerified());
                assertEquals(200, response.status(), "body was: " + response.bodyText());
                String text = response.bodyText();
                assertTrue(text.contains("\"lastSeenAt\":"), text);
                int index = text.indexOf("\"lastSeenAt\":") + "\"lastSeenAt\":".length();
                long reported = Long.parseLong(text.substring(index).split("[,}]")[0]);
                assertTrue(reported >= before, "reported lastSeenAt " + reported + " < " + before);
                assertEquals(List.of(KEY_ACTIVE), directory.touches);
                assertEquals(reported, directory.bindings.get(KEY_ACTIVE).lastSeenAt().getEpochSecond());
            } finally {
                client.close();
            }
        }
    }

    /** A suspended key authenticates (its signature is real) but is never authorised or marked seen. */
    @Test void suspendedBindingIsReportedNotAuthorisedAndNeverTouched() throws Exception {
        Memory directory = new Memory();
        try (Harness harness = new Harness(directory)) {
            PlatformClient client = harness.client(KEY_SUSPENDED);
            try {
                PlatformClient.Response authorize = client.send("POST", "/v1/site/authorize", null,
                    body(KEY_SUSPENDED, SITE_B, null, null).getBytes(StandardCharsets.UTF_8), Map.of());
                assertEquals(200, authorize.status(), "body was: " + authorize.bodyText());
                String text = authorize.bodyText();
                assertTrue(text.contains("\"authorized\":false"), text);
                assertTrue(text.contains("\"status\":\"suspended\""), text);

                PlatformClient.Response heartbeat = client.send("POST", "/v1/site/heartbeat", null,
                    body(KEY_SUSPENDED, SITE_B, null, null).getBytes(StandardCharsets.UTF_8), Map.of());
                assertEquals(200, heartbeat.status(), "body was: " + heartbeat.bodyText());
                assertTrue(heartbeat.bodyText().contains("\"authorized\":false"), heartbeat.bodyText());
                // "the site was seen" and "the site may act" must stay separate facts.
                assertTrue(directory.touches.isEmpty(), "suspended key must not move last_seen_at");
                assertTrue(heartbeat.bodyText().contains("\"lastSeenAt\":1700000000"),
                    "stale lastSeenAt must be reported unchanged: " + heartbeat.bodyText());
            } finally {
                client.close();
            }
        }
    }

    @Test void fingerprintDigestIsEnforcedWhenTheBindingCarriesOne() throws Exception {
        Memory directory = new Memory();
        try (Harness harness = new Harness(directory)) {
            PlatformClient client = harness.client(KEY_FINGERPRINT);
            try {
                PlatformClient.Response mismatch = client.send("POST", "/v1/site/authorize", null,
                    body(KEY_FINGERPRINT, SITE_A, "cd".repeat(32), null).getBytes(StandardCharsets.UTF_8),
                    Map.of());
                assertEquals(403, mismatch.status());
                assertEquals("FORBIDDEN", mismatch.errorCode());
                assertTrue(mismatch.signatureVerified(), "even a refusal must be verifiable");

                PlatformClient.Response absent = client.send("POST", "/v1/site/authorize", null,
                    body(KEY_FINGERPRINT, SITE_A, null, null).getBytes(StandardCharsets.UTF_8), Map.of());
                assertEquals(403, absent.status(), "omitting the digest must not pass");

                // Positive control: the same binding authorises when the digest matches, so the two
                // refusals above are about the digest and not about the route being broken.
                PlatformClient.Response match = client.send("POST", "/v1/site/authorize", null,
                    body(KEY_FINGERPRINT, SITE_A, DIGEST, null).getBytes(StandardCharsets.UTF_8), Map.of());
                assertEquals(200, match.status(), "body was: " + match.bodyText());
                assertTrue(match.bodyText().contains("\"authorized\":true"), match.bodyText());
            } finally {
                client.close();
            }
        }
    }

    @Test void siteIdMustMatchTheBinding() throws Exception {
        Memory directory = new Memory();
        try (Harness harness = new Harness(directory)) {
            PlatformClient client = harness.client(KEY_ACTIVE);
            try {
                PlatformClient.Response response = client.send("POST", "/v1/site/authorize", null,
                    body(KEY_ACTIVE, SITE_B, null, null).getBytes(StandardCharsets.UTF_8), Map.of());
                assertEquals(403, response.status());
                assertTrue(directory.touches.isEmpty());
            } finally {
                client.close();
            }
        }
    }

    /**
     * A signed body whose key id differs from the signed header must not be able to act as the header
     * key: otherwise a request captured for one binding could be replayed under another binding's
     * identity by rewriting only the header.
     */
    @Test void bodyKeyIdMustEqualHeaderKeyId() throws Exception {
        Memory directory = new Memory();
        try (Harness harness = new Harness(directory)) {
            // Signed with KEY_ACTIVE's secret and header, body claims KEY_SUSPENDED.
            String mismatched = body(KEY_SUSPENDED, SITE_B, null, null);
            PlatformClient client = harness.client(KEY_ACTIVE);
            try {
                PlatformClient.Response response = client.send("POST", "/v1/site/authorize", null,
                    mismatched.getBytes(StandardCharsets.UTF_8), Map.of());
                assertEquals(400, response.status(), "body was: " + response.bodyText());
                assertTrue(response.signatureVerified());
            } finally {
                client.close();
            }
        }
    }

    @Test void knownSecretWithoutBindingFailsClosed() throws Exception {
        Memory directory = new Memory();
        try (Harness harness = new Harness(directory)) {
            PlatformClient client = harness.client(KEY_ORPHAN);
            try {
                PlatformClient.Response response = client.send("POST", "/v1/site/authorize", null,
                    body(KEY_ORPHAN, SITE_A, null, null).getBytes(StandardCharsets.UTF_8), Map.of());
                assertEquals(401, response.status(), "body was: " + response.bodyText());
                assertEquals("AUTH_REQUIRED", response.errorCode());
            } finally {
                client.close();
            }
        }
    }

    @Test void rejectsGetAndUnsignedRequests() throws Exception {
        Memory directory = new Memory();
        try (Harness harness = new Harness(directory)) {
            PlatformClient client = harness.client(KEY_ACTIVE);
            try {
                PlatformClient.Response wrongMethod = client.send("GET", "/v1/site/authorize", null,
                    new byte[0], Map.of());
                assertEquals(405, wrongMethod.status(), "body was: " + wrongMethod.bodyText());
            } finally {
                client.close();
            }
            java.net.http.HttpClient raw = java.net.http.HttpClient.newHttpClient();
            java.net.http.HttpRequest unsigned = java.net.http.HttpRequest.newBuilder(
                    URI.create("http://127.0.0.1:" + harness.api.address().getPort() + "/v1/site/authorize"))
                .timeout(Duration.ofSeconds(5))
                .POST(java.net.http.HttpRequest.BodyPublishers.ofString(
                    body(KEY_ACTIVE, SITE_A, null, null)))
                .build();
            assertEquals(401, raw.send(unsigned, java.net.http.HttpResponse.BodyHandlers.ofByteArray())
                .statusCode(), "an unsigned machine request must not be processed");
        }
    }

    /**
     * Replay protection at the protocol level: the same nonce (hence the same signature) may be spent
     * once. Built by hand because {@link PlatformClient} intentionally generates a fresh nonce per
     * request, so the client cannot produce a replay on its own.
     */
    @Test void reusesOfOneSignedRequestAreRejected() throws Exception {
        Memory directory = new Memory();
        try (Harness harness = new Harness(directory)) {
            String path = "/v1/site/heartbeat";
            byte[] payload = body(KEY_ACTIVE, SITE_A, null, null).getBytes(StandardCharsets.UTF_8);
            String nonce = HmacSignature.newNonce();
            long timestamp = Instant.now().getEpochSecond();
            String signature = HmacSignature.sign("POST", path, "", timestamp, nonce, payload,
                KEY_ACTIVE, secretFor(KEY_ACTIVE));
            java.net.http.HttpClient raw = java.net.http.HttpClient.newHttpClient();
            java.net.http.HttpRequest request = java.net.http.HttpRequest.newBuilder(
                    URI.create("http://127.0.0.1:" + harness.api.address().getPort() + path))
                .timeout(Duration.ofSeconds(5))
                .header("X-BP-Key-Id", KEY_ACTIVE)
                .header("X-BP-Timestamp", Long.toString(timestamp))
                .header("X-BP-Nonce", nonce)
                .header("X-BP-Content-SHA256", HmacSignature.sha256Hex(payload))
                .header("X-BP-Signature", signature)
                .POST(java.net.http.HttpRequest.BodyPublishers.ofByteArray(payload))
                .build();
            int first = raw.send(request, java.net.http.HttpResponse.BodyHandlers.ofByteArray())
                .statusCode();
            int second = raw.send(request, java.net.http.HttpResponse.BodyHandlers.ofByteArray())
                .statusCode();
            assertEquals(200, first, "first delivery of a valid signed request must succeed");
            assertEquals(409, second, "the same nonce must be rejected as a replay");
            assertEquals(1, directory.touches.size(), "a replayed heartbeat must not touch twice");
        }
    }

    @Test void tamperedBodyBreaksTheRequestSignature() throws Exception {
        Memory directory = new Memory();
        try (Harness harness = new Harness(directory)) {
            String path = "/v1/site/authorize";
            byte[] signed = body(KEY_ACTIVE, SITE_A, null, null).getBytes(StandardCharsets.UTF_8);
            byte[] altered = body(KEY_ACTIVE, SITE_A, null, 999L).getBytes(StandardCharsets.UTF_8);
            String nonce = HmacSignature.newNonce();
            long timestamp = Instant.now().getEpochSecond();
            String signature = HmacSignature.sign("POST", path, "", timestamp, nonce, signed,
                KEY_ACTIVE, secretFor(KEY_ACTIVE));
            java.net.http.HttpClient raw = java.net.http.HttpClient.newHttpClient();
            java.net.http.HttpRequest request = java.net.http.HttpRequest.newBuilder(
                    URI.create("http://127.0.0.1:" + harness.api.address().getPort() + path))
                .timeout(Duration.ofSeconds(5))
                .header("X-BP-Key-Id", KEY_ACTIVE)
                .header("X-BP-Timestamp", Long.toString(timestamp))
                .header("X-BP-Nonce", nonce)
                .header("X-BP-Content-SHA256", HmacSignature.sha256Hex(altered))
                .header("X-BP-Signature", signature)
                .POST(java.net.http.HttpRequest.BodyPublishers.ofByteArray(altered))
                .build();
            int status = raw.send(request, java.net.http.HttpResponse.BodyHandlers.ofByteArray())
                .statusCode();
            assertEquals(401, status, "signature covers the body, so editing it must fail");
            assertTrue(directory.touches.isEmpty());
        }
    }

    @Test void machineDirectoryAbsentYieldsNotFound() throws Exception {
        // Without attachSiteMachine the routes must not silently accept anything: 404, not 200.
        HmacRequestVerifier verifier = new HmacRequestVerifier(SiteMachineEndpointTest::secretFor,
            (keyId, digest, expiresAt, now) -> true);
        PlatformHttpApi api = new PlatformHttpApi(verifier, keyId -> null, new TierCatalog(List::of),
            new PlatformRateLimiter(10_000, Duration.ofSeconds(60)),
            new ResponseSigner(RESPONSE_KEY), null, null, null,
            new LoginFailureTracker(5, 900), null, null,
            new InetSocketAddress("127.0.0.1", 0));
        api.start();
        PlatformClient client = new PlatformClient(
            URI.create("http://127.0.0.1:" + api.address().getPort()), KEY_ACTIVE,
            secretFor(KEY_ACTIVE), RESPONSE_KEY, Duration.ofSeconds(5));
        try {
            PlatformClient.Response response = client.send("POST", "/v1/site/authorize", null,
                body(KEY_ACTIVE, SITE_A, null, null).getBytes(StandardCharsets.UTF_8), Map.of());
            assertEquals(404, response.status(), "body was: " + response.bodyText());
            assertNotNull(response.bodyText());
        } finally {
            client.close();
            api.stop();
        }
    }
}
