package com.blockpivot.platform.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.blockpivot.platform.api.TierCatalog;
import com.blockpivot.platform.session.ProjectionCache;
import com.blockpivot.platform.session.ProjectionSignature;
import com.blockpivot.platform.session.SiteHeartbeatClient;
import com.blockpivot.platform.signature.HmacRequestVerifier;
import com.blockpivot.platform.signature.ResponseSigner;
import com.blockpivot.platform.sites.SiteBindingDirectory;
import com.blockpivot.platform.sites.SiteSubscriptionCursor;
import com.blockpivot.site.PlatformClient;
import com.blockpivot.site.PlatformProjectionSource;
import com.blockpivot.site.SiteRefreshResponse;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * End-to-end coverage of {@code POST /v1/site/refresh} across the real HTTP API, the real signed
 * client, and the real site-side heartbeat consumer.
 *
 * <p>Three properties are what make this worth testing rather than eyeballing the renderer:
 * <ul>
 *   <li>the projection the site stores verifies under a key <b>derived</b> from the site secret, so a
 *       signature produced for request authentication cannot be replayed as a projection signature;</li>
 *   <li>every metadata field the cache keys on is inside the signature, so tampering with a version or
 *       a validity timestamp is detected even though the response arrived over a channel that was
 *       already verified;</li>
 *   <li>"nothing changed" keeps issuing fresh validity instead of answering 304, because a 304 would
 *       leave a healthy site expiring into read-only.</li>
 * </ul>
 *
 * <p>Like the other JDBC-touching tests here, the persistence side is an in-memory double. No SQL runs;
 * the SQL shape of the cursor is covered by {@code JdbcSiteSubscriptionCursorTest}.
 */
class SiteRefreshEndpointTest {

    private static final UUID SITE_A = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID SITE_B = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final UUID TIER_PRO = UUID.fromString("55555555-5555-4555-8555-555555555555");
    private static final UUID TIER_STARTER = UUID.fromString("66666666-6666-4666-8666-666666666666");
    private static final byte[] RESPONSE_KEY = filled((byte) 11);

    private static final String KEY_ACTIVE = "key_active";
    private static final String KEY_SUSPENDED = "key_suspended";
    private static final String KEY_NO_SUBSCRIPTION = "key_no_subscription";

    private static byte[] filled(byte value) {
        byte[] out = new byte[32];
        java.util.Arrays.fill(out, value);
        return out;
    }

    private static byte[] secretFor(String keyId) {
        if (keyId == null) return null;
        return switch (keyId) {
            case KEY_ACTIVE -> filled((byte) 1);
            case KEY_SUSPENDED -> filled((byte) 2);
            case KEY_NO_SUBSCRIPTION -> filled((byte) 3);
            // Secret resolvable, binding deliberately absent.
            case "key_orphan" -> filled((byte) 4);
            default -> null;
        };
    }

    private static final class Memory implements SiteBindingDirectory {
        final Map<String, KeyBinding> bindings = new LinkedHashMap<>();

        Memory() {
            bindings.put(KEY_ACTIVE, new KeyBinding(SITE_A, KEY_ACTIVE, "active", null, 3, 7L, null));
            bindings.put(KEY_SUSPENDED, new KeyBinding(SITE_B, KEY_SUSPENDED, "suspended", null, 5, 2L, null));
            bindings.put(KEY_NO_SUBSCRIPTION, new KeyBinding(SITE_A, KEY_NO_SUBSCRIPTION, "active", null, 3, 1L, null));
        }

        @Override public KeyBinding findByKeyId(String keyId) { return bindings.get(keyId); }

        @Override public boolean touchLastSeen(UUID siteId, String keyId, Instant at) {
            return bindings.get(keyId) != null && bindings.get(keyId).authorising();
        }
    }

    /** Two tiers, deliberately declared out of code order so the renderer's sorting is exercised. */
    private static final List<TierCatalog.Tier> TIERS = List.of(
        new TierCatalog.Tier(TIER_PRO, "pro", "Pro \"Edge\" 专业版",
            Set.of("write_commands", "create_instance"), 1990L, "CNY", 12L, true),
        new TierCatalog.Tier(TIER_STARTER, "starter", "Starter",
            Set.of("view_data"), null, null, 3L, true));

