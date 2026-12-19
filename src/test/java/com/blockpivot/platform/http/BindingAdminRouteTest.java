package com.blockpivot.platform.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.blockpivot.platform.api.TierCatalog;
import com.blockpivot.platform.security.PlatformRbac;
import com.blockpivot.platform.security.SessionTokens;
import com.blockpivot.platform.sites.SiteBinding;
import com.blockpivot.platform.sites.SiteBindingWriter;
import com.blockpivot.platform.signature.HmacRequestVerifier;
import com.blockpivot.platform.signature.ResponseSigner;
import com.blockpivot.platform.http.PlatformHttpApi;
import com.blockpivot.platform.http.PlatformRateLimiter;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Route-level tests for the two answers the full assembly test cannot produce.
 *
 * <p>In {@code PlatformAssemblyTest} a writer and a secret are always present, so "no binding
 * administration wired" and "the secret provider has nothing for this key id" are unreachable there. Both
 * are real operational states - a deployment that forgets to attach the writer, and an operator
 * activating a key whose secret was never provisioned - and both must fail loudly instead of returning
 * a success that the site can never use. These use a hand-built session so the route can be reached
 * without the JDBC assembly.
 */
public class BindingAdminRouteTest {

    private static final UUID SITE_A = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID ACCOUNT = UUID.fromString("33333333-3333-4333-8333-333333333333");
    private static final String KEY_ID = "key_fresh";
    private static final byte[] SESSION_SECRET = filled((byte) 21);
    private static final byte[] SITE_SECRET = filled((byte) 9);
    private static final byte[] RESPONSE_KEY = filled((byte) 11);

    private static byte[] filled(byte value) {
        byte[] bytes = new byte[32];
        java.util.Arrays.fill(bytes, value);
        return bytes;
    }

    /** Minimal writer: one pending row, compare-and-switch by version, everything recorded. */
    private static final class Store implements SiteBindingWriter {
        final List<String> calls = new ArrayList<>();
        SiteBinding row = new SiteBinding(SITE_A, ACCOUNT, KEY_ID, "pending", null, null, 3, 1L, null);

        @Override public boolean insert(SiteBinding binding) {
            calls.add("insert:" + binding.keyId());
            row = binding;
            return true;
        }

        @Override public int switchStatus(UUID siteId, String keyId, String expectedStatus, long expectedVersion,
                                           String newStatus, byte[] fingerprintDigest, Instant boundAt) {
            calls.add("switch:" + expectedStatus + "->" + newStatus + "@" + expectedVersion);
            if (row.version() != expectedVersion || !row.status().equals(expectedStatus)) return 0;
            Instant bound = boundAt != null ? boundAt : row.boundAt();
            row = new SiteBinding(row.siteId(), row.accountId(), row.keyId(), newStatus, row.fingerprintDigestHex(),
                row.lastSeenAt(), row.graceDays(), row.version() + 1, bound);
            return 1;
        }

        @Override public SiteBinding find(UUID siteId, String keyId) {
            return row.keyId().equals(keyId) && row.siteId().equals(siteId) ? row : null;
        }
    }

    private static final class Harness implements AutoCloseable {
        final PlatformHttpApi api;
        final Store store = new Store();
        final String bearer;
        final List<String> audits = new ArrayList<>();

        Harness(boolean attachWriter, boolean secretAvailable) throws Exception {
            SessionTokens tokens = new SessionTokens("session-key", SESSION_SECRET, Duration.ofMinutes(10));
            bearer = tokens.issue(ACCOUNT, 1L, Instant.now());
            PlatformRbac.Principal admin = new PlatformRbac.Principal(ACCOUNT, true,
                Set.of(new PlatformRbac.Grant(PlatformRbac.Role.PLATFORM_ADMIN, null, null)));
            PlatformHttpApi.SessionSupport support = new PlatformHttpApi.SessionSupport(
                tokens, accountId -> admin, accountId -> 1L);
            api = new PlatformHttpApi(
                new HmacRequestVerifier(keyId -> SITE_SECRET, (keyId, digest, expiresAt, now) -> true),
                keyId -> null, new TierCatalog(List::of),
                new PlatformRateLimiter(10_000, Duration.ofSeconds(60)),
                new ResponseSigner(RESPONSE_KEY),
                (actor, site, action, subjectType, subjectId, outcome, traceId) ->
                    audits.add(action + ":" + outcome),
                null, tokens, new LoginFailureTracker(5, 900), support, null,
                new InetSocketAddress("127.0.0.1", 0));
            if (attachWriter) api.attachBindingAdmin(store, keyId -> secretAvailable ? SITE_SECRET : null);
            api.start();
        }

