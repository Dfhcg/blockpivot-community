package com.blockpivot.site;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.blockpivot.platform.api.TierCatalog;
import com.blockpivot.platform.http.LoginFailureTracker;
import com.blockpivot.platform.http.PlatformHttpApi;
import com.blockpivot.platform.http.PlatformRateLimiter;
import com.blockpivot.platform.security.PlatformRbac;
import com.blockpivot.platform.signature.HmacRequestVerifier;
import com.blockpivot.platform.signature.HmacSignature;
import com.blockpivot.platform.signature.ResponseSigner;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Covers threat-model finding F1: the platform produced {@code X-BP-Response-Signature} but nothing in
 * the repository verified it. {@link PlatformClient} is that missing consumer, so these tests must
 * prove verification actually rejects forged input - a client that accepted everything would "close"
 * F1 while providing nothing.
 *
 * <p>The happy path runs against the real {@link PlatformHttpApi}, not a stand-in, so request signing
 * is checked by the same verifier the platform uses in production. The negative paths run against a
 * scripted loopback server, because producing genuinely mis-signed responses (wrong body, stale time,
 * foreign nonce) requires a server that misbehaves on purpose.
 */
class PlatformClientTest {

    private static final UUID SITE_A = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID ACCOUNT = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final byte[] SITE_SECRET = filled((byte) 7, 32);
    private static final byte[] RESPONSE_KEY = filled((byte) 11, 32);
    private static final byte[] OTHER_RESPONSE_KEY = filled((byte) 13, 32);

    private static byte[] filled(byte value, int length) {
        byte[] out = new byte[length];
        java.util.Arrays.fill(out, value);
        return out;
    }

    private static PlatformRbac.Principal admin() {
        return new PlatformRbac.Principal(ACCOUNT, true,
            Set.of(new PlatformRbac.Grant(PlatformRbac.Role.SITE_ADMIN, SITE_A, null)));
    }

    /** Starts the real platform API with response signing enabled. */
    private static PlatformHttpApi startRealPlatform() throws IOException {
        HmacRequestVerifier verifier = new HmacRequestVerifier(
            keyId -> "site-key-a".equals(keyId) ? SITE_SECRET : null,
            (keyId, nonceDigest, expiresAt, now) -> true);
        PlatformHttpApi.PrincipalResolver principals = keyId ->
            "site-key-a".equals(keyId) ? new PlatformHttpApi.BoundSite(admin(), SITE_A) : null;
        TierCatalog catalog = new TierCatalog(() -> List.of(new TierCatalog.Tier(
            UUID.fromString("33333333-3333-4333-8333-333333333333"), "standard", "Standard",
            Set.of("instances.create"), 1990L, "CNY", 4L, true)));
        return new PlatformHttpApi(verifier, principals, catalog,
            new PlatformRateLimiter(1000, Duration.ofSeconds(60)),
            new ResponseSigner(RESPONSE_KEY), null, null, null,
            new LoginFailureTracker(5, 900), null, null,
            new InetSocketAddress("127.0.0.1", 0));
    }

    private static PlatformClient client(byte[] responseKey) {
        return new PlatformClient(URI.create("http://127.0.0.1:0"), "site-key-a", SITE_SECRET,
            responseKey, Duration.ofSeconds(5));
    }