    private static final class Harness implements AutoCloseable {
        final PlatformHttpApi api;
        final Memory directory = new Memory();
        final List<String> cursorQueries = new ArrayList<>();

        Harness(boolean attachRefreshParts) throws IOException {
            HmacRequestVerifier verifier = new HmacRequestVerifier(SiteRefreshEndpointTest::secretFor,
                (keyId, digest, expiresAt, now) -> true);
            SiteSubscriptionCursor cursor = (siteId, keyId) -> {
                cursorQueries.add(siteId + "|" + keyId);
                if (!KEY_ACTIVE.equals(keyId)) return null;      // "no subscription" is a real answer
                return new SiteSubscriptionCursor.Row("active",
                    Instant.parse("2027-01-01T00:00:00Z"), Instant.parse("2027-01-08T00:00:00Z"), null, 4L);
            };
            api = new PlatformHttpApi(verifier, keyId -> null, new TierCatalog(() -> TIERS),
                new PlatformRateLimiter(10_000, Duration.ofSeconds(60)),
                new ResponseSigner(RESPONSE_KEY), null, null, null,
                new LoginFailureTracker(5, 900), null, null,
                new InetSocketAddress("127.0.0.1", 0));
            if (attachRefreshParts) {
                api.attachSiteMachine(directory, SiteRefreshEndpointTest::secretFor, cursor);
            } else {
                api.attachSiteMachine(directory); // authorize/heartbeat only: refresh must not fabricate
            }
            api.start();
        }

        PlatformClient client(String keyId) {
            return new PlatformClient(URI.create("http://127.0.0.1:" + api.address().getPort()),
                keyId, secretFor(keyId), RESPONSE_KEY, Duration.ofSeconds(5));
        }

        PlatformClient.Response refresh(PlatformClient client, String keyId, UUID siteId,
                                        Map<String, String> extraHeaders) throws Exception {
            String body = "{\"siteId\":\"" + siteId + "\",\"keyId\":\"" + keyId + "\"}";
            return client.send("POST", "/v1/site/refresh", null, body.getBytes(StandardCharsets.UTF_8), extraHeaders);
        }

        @Override public void close() { api.stop(); }
    }

    /** Verifies the projection exactly the way {@code SiteHeartbeatClient} will. */
    private static boolean verifies(SiteRefreshResponse parsed, byte[] siteSecret) {
        byte[] derived = ProjectionSignature.deriveProjectionKey(siteSecret);
        try {
            return ProjectionSignature.verify(derived,
                new ProjectionCache.Metadata(parsed.siteId(), parsed.bindingVersion(),
                    parsed.subscriptionVersion(), parsed.tierRevision(),
                    parsed.fetchedAt(), parsed.validUntil(), parsed.serverTime(),
                    parsed.sourceSignature()),
                parsed.projection(), parsed.sourceSignature());
        } finally {
            java.util.Arrays.fill(derived, (byte) 0);
        }
    }

    @Test void refreshIssuesAProjectionTheSiteCanVerifyAndStore() throws Exception {
        try (Harness harness = new Harness(true)) {
            PlatformClient client = harness.client(KEY_ACTIVE);
            try {
                PlatformClient.Response response = harness.refresh(client, KEY_ACTIVE, SITE_A, Map.of());
                assertEquals(200, response.status(), response.bodyText());
                assertTrue(response.signatureVerified());
                SiteRefreshResponse parsed = SiteRefreshResponse.parse(response.body());
                assertNotNull(parsed, response.bodyText());
                assertTrue(parsed.authorized());
                assertFalse(parsed.notChanged());
                assertEquals(SITE_A, parsed.siteId());
                assertEquals(7L, parsed.bindingVersion());
                assertEquals(4L, parsed.subscriptionVersion(), "must come from the cursor row");
                assertEquals(12L, parsed.tierRevision(), "must be the highest tier revision");
                assertTrue(parsed.validUntil().isAfter(parsed.fetchedAt()));
                assertNotNull(parsed.projection());
                String content = new String(parsed.projection(), StandardCharsets.UTF_8);
                assertTrue(content.contains("\"code\":\"pro\""), content);
                assertTrue(content.contains("专业版"), "free-text tier names must survive escaping: " + content);
                assertTrue(content.contains("\\\"Edge\\\""), "quotes inside a tier name must be escaped: " + content);
                int starterAt = content.indexOf("\"code\":\"starter\"");
                int proAt = content.indexOf("\"code\":\"pro\"");
                // Catalog order is by code, and "pro" sorts before "starter" - the input list is declared
                // the other way round, so this pins the sort rather than the declaration order.
                assertTrue(proAt >= 0 && starterAt >= 0 && proAt < starterAt,
                    "tiers must be sorted by code, so pro precedes starter: " + content);
                assertTrue(content.contains("\"create_instance\"") && content.indexOf("\"create_instance\"")
                    < content.indexOf("\"write_commands\""), "capabilities must be sorted: " + content);
                assertTrue(verifies(parsed, secretFor(KEY_ACTIVE)), "projection must verify");
            } finally {
                client.close();
            }
        }
    }