        HttpResponse<byte[]> post(String path, String json) throws Exception {
            return HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + api.address().getPort() + path))
                    .timeout(Duration.ofSeconds(5))
                    .header("Authorization", "Bearer " + bearer)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json)).build(),
                HttpResponse.BodyHandlers.ofByteArray());
        }

        @Override public void close() { api.stop(); }
    }

    private static String text(HttpResponse<byte[]> response) {
        return new String(response.body(), StandardCharsets.UTF_8);
    }

    private static String activateBody(long version) {
        return "{\"siteId\":\"" + SITE_A + "\",\"keyId\":\"" + KEY_ID + "\",\"version\":" + version + "}";
    }

    @Test void suspendWithoutAWiredWriterAnswers503AndWritesNothing() throws Exception {
        try (Harness harness = new Harness(false, true)) {
            HttpResponse<byte[]> response = harness.post("/v1/site/bindings:suspend", activateBody(1));
            // 404 would mean "no such route"; 503 means the route exists but this deployment has no writer.
            assertEquals(503, response.statusCode(), "body: " + text(response));
            assertEquals("INTERNAL_ERROR", response.headers().firstValue("X-BP-Error-Code").orElse(null),
                "body: " + text(response));
            assertTrue(harness.store.calls.isEmpty(), "no write may happen: " + harness.store.calls);
            assertTrue(harness.audits.contains("binding.suspend:unavailable"), "attempt must be audited: " + harness.audits);
        }
    }

    @Test void activationWithoutProvisionedSecretAnswers503RatherThanCreatingAnUnusableBinding() throws Exception {
        try (Harness harness = new Harness(true, false)) {
            HttpResponse<byte[]> response = harness.post("/v1/site/bindings:activate", activateBody(1));
            assertEquals(503, response.statusCode(), "body: " + text(response));
            assertEquals("INTERNAL_ERROR", response.headers().firstValue("X-BP-Error-Code").orElse(null),
                "body: " + text(response));
            assertEquals("pending", harness.store.row.status(), "the row must stay pending: " + harness.store.calls);
            assertEquals(1L, harness.store.row.version(), "a refused activation must not bump the version");
            assertTrue(harness.store.calls.stream().noneMatch(call -> call.startsWith("switch:")),
                "no UPDATE may be issued when the secret is missing: " + harness.store.calls);
            assertTrue(harness.audits.contains("binding.activate:secret_missing"), "attempt must be audited: " + harness.audits);
        }
    }

    @Test void successfulSuspensionRendersTheRowThatNowIs() throws Exception {
        try (Harness harness = new Harness(true, true)) {
            harness.store.row = new SiteBinding(SITE_A, ACCOUNT, KEY_ID, "active", null, null, 3, 5L,
                Instant.parse("2026-01-01T00:00:00Z"));
            HttpResponse<byte[]> response = harness.post("/v1/site/bindings:suspend", activateBody(5));
            assertEquals(200, response.statusCode(), "body: " + text(response));
            String body = text(response);
            assertTrue(body.contains("\"outcome\":\"suspended\""), body);
            assertTrue(body.contains("\"status\":\"suspended\""), body);
            assertTrue(body.contains("\"version\":6"), body);
            // A suspension must not erase the fingerprint the row was activated with.
            assertEquals(1, harness.store.calls.size(), "exactly one write: " + harness.store.calls);
            assertTrue(harness.store.calls.get(0).startsWith("switch:active->suspended@5"), harness.store.calls.toString());
            assertTrue(harness.audits.contains("binding.suspend:suspended"), "success must be audited: " + harness.audits);
        }
    }

    /**
     * The site named in the body - not a header, not a default - decides which row is touched, and a
     * request aimed at another site cannot reach this one.
     */
    @Test void theSiteNamedInTheBodyDecidesWhichRowIsTouched() throws Exception {
        try (Harness harness = new Harness(true, true)) {
            HttpResponse<byte[]> wrongSite = harness.post("/v1/site/bindings:suspend",
                "{\"siteId\":\"22222222-2222-4222-8222-222222222222\",\"keyId\":\"" + KEY_ID + "\",\"version\":1}");
            assertEquals(404, wrongSite.statusCode(), "body: " + text(wrongSite));
            assertEquals("NOT_FOUND", wrongSite.headers().firstValue("X-BP-Error-Code").orElse(null), text(wrongSite));
            assertTrue(harness.store.calls.stream().noneMatch(call -> call.startsWith("switch:")),
                "no state change may be attempted for another site: " + harness.store.calls);
            assertEquals("pending", harness.store.row.status(), "the real row must be untouched: " + harness.store.calls);

            harness.store.row = new SiteBinding(SITE_A, ACCOUNT, KEY_ID, "active", null, null, 3, 1L,
                Instant.parse("2026-01-01T00:00:00Z"));
            HttpResponse<byte[]> rightSite = harness.post("/v1/site/bindings:suspend", activateBody(1));
            assertEquals(200, rightSite.statusCode(), "body: " + text(rightSite));
            assertEquals("suspended", harness.store.row.status(), text(rightSite));
        }
    }

    @Test void malformedBodiesAndUnknownActionsAreRejectedBeforeAnyWrite() throws Exception {
        try (Harness harness = new Harness(true, true)) {
            assertEquals(404, harness.post("/v1/site/bindings:explode", activateBody(1)).statusCode());
            assertEquals(400, harness.post("/v1/site/bindings:suspend", "{\"siteId\":\"" + SITE_A + "\"}").statusCode());
            assertEquals(400, harness.post("/v1/site/bindings:suspend", activateBody(0)).statusCode());
            assertEquals(400, harness.post("/v1/site/bindings:suspend", activateBody(1) + " trailing").statusCode());
            assertEquals(400, harness.post("/v1/site/bindings:suspend",
                "{\"siteId\":\"" + SITE_A + "\",\"keyId\":\"" + KEY_ID + "\",\"version\":1,\"version\":2}").statusCode());
            assertTrue(harness.store.calls.isEmpty(), "no write may happen: " + harness.store.calls);
            assertFalse(harness.audits.isEmpty(), "malformed attempts are audited");
        }
    }
}