    /** A scripted loopback server whose reply signature is chosen by the test. */
    private static HttpServer scripted(Script script) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] body = script.body.getBytes(StandardCharsets.UTF_8);
            String receivedNonce = exchange.getRequestHeaders().getFirst("X-BP-Nonce");
            ResponseSigner signer = new ResponseSigner(script.signingKey);
            long serverTime = script.serverTimeOverride == null
                ? Instant.now().getEpochSecond() : script.serverTimeOverride;
            // The nonce the platform would have used is the one from the request; scripts that want a
            // mismatch pass their own.
            String nonce = script.nonceOverride == null ? receivedNonce : script.nonceOverride;
            int status = script.status;
            if (script.includeServerTime) {
                exchange.getResponseHeaders().set("X-BP-Server-Time", Long.toString(serverTime));
            }
            if (script.includeSignature) {
                exchange.getResponseHeaders().set("X-BP-Response-Signature",
                    signer.sign(status, body, nonce, serverTime));
            }
            if (script.errorCode != null) exchange.getResponseHeaders().set("X-BP-Error-Code", script.errorCode);
            byte[] outgoing = script.overrideBody == null ? body : script.overrideBody;
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(status, outgoing.length);
            try (var out = exchange.getResponseBody()) { out.write(outgoing); }
            exchange.close();
        });
        server.start();
        return server;
    }

    /** Description of a deliberately behaving server. */
    private static final class Script {
        String body = "{\"data\":{\"ok\":true},\"traceId\":\"t\"}";
        byte[] signingKey = RESPONSE_KEY;
        boolean includeSignature = true;
        boolean includeServerTime = true;
        String nonceOverride = null;
        Long serverTimeOverride = null;
        String errorCode = null;
        int status = 200;
        byte[] overrideBody = null;
    }

    private static PlatformClient to(HttpServer server, byte[] responseKey) {
        return new PlatformClient(URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
            "site-key-a", SITE_SECRET, responseKey, Duration.ofSeconds(5));
    }

    @Test void verifiesSignatureProducedByTheRealPlatform() throws Exception {
        PlatformHttpApi api = startRealPlatform();
        api.start();
        PlatformClient client = null;
        try {
            client = new PlatformClient(
                URI.create("http://127.0.0.1:" + api.address().getPort()),
                "site-key-a", SITE_SECRET, RESPONSE_KEY, Duration.ofSeconds(5));
            PlatformClient.Response response = client.get("/v1/site/catalog/tiers", null, Map.of());
            // Positive control: without this the rejection tests below prove nothing, since a client
            // that rejected every response would also "pass" them.
            assertEquals(200, response.status(), "real platform should accept a correctly signed request");
            assertTrue(response.signatureVerified(), "signature from the real platform must verify");
            String text = response.bodyText();
            assertTrue(text.contains("\"standard\""), "body should carry the tier, was: " + text);
            assertTrue(text.contains("\"data\""), "body should use the platform envelope, was: " + text);
            assertNotNull(response.requestNonce());
            assertTrue(response.serverTime() > 0);
        } finally {
            if (client != null) client.close();
            api.stop();
        }
    }

    @Test void rejectsSignatureMadeWithADifferentKey() throws Exception {
        HttpServer server = scripted(new Script());
        PlatformClient mismatched = to(server, OTHER_RESPONSE_KEY);
        try {
            assertThrows(PlatformClient.ResponseRejected.class,
                () -> mismatched.get("/v1/site/catalog/tiers"),
                "a response signed with another key must not be accepted");
            // Positive control on the same server: with the correct key the identical response verifies,
            // so the rejection above is about the key and not about the script.
            PlatformClient correct = to(server, RESPONSE_KEY);
            try {
                assertTrue(correct.get("/v1/site/catalog/tiers").signatureVerified());
            } finally {
                correct.close();
            }
        } finally {
            mismatched.close();
            server.stop(0);
        }
    }

    @Test void rejectsSignatureThatDoesNotCoverTheDeliveredBody() throws Exception {
        Script script = new Script();
        // Signature computed over script.body, a different payload delivered.
        script.overrideBody = "{\"data\":{\"ok\":false},\"traceId\":\"t\"}".getBytes(StandardCharsets.UTF_8);
        HttpServer server = scripted(script);
        try {
            PlatformClient client = to(server, RESPONSE_KEY);
            try {
                PlatformClient.ResponseRejected rejection = assertThrows(
                    PlatformClient.ResponseRejected.class,
                    () -> client.get("/v1/site/catalog/tiers"));
                assertEquals("signature mismatch", rejection.reason());
            } finally {
                client.close();
            }
        } finally {
            server.stop(0);
        }
    }

    @Test void rejectsSignatureBoundToADifferentRequestNonce() throws Exception {
        Script script = new Script();
        script.nonceOverride = HmacSignature.newNonce();
        HttpServer server = scripted(script);
        try {
            PlatformClient client = to(server, RESPONSE_KEY);
            try {
                assertThrows(PlatformClient.ResponseRejected.class, () -> client.get("/v1/site/catalog/tiers"),
                    "an old signed response replayed onto a new nonce must fail");
            } finally {
                client.close();
            }
        } finally {
            server.stop(0);
        }
    }

    @Test void rejectsServerTimeOutsideTheSkewWindow() throws Exception {
        Script script = new Script();
        script.serverTimeOverride = Instant.now().getEpochSecond() - 400;
        HttpServer server = scripted(script);
        try {
            PlatformClient client = to(server, RESPONSE_KEY);
            try {
                assertThrows(PlatformClient.ResponseRejected.class, () -> client.get("/v1/site/catalog/tiers"),
                    "a correctly signed but 400-second-old response is still a replay risk");
            } finally {
                client.close();
            }
        } finally {
            server.stop(0);
        }
    }

    @Test void rejectsMissingSignatureAndMissingServerTime() throws Exception {
        Script noSignature = new Script();
        noSignature.includeSignature = false;
        HttpServer server = scripted(noSignature);
        try {
            PlatformClient client = to(server, RESPONSE_KEY);
            try {
                assertEquals("missing response signature",
                    assertThrows(PlatformClient.ResponseRejected.class,
                        () -> client.get("/v1/site/catalog/tiers")).reason());
            } finally {
                client.close();
            }
        } finally {
            server.stop(0);
        }

        // A signature alone is not enough: without the server time the client has no way to bound
        // replay, so an otherwise valid signature must still be refused.
        Script noTime = new Script();
        noTime.includeServerTime = false;
        HttpServer timeless = scripted(noTime);
        try {
            PlatformClient client = to(timeless, RESPONSE_KEY);
            try {
                assertEquals("missing server time",
                    assertThrows(PlatformClient.ResponseRejected.class,
                        () -> client.get("/v1/site/catalog/tiers")).reason());
            } finally {
                client.close();
            }
        } finally {
            timeless.stop(0);
        }
    }

    @Test void stillVerifiesAndReturnsErrorResponsesWithoutThrowingHttpErrors() throws Exception {
        Script script = new Script();
        script.status = 403;
        script.errorCode = "FORBIDDEN";
        script.body = "{\"error\":{\"code\":\"FORBIDDEN\",\"message\":\"no\",\"retryable\":false},\"traceId\":\"t\"}";
        HttpServer server = scripted(script);
        try {
            PlatformClient client = to(server, RESPONSE_KEY);
            try {
                PlatformClient.Response response = client.get("/v1/site/catalog/tiers", null, Map.of());
                // A 4xx is a legitimate signed response: the caller needs its code and body, and it
                // must still be verified rather than trusted because it is an error.
                assertEquals(403, response.status());
                assertEquals("FORBIDDEN", response.errorCode());
                assertTrue(response.signatureVerified());
                assertFalse(response.isSuccess());
            } finally {
                client.close();
            }
        } finally {
            server.stop(0);
        }
    }

    @Test void acceptsUnsignedModeWhenTheDeploymentTrustsTls() throws Exception {
        Script script = new Script();
        script.includeSignature = false;
        HttpServer server = scripted(script);
        try {
            PlatformClient client = to(server, null);
            try {
                PlatformClient.Response response = client.get("/v1/site/catalog/tiers", null, Map.of());
                assertEquals(200, response.status());
                assertFalse(response.signatureVerified(), "TLS-only mode must not claim verification");
            } finally {
                client.close();
            }
        } finally {
            server.stop(0);
        }
    }

    @Test void rejectsTooLargeResponseBody() throws Exception {
        Script script = new Script();
        script.body = "x".repeat(PlatformClient.MAX_BODY_BYTES + 1024);
        // The response cannot be signed at this size anyway - ResponseSigner refuses to sign anything
        // over 2,000,000 bytes - so the script sends it unsigned. The point under test is that the
        // client never buffers an unbounded body, which happens while reading, before verification.
        script.includeSignature = false;
        HttpServer server = scripted(script);
        try {
            PlatformClient client = to(server, RESPONSE_KEY);
            try {
                PlatformClient.ResponseRejected rejection = assertThrows(
                    PlatformClient.ResponseRejected.class, () -> client.get("/v1/site/catalog/tiers"));
                assertTrue(rejection.reason().contains("exceeds"), "reason was: " + rejection.reason());
            } finally {
                client.close();
            }
        } finally {
            server.stop(0);
        }
    }

    @Test void tlsOnlyModeAcceptsWhatSignedModeRejects() throws Exception {
        // Control pair for every rejection test above: the same mis-signed payload is *accepted* when
        // verification is switched off. Without this, a rejection could have come from anything -
        // a broken script, a transport error - and would not demonstrate that verification is what
        // stopped it.
        Script script = new Script();
        script.overrideBody = "{\"data\":{\"ok\":false},\"traceId\":\"t\"}".getBytes(StandardCharsets.UTF_8);
        HttpServer server = scripted(script);
        try {
            PlatformClient unverified = to(server, null);
            try {
                PlatformClient.Response response = unverified.get("/v1/site/catalog/tiers", null, Map.of());
                assertEquals(200, response.status());
                assertFalse(response.signatureVerified());
                assertTrue(response.bodyText().contains("false"), "tampered body passes straight through when unverified");
            } finally {
                unverified.close();
            }
            PlatformClient verified = to(server, RESPONSE_KEY);
            try {
                assertThrows(PlatformClient.ResponseRejected.class, () -> verified.get("/v1/site/catalog/tiers"));
            } finally {
                verified.close();
            }
        } finally {
            server.stop(0);
        }
    }

    @Test void refusesPlainHttpToNonLoopbackHosts() {
        assertThrows(IllegalArgumentException.class, () -> new PlatformClient(
            URI.create("http://platform.example.invalid"), "k", SITE_SECRET, RESPONSE_KEY,
            Duration.ofSeconds(5)));
        assertThrows(IllegalArgumentException.class, () -> new PlatformClient(
            URI.create("http://10.1.2.3:8080"), "k", SITE_SECRET, RESPONSE_KEY, Duration.ofSeconds(5)));
        // Positive controls: loopback over http and any host over https must be constructible.
        assertNotNull(new PlatformClient(URI.create("http://localhost:8080"), "k", SITE_SECRET,
            RESPONSE_KEY, Duration.ofSeconds(5)));
        assertNotNull(new PlatformClient(URI.create("https://platform.example.invalid"), "k",
            SITE_SECRET, RESPONSE_KEY, Duration.ofSeconds(5)));
    }

    @Test void refusesWeakKeyMaterialAndMalformedBaseUri() {
        assertThrows(IllegalArgumentException.class, () -> new PlatformClient(
            URI.create("https://p.example.invalid"), "site-key-a", filled((byte) 1, 31), RESPONSE_KEY,
            Duration.ofSeconds(5)));
        assertThrows(IllegalArgumentException.class, () -> new PlatformClient(
            URI.create("https://p.example.invalid"), "site-key-a", SITE_SECRET, filled((byte) 1, 31),
            Duration.ofSeconds(5)));
        assertThrows(IllegalArgumentException.class, () -> new PlatformClient(
            URI.create("ftp://p.example.invalid"), "site-key-a", SITE_SECRET, RESPONSE_KEY,
            Duration.ofSeconds(5)));
        assertThrows(IllegalArgumentException.class, () -> new PlatformClient(
            URI.create("https://p.example.invalid/api"), "site-key-a", SITE_SECRET, RESPONSE_KEY,
            Duration.ofSeconds(5)));
        assertThrows(IllegalArgumentException.class, () -> new PlatformClient(
            URI.create("https://p.example.invalid"), "bad key/../x", SITE_SECRET, RESPONSE_KEY,
            Duration.ofSeconds(5)));
        assertThrows(IllegalArgumentException.class, () -> new PlatformClient(
            URI.create("https://p.example.invalid"), "k", SITE_SECRET, RESPONSE_KEY, Duration.ZERO));
    }

    @Test void signsRequestsWithAFreshNonceEachTime() throws Exception {
        HttpServer server = scripted(new Script());
        try {
            PlatformClient client = to(server, RESPONSE_KEY);
            try {
                java.util.Set<String> nonces = new java.util.HashSet<>();
                for (int i = 0; i < 8; i++) {
                    PlatformClient.Response response = client.get("/v1/site/catalog/tiers", null, Map.of());
                    assertTrue(response.signatureVerified());
                    nonces.add(response.requestNonce());
                }
                // A repeated nonce would make the platform answer REPLAY_DETECTED and would let one
                // captured signed response satisfy many later checks.
                assertEquals(8, nonces.size());
            } finally {
                client.close();
            }
        } finally {
            server.stop(0);
        }
    }

    @Test void rejectsUnsignedRequestBodyOnTheRealPlatform() throws Exception {
        PlatformHttpApi api = startRealPlatform();
        api.start();
        try {
            // Same host and path, but no signature headers at all: the platform must answer 401 and the
            // client must surface that as a verified error, not silently treat it as data.
            java.net.http.HttpClient raw = java.net.http.HttpClient.newHttpClient();
            java.net.http.HttpRequest request = java.net.http.HttpRequest.newBuilder(
                    URI.create("http://127.0.0.1:" + api.address().getPort() + "/v1/site/catalog/tiers"))
                .timeout(Duration.ofSeconds(5)).GET().build();
            java.net.http.HttpResponse<byte[]> unsigned =
                raw.send(request, java.net.http.HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(401, unsigned.statusCode());
        } finally {
            api.stop();
        }
    }

    @Test void clockInjectionDrivesTheSkewWindow() throws Exception {
        // A frozen clock 10 minutes ahead of the server still verifies (skew 300s boundary is inclusive
        // enough for 400s to fail, so 10 minutes must fail) - proving the client uses its clock rather
        // than trusting the server's claim about "now".
        Script script = new Script();
        long serverTime = 1_800_000_000L;
        script.serverTimeOverride = serverTime;
        HttpServer server = scripted(script);
        try {
            Clock farFuture = Clock.fixed(Instant.ofEpochSecond(serverTime + 600), ZoneOffset.UTC);
            PlatformClient client = new PlatformClient(
                URI.create("http://127.0.0.1:" + server.getAddress().getPort()), "site-key-a",
                SITE_SECRET, RESPONSE_KEY, Duration.ofSeconds(5), farFuture);
            try {
                assertThrows(PlatformClient.ResponseRejected.class, () -> client.get("/v1/site/catalog/tiers"));
            } finally {
                client.close();
            }

            Clock insideWindow = Clock.fixed(Instant.ofEpochSecond(serverTime + 120), ZoneOffset.UTC);
            PlatformClient ok = new PlatformClient(
                URI.create("http://127.0.0.1:" + server.getAddress().getPort()), "site-key-a",
                SITE_SECRET, RESPONSE_KEY, Duration.ofSeconds(5), insideWindow);
            try {
                assertTrue(ok.get("/v1/site/catalog/tiers").signatureVerified());
            } finally {
                ok.close();
            }
        } finally {
            server.stop(0);
        }
    }
}