    /**
     * The real consumer chain: PlatformClient -> PlatformProjectionSource -> SiteHeartbeatClient ->
     * encrypted cache. Nothing here is a stand-in for the transport.
     */
    @Test void heartbeatConsumerAcceptsTheRealTransportEndToEnd() throws Exception {
        try (Harness harness = new Harness(true)) {
            PlatformClient client = harness.client(KEY_ACTIVE);
            try {
                byte[] secret = secretFor(KEY_ACTIVE);
                byte[] projectionKey = ProjectionSignature.deriveProjectionKey(secret);
                RecordingCache cache = new RecordingCache();
                SiteHeartbeatClient heartbeat = new SiteHeartbeatClient(SITE_A, projectionKey, cache,
                    new PlatformProjectionSource(client, SITE_A), Duration.ofSeconds(30));
                SiteHeartbeatClient.Outcome outcome = heartbeat.heartbeat(Instant.now());
                assertEquals(SiteHeartbeatClient.Step.SUCCESS, outcome.step(), outcome.reason());
                assertNotNull(cache.stored);
                assertEquals(4L, cache.stored.metadata().subscriptionVersion());
                assertEquals(12L, cache.stored.metadata().tierRevision());
                assertNotNull(heartbeat.lastMetadata());

                // Positive control in the other direction: the raw request secret must NOT verify the
                // projection. Without this, a "passing" test could equally mean the two keys coincide.
                RecordingCache wrong = new RecordingCache();
                SiteHeartbeatClient miskeyed = new SiteHeartbeatClient(SITE_A, secret, wrong,
                    new PlatformProjectionSource(client, SITE_A), Duration.ofSeconds(30));
                SiteHeartbeatClient.Outcome rejected = miskeyed.heartbeat(Instant.now());
                assertEquals(SiteHeartbeatClient.Step.SIGNATURE_MISSING, rejected.step());
                assertNull(wrong.stored, "a rejected projection must never overwrite the cache");
            } finally {
                client.close();
            }
        }
    }

    @Test void matchingVersionCursorsOmitContentButStillIssueFreshValidity() throws Exception {
        try (Harness harness = new Harness(true)) {
            PlatformClient client = harness.client(KEY_ACTIVE);
            try {
                String body = "{\"siteId\":\"" + SITE_A + "\",\"keyId\":\"" + KEY_ACTIVE
                    + "\",\"bindingVersion\":7,\"subscriptionVersion\":4,\"tierRevision\":12}";
                PlatformClient.Response response = client.send("POST", "/v1/site/refresh", null,
                    body.getBytes(StandardCharsets.UTF_8), Map.of());
                assertEquals(200, response.status(), response.bodyText());
                SiteRefreshResponse parsed = SiteRefreshResponse.parse(response.body());
                assertNotNull(parsed, response.bodyText());
                assertTrue(parsed.notChanged());
                assertNull(parsed.projection(), "unchanged content must not be resent");
                assertNotNull(parsed.etag());
                assertTrue(parsed.validUntil().isAfter(Instant.now().minusSeconds(60)),
                    "an unchanged projection still has to carry a usable validity window");
            } finally {
                client.close();
            }
        }
    }

    @Test void matchingETagOmitsContentAndPartialCursorsDoNot() throws Exception {
        try (Harness harness = new Harness(true)) {
            PlatformClient client = harness.client(KEY_ACTIVE);
            try {
                SiteRefreshResponse first = SiteRefreshResponse.parse(
                    harness.refresh(client, KEY_ACTIVE, SITE_A, Map.of()).body());
                assertNotNull(first);
                assertFalse(first.notChanged());

                SiteRefreshResponse byEtag = SiteRefreshResponse.parse(harness.refresh(client, KEY_ACTIVE,
                    SITE_A, Map.of("If-None-Match", first.etag())).body());
                assertNotNull(byEtag);
                assertTrue(byEtag.notChanged(), "the ETag from the previous response must match");

                // A weak validator and a list are both legal If-None-Match syntax.
                SiteRefreshResponse weak = SiteRefreshResponse.parse(harness.refresh(client, KEY_ACTIVE,
                    SITE_A, Map.of("If-None-Match", "W/" + first.etag() + ", \"other\"")).body());
                assertNotNull(weak);
                assertTrue(weak.notChanged(), "weak validators and lists must still compare");

                // Only one cursor supplied: the caller cannot claim the whole view is current.
                String partial = "{\"siteId\":\"" + SITE_A + "\",\"keyId\":\"" + KEY_ACTIVE
                    + "\",\"bindingVersion\":7}";
                SiteRefreshResponse partialResult = SiteRefreshResponse.parse(client.send("POST",
                    "/v1/site/refresh", null, partial.getBytes(StandardCharsets.UTF_8), Map.of()).body());
                assertNotNull(partialResult);
                assertFalse(partialResult.notChanged(), "a partial cursor must not suppress content");
                assertNotNull(partialResult.projection());
            } finally {
                client.close();
            }
        }
    }

    /** Tampering with a single metadata byte must survive JSON parsing and fail the projection MAC. */
    @Test void tamperedMetadataSurvivesParsingButFailsVerification() throws Exception {
        try (Harness harness = new Harness(true)) {
            PlatformClient client = harness.client(KEY_ACTIVE);
            try {
                String json = harness.refresh(client, KEY_ACTIVE, SITE_A, Map.of()).bodyText();
                assertTrue(json.contains("\"tierRevision\":12"), json);
                String forged = json.replace("\"tierRevision\":12", "\"tierRevision\":99999");
                SiteRefreshResponse parsed = SiteRefreshResponse.parse(forged.getBytes(StandardCharsets.UTF_8));
                assertNotNull(parsed, "the field is syntactically valid; verification is what must fail");
                assertEquals(99999L, parsed.tierRevision());
                assertFalse(verifies(parsed, secretFor(KEY_ACTIVE)),
                    "tier revision is inside the signed canonical input and must not be forgeable");

                String extended = json.replace("\"subscriptionVersion\":4", "\"subscriptionVersion\":9999");
                SiteRefreshResponse stretched = SiteRefreshResponse.parse(extended.getBytes(StandardCharsets.UTF_8));
                assertNotNull(stretched);
                assertFalse(verifies(stretched, secretFor(KEY_ACTIVE)));

                // Positive control: the untouched payload does verify, so the two failures above are
                // not both just "the verifier is broken".
                SiteRefreshResponse intact = SiteRefreshResponse.parse(json.getBytes(StandardCharsets.UTF_8));
                assertTrue(verifies(intact, secretFor(KEY_ACTIVE)));
            } finally {
                client.close();
            }
        }
    }

    @Test void suspendedBindingGetsNoProjectionAndMissingPartsYield503() throws Exception {
        try (Harness harness = new Harness(true)) {
            PlatformClient client = harness.client(KEY_SUSPENDED);
            try {
                PlatformClient.Response response = harness.refresh(client, KEY_SUSPENDED, SITE_B, Map.of());
                assertEquals(200, response.status(), response.bodyText());
                String json = response.bodyText();
                assertTrue(json.contains("\"authorized\":false"), json);
                assertFalse(json.contains("sourceSignature"),
                    "a revoked key must not receive a projection it can extend validity with: " + json);
                assertFalse(json.contains("\"projection\""), json);
                assertNull(SiteRefreshResponse.parse(response.body()).projection());
                assertEquals("suspended", SiteRefreshResponse.parse(response.body()).status());
            } finally {
                client.close();
            }
        }
        try (Harness bare = new Harness(false)) {
            PlatformClient client = bare.client(KEY_ACTIVE);
            try {
                PlatformClient.Response response = bare.refresh(client, KEY_ACTIVE, SITE_A, Map.of());
                assertEquals(503, response.status(), response.bodyText());
                assertEquals("INTERNAL_ERROR", response.errorCode());
                assertTrue(response.signatureVerified(), "even the refusal must be verifiable");
                assertTrue(bare.cursorQueries.isEmpty(), "no cursor query may run before its parts are attached");
            } finally {
                client.close();
            }
        }
    }

    @Test void refreshFollowsTheSameGuardsAsTheOtherMachineRoutes() throws Exception {
        try (Harness harness = new Harness(true)) {
            PlatformClient client = harness.client(KEY_ACTIVE);
            try {
                // Wrong site in the body.
                assertEquals(403, harness.refresh(client, KEY_ACTIVE, SITE_B, Map.of()).status());
                // Unknown key id (secret resolvable, binding absent).
                PlatformClient orphan = harness.client("key_orphan");
                try {
                    assertEquals(401, harness.refresh(orphan, "key_orphan", SITE_A, Map.of()).status());
                } finally {
                    orphan.close();
                }
                // Body keyId disagreeing with the signed header key id.
                String mismatched = "{\"siteId\":\"" + SITE_A + "\",\"keyId\":\"" + KEY_NO_SUBSCRIPTION + "\"}";
                assertEquals(400, client.send("POST", "/v1/site/refresh", null,
                    mismatched.getBytes(StandardCharsets.UTF_8), Map.of()).status());
                // Unknown cursor field name.
                String unknown = "{\"siteId\":\"" + SITE_A + "\",\"keyId\":\"" + KEY_ACTIVE + "\",\"tier\":1}";
                assertEquals(400, client.send("POST", "/v1/site/refresh", null,
                    unknown.getBytes(StandardCharsets.UTF_8), Map.of()).status());
            } finally {
                client.close();
            }
            // GET is not a machine route method.
            HttpResponse<byte[]> get = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + harness.api.address().getPort()
                    + "/v1/site/refresh")).timeout(Duration.ofSeconds(5)).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(405, get.statusCode());
            // Unsigned POST is refused by the verifier, and the refusal is still signed.
            HttpResponse<byte[]> unsigned = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + harness.api.address().getPort()
                    + "/v1/site/refresh"))
                    .timeout(Duration.ofSeconds(5))
                    .header("Content-Type", "application/json")
                    .header("X-BP-Key-Id", KEY_ACTIVE)
                    .header("X-BP-Timestamp", Long.toString(Instant.now().getEpochSecond()))
                    .header("X-BP-Nonce", com.blockpivot.platform.signature.HmacSignature.newNonce())
                    .header("X-BP-Signature", "AAAA")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"siteId\":\"" + SITE_A + "\",\"keyId\":\"" + KEY_ACTIVE + "\"}"))
                    .build(),
                HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(401, unsigned.statusCode());
            assertNotNull(unsigned.headers().firstValue("X-BP-Response-Signature").orElse(null));
        }
    }

    /** A site with no subscription row still gets a projection, at the metadata floor version 1. */
    @Test void absentSubscriptionProjectsAtTheVersionFloorInsteadOfFailing() throws Exception {
        try (Harness harness = new Harness(true)) {
            PlatformClient client = harness.client(KEY_NO_SUBSCRIPTION);
            try {
                SiteRefreshResponse parsed = SiteRefreshResponse.parse(
                    harness.refresh(client, KEY_NO_SUBSCRIPTION, SITE_A, Map.of()).body());
                assertNotNull(parsed, "an unbilled site must still be able to refresh");
                assertTrue(parsed.authorized());
                assertEquals(1L, parsed.subscriptionVersion());
                String content = new String(parsed.projection(), StandardCharsets.UTF_8);
                assertTrue(content.contains("\"subscription\":null"), content);
                assertTrue(verifies(parsed, secretFor(KEY_NO_SUBSCRIPTION)));
                assertEquals(1, harness.cursorQueries.size());
            } finally {
                client.close();
            }
        }
    }

    /** Minimal in-memory cache double for the heartbeat client. */
    private static final class RecordingCache implements SiteHeartbeatClient.Cache {
        ProjectionCache.Opened stored;

        @Override public ProjectionCache.Opened load(byte[] key) { return stored; }

        @Override public boolean store(byte[] key, ProjectionCache.Metadata metadata, byte[] plaintext) {
            try {
                byte[] blob = ProjectionCache.seal(key, metadata, plaintext);
                stored = ProjectionCache.unseal(key, blob, metadata);
                return stored != null;
            } catch (Exception failure) {
                return false;
            }
        }
    }

}
