package com.blockpivot.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.blockpivot.platform.persistence.JdbcBindingResolver;
import com.blockpivot.platform.security.SessionTokens;
import com.blockpivot.platform.signature.ResponseSigner;
import com.blockpivot.platform.http.PlatformHttpApi;
import com.blockpivot.platform.session.ProjectionCache;
import com.blockpivot.platform.session.ProjectionSignature;
import com.blockpivot.site.PlatformClient;
import com.blockpivot.site.SiteRefreshResponse;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;

/**
 * Drives the real {@link PlatformMain} assembly over a real loopback socket with a scripted JDBC
 * driver, so the question "is this route actually attached to a reader?" is answered by a response and
 * not by reading source.
 *
 * <p>This is NOT a PostgreSQL test. The fake recognises statements by substring and returns fixed rows;
 * no SQL is parsed or executed, so syntax, constraints, transaction behaviour and {@code now()}
 * semantics remain unverified. What it does prove is the composition root: which adapters are wired,
 * that the machine protocol answers through them, and that the audit recorder is invoked.
 *
 * <p>It also pins how response signing behaves on each authentication path instead of leaving it
 * implicit: the key-authenticated machine route signs against a verified envelope nonce, and a
 * session-authenticated route signs only when the caller sends an {@code X-BP-Nonce} header, because
 * there is no verified request envelope to bind to on that path.
 */
class PlatformAssemblyTest {

    private static final UUID SITE_A = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID ACCOUNT = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final UUID TIER_ID = UUID.fromString("33333333-3333-4333-8333-333333333333");
    private static final UUID ORDER_ID = UUID.fromString("44444444-4444-4444-8444-444444444444");
    private static final UUID SUBSCRIPTION_ID = UUID.fromString("66666666-6666-4666-8666-666666666666");
    private static final String KEY_ID = "key_active";

    private static final byte[] SESSION_SECRET = filled((byte) 3);
    private static final byte[] RESPONSE_KEY = filled((byte) 5);
    private static final byte[] SITE_SECRET = filled((byte) 7);

    private static byte[] filled(byte value) {
        byte[] out = new byte[32];
        java.util.Arrays.fill(out, value);
        return out;
    }

    /** Which scripted response a statement should get. */
    private enum Kind { ACCOUNT, GRANTS, BINDING_LIST, BINDING_STATUS, BINDING_BY_KEY, ORDERS, SUBSCRIPTION,
                        TIERS, NONCE_INSERT, AUDIT_INSERT, BINDING_INSERT, BINDING_SWITCH,
                        AUDIT_COUNT, AUDIT_PAGE, SUBSCRIPTION_READ, OTHER }

    private static final class Script {
        final List<String> sql = new ArrayList<>();
        final AtomicInteger auditInserts = new AtomicInteger();
        final AtomicInteger nonceInserts = new AtomicInteger();
        /** Bound_at must be non-null or the binding row is dropped as corrupt. */
        final Timestamp boundAt = Timestamp.from(Instant.ofEpochSecond(1_700_000_000L));
        final AtomicInteger bindingInserts = new AtomicInteger();
        /** Rows the fake audit_events table holds for the page query. */
        final List<Map<String, Object>> auditRows = new ArrayList<>();
        final AtomicInteger bindingSwitches = new AtomicInteger();
        /**
         * One mutable binding row, so the administrative routes can be driven as a sequence (create, then
         * activate, then read back) instead of against a fixture that never changes.
         */
        boolean bindingPresent = true;
        String bindingStatus = "active";
        long bindingVersion = 7L;
        String bindingFingerprint = null;
        Timestamp bindingBoundAt = Timestamp.from(Instant.ofEpochSecond(1_700_000_000L));
        /** The scripted account's role; creating the first binding demands a platform administrator. */
        boolean platformAdmin = false;
    }

    private static Kind kindOf(String sql) {
        String normalized = sql.replaceAll("\\s+", " ").trim();
        if (normalized.startsWith("INSERT INTO api_nonces")) return Kind.NONCE_INSERT;
        if (normalized.startsWith("INSERT INTO audit_events")) return Kind.AUDIT_INSERT;
        // The persisted audit reader issues two statements: a count and an ordered window.
        if (normalized.contains("FROM audit_events WHERE site_id = ?")) {
            return normalized.startsWith("SELECT count(*)") ? Kind.AUDIT_COUNT : Kind.AUDIT_PAGE;
        }
        if (normalized.contains("FROM accounts WHERE id =")) return Kind.ACCOUNT;
        if (normalized.contains("FROM account_role_grants")) return Kind.GRANTS;
        if (normalized.startsWith("SELECT status FROM site_bindings")) return Kind.BINDING_STATUS;
        if (normalized.contains("FROM site_bindings WHERE key_id =")) return Kind.BINDING_BY_KEY;
        if (normalized.contains("FROM site_bindings")) return Kind.BINDING_LIST;
        if (normalized.contains("FROM orders WHERE site_id =")) return Kind.ORDERS;
        if (normalized.startsWith("INSERT INTO site_bindings")) return Kind.BINDING_INSERT;
        if (normalized.startsWith("UPDATE site_bindings")) return Kind.BINDING_SWITCH;
        // The operator read route is the only statement selecting the read_only horizon.
        if (normalized.contains("s.read_only_until")) return Kind.SUBSCRIPTION_READ;
        if (normalized.contains("FROM subscriptions s JOIN site_bindings b")) return Kind.SUBSCRIPTION;
        if (normalized.contains("FROM tiers WHERE active = TRUE")) return Kind.TIERS;
        return Kind.OTHER;
    }

    private static Map<String, Object> rowFor(Kind kind, Script script) {
        Map<String, Object> row = new LinkedHashMap<>();
        switch (kind) {
            case ACCOUNT:
                row.put("status", "active");
                // Both JdbcAuthVersionStore (SELECT auth_version FROM accounts WHERE id = ? AND
                // status = 'active') and JdbcAccountPrincipalResolver (SELECT status ...) land in this
                // branch. Without the version column the fake answered 0, the bearer token failed
                // verification, and the route under test never ran - a harness defect that looked
                // exactly like an authentication bug in the assembly.
                row.put("auth_version", 1L);
                break;
            case GRANTS:
                // PlatformRbac.Grant rejects a platform role carrying a site, and the resolver throws
                // inside its try block, so a scripted PLATFORM_ADMIN row must leave site_id null.
                row.put("role_code", script.platformAdmin ? "PLATFORM_ADMIN" : "SITE_ADMIN");
                row.put("site_id", script.platformAdmin ? null : SITE_A);
                row.put("expires_at", null);
                break;
            case BINDING_STATUS:
                row.put("status", "active");
                break;
            case BINDING_LIST:
            case BINDING_BY_KEY:
                if (!script.bindingPresent) return null;
                row.put("site_id", SITE_A);
                row.put("account_id", ACCOUNT);
                row.put("key_id", KEY_ID);
                row.put("status", script.bindingStatus);
                // The column is bytea; the read model renders hex, so the fake must hand back bytes.
                row.put("fingerprint_digest", script.bindingFingerprint == null ? null
                    : java.util.HexFormat.of().parseHex(script.bindingFingerprint));
                row.put("last_seen_at", null);
                row.put("grace_days", 3);
                row.put("version", script.bindingVersion);
                row.put("bound_at", script.bindingBoundAt);
                break;
            case ORDERS:
                row.put("id", ORDER_ID);
                row.put("site_id", SITE_A);
                row.put("account_id", ACCOUNT);
                row.put("tier_id", TIER_ID);
                row.put("amount_minor", 1990L);
                row.put("currency", "CNY");
                row.put("status", "pending");
                row.put("provider_code", "manual_placeholder");
                row.put("provider_ref", null);
                row.put("idempotency_key", "idem_1");
                break;
            case SUBSCRIPTION_READ:
                row.put("id", SUBSCRIPTION_ID);
                row.put("status", "active");
                row.put("expires_at", Timestamp.from(Instant.parse("2027-01-01T00:00:00Z")));
                row.put("grace_until", Timestamp.from(Instant.parse("2027-01-08T00:00:00Z")));
                row.put("read_only_until", null);
                row.put("version", 4L);
                break;
            case SUBSCRIPTION:
                row.put("status", "active");
                row.put("expires_at", Timestamp.from(Instant.parse("2027-01-01T00:00:00Z")));
                row.put("grace_until", Timestamp.from(Instant.parse("2027-01-08T00:00:00Z")));
                row.put("read_only_until", null);
                row.put("version", 4L);
                break;
            case AUDIT_COUNT:
                row.put("total", (long) script.auditRows.size());
                break;
            case TIERS:
                row.put("id", TIER_ID);
                row.put("code", "pro");
                row.put("name", "专业版");
                row.put("capabilities", "[\"write_commands\",\"create_instance\"]");
                row.put("price_minor", 1990L);
                row.put("currency", "CNY");
                row.put("revision", 9L);
                break;
            default:
                return null;
        }
        return row;
    }

    private static DataSource scripted(Script script) {
        return (DataSource) Proxy.newProxyInstance(
            PlatformAssemblyTest.class.getClassLoader(), new Class<?>[]{DataSource.class},
            (proxy, method, args) -> {
                if (method.getName().equals("getConnection")) return connection(script);
                if (method.getName().equals("toString")) return "ScriptedDataSource";
                return null;
            });
    }

    private static Connection connection(Script script) {
        return (Connection) Proxy.newProxyInstance(
            PlatformAssemblyTest.class.getClassLoader(), new Class<?>[]{Connection.class},
            (proxy, method, args) -> {
                if (method.getName().equals("prepareStatement")) return statement(script, (String) args[0]);
                if (method.getName().equals("getAutoCommit")) return Boolean.TRUE;
                return null;
            });
    }

    private static PreparedStatement statement(Script script, String sql) {
        Kind kind = kindOf(sql);
        script.sql.add(sql);
        Map<Integer, Object> bound = new LinkedHashMap<>();
        return (PreparedStatement) Proxy.newProxyInstance(
            PlatformAssemblyTest.class.getClassLoader(), new Class<?>[]{PreparedStatement.class},
            (proxy, method, args) -> {
                switch (method.getName()) {
                    case "executeQuery": {
                        if (kind == Kind.AUDIT_PAGE) return manyRows(script.auditRows);
                        Map<String, Object> row = rowFor(kind, script);
                        return row == null ? emptyRows() : oneRow(row);
                    }
                    case "executeUpdate":
                        if (kind == Kind.AUDIT_INSERT) { script.auditInserts.incrementAndGet(); return 1; }
                        if (kind == Kind.NONCE_INSERT) { script.nonceInserts.incrementAndGet(); return 1; }
                        if (kind == Kind.BINDING_INSERT) return insertBinding(script, bound);
                        if (kind == Kind.BINDING_SWITCH) return switchBinding(script, sql, bound);
                        return 1;
                    case "setString": case "setObject": case "setInt": case "setLong":
                    case "setBytes": case "setTimestamp": case "setBoolean":
                        bound.put((Integer) args[0], args[1]);
                        return null;
                    case "close":
                        return null;
                    default:
                        return null;
                }
            });
    }

    /** Unique on both site_id and key_id, like the table: an existing row is never replaced. */
    private static int insertBinding(Script script, Map<Integer, Object> bound) {
        script.bindingInserts.incrementAndGet();
        if (script.bindingPresent) return 0;
        script.bindingPresent = true;
        script.bindingStatus = (String) bound.get(6);
        script.bindingVersion = ((Number) bound.get(9)).longValue();
        script.bindingBoundAt = (Timestamp) bound.get(10);
        script.bindingFingerprint = bound.get(5) == null ? null
            : java.util.HexFormat.of().formatHex((byte[]) bound.get(5));
        return 1;
    }

    /**
     * Compare-and-switch with the same guards the statement carries. The optional columns shift the
     * positions, so the statement's own text decides the layout instead of a fixed index.
     */
    private static int switchBinding(Script script, String sql, Map<Integer, Object> bound) {
        script.bindingSwitches.incrementAndGet();
        if (!script.bindingPresent) return 0;
        int slot = 1;
        String newStatus = (String) bound.get(slot++);
        byte[] digest = null;
        if (sql.contains("fingerprint_digest = ?")) digest = (byte[]) bound.get(slot++);
        Timestamp boundAt = null;
        if (sql.contains("bound_at = ?")) boundAt = (Timestamp) bound.get(slot++);
        slot++;                                                // site_id
        slot++;                                                // key_id
        String expectedStatus = (String) bound.get(slot++);
        long expectedVersion = ((Number) bound.get(slot)).longValue();
        // A caller that read a different row changes nothing, exactly as the WHERE clause dictates.
        if (!expectedStatus.equals(script.bindingStatus) || expectedVersion != script.bindingVersion) return 0;
        script.bindingStatus = newStatus;
        script.bindingVersion = expectedVersion + 1;
        if (digest != null) script.bindingFingerprint = java.util.HexFormat.of().formatHex(digest);
        if (boundAt != null) script.bindingBoundAt = boundAt;
        return 1;
    }

    /** Multi-row counterpart of {@link #oneRow}: the audit page query returns a window, not one row. */
    private static ResultSet manyRows(List<Map<String, Object>> rows) {
        int[] cursor = {-1};
        return (ResultSet) Proxy.newProxyInstance(
            PlatformAssemblyTest.class.getClassLoader(), new Class<?>[]{ResultSet.class},
            (proxy, method, args) -> {
                switch (method.getName()) {
                    case "next": return ++cursor[0] < rows.size();
                    case "getString": return asString(rows.get(cursor[0]).get((String) args[0]));
                    case "getObject": return rows.get(cursor[0]).get((String) args[0]);
                    case "getBytes": return rows.get(cursor[0]).get((String) args[0]);
                    case "getTimestamp": return rows.get(cursor[0]).get((String) args[0]);
                    case "getLong": {
                        Object value = rows.get(cursor[0]).get((String) args[0]);
                        return value == null ? 0L : ((Number) value).longValue();
                    }
                    case "wasNull": return rows.get(cursor[0]).get((String) args[0]) == null;
                    case "close": return null;
                    default: return null;
                }
            });
    }

    private static ResultSet emptyRows() {
        return (ResultSet) Proxy.newProxyInstance(
            PlatformAssemblyTest.class.getClassLoader(), new Class<?>[]{ResultSet.class},
            (proxy, method, args) -> method.getName().equals("next") ? Boolean.FALSE : null);
    }

    private static ResultSet oneRow(Map<String, Object> row) {
        int[] cursor = {-1};
        // JdbcTierCatalogReader calls wasNull() straight after getLong("price_minor"); without tracking
        // the last column the fake reports "not null" for an absent price and the tier ends up at 0.
        String[] last = {null};
        return (ResultSet) Proxy.newProxyInstance(
            PlatformAssemblyTest.class.getClassLoader(), new Class<?>[]{ResultSet.class},
            (proxy, method, args) -> {
                switch (method.getName()) {
                    case "next": return ++cursor[0] < 1;
                    case "getString": return asString(row.get((String) args[0]));
                    case "getObject": return row.get((String) args[0]);
                    case "getBytes": return row.get((String) args[0]);
                    case "getTimestamp": return row.get((String) args[0]);
                    case "getInt": {
                        Object value = row.get((String) args[0]);
                        return value == null ? 0 : ((Number) value).intValue();
                    }
                    case "getLong": {
                        last[0] = (String) args[0];
                        Object value = row.get(last[0]);
                        return value == null ? 0L : ((Number) value).longValue();
                    }
                    case "wasNull": return last[0] != null && row.get(last[0]) == null;
                    case "close": return null;
                    default: return null;
                }
            });
    }

    private static String asString(Object value) {
        if (value == null) return null;
        if (value instanceof byte[]) return java.util.HexFormat.of().formatHex((byte[]) value);
        return value instanceof Timestamp ? value.toString() : (String) value;
    }

    private static PlatformMain.Plan plan() {
        return new PlatformMain.Plan("jdbc:scripted:assembly", "bp", "127.0.0.1", 0, "session-key",
            900L, 1000, 60L, 5, 900L, false);
    }

    /** One started assembly plus the handles needed to talk to it. */
    private static final class Started implements AutoCloseable {
        final PlatformHttpApi api;
        final Script script;
        final SessionTokens tokens;
        final String bearer;

        Started() throws Exception {
            this(false);
        }

        /** @param platformAdmin script the signed-in account as a platform administrator instead of a site admin */
        Started(boolean platformAdmin) throws Exception {
            script = new Script();
            script.platformAdmin = platformAdmin;
            tokens = new SessionTokens("session-key", SESSION_SECRET, Duration.ofMinutes(10));
            bearer = tokens.issue(ACCOUNT, 1L, Instant.now());
            api = PlatformMain.start(plan(), scripted(script),
                new JdbcBindingResolver(scripted(script), keyId -> SITE_SECRET),
                tokens, new ResponseSigner(RESPONSE_KEY));
        }

        String base() { return "http://127.0.0.1:" + api.address().getPort(); }

        HttpResponse<byte[]> get(String path) throws Exception {
            return HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create(base() + path))
                    .timeout(Duration.ofSeconds(5))
                    .header("Authorization", "Bearer " + bearer)
                    .header("X-BP-Site-Id", SITE_A.toString())
                    .GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
        }

        /** POST with the scripted bearer session; the target site is carried in the body, not a header. */
        HttpResponse<byte[]> post(String path, String json) throws Exception {
            return HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create(base() + path))
                    .timeout(Duration.ofSeconds(5))
                    .header("Authorization", "Bearer " + bearer)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json))
                    .build(),
                HttpResponse.BodyHandlers.ofByteArray());
        }

        /** Same POST without any Authorization header, to prove the route is session-gated. */
        HttpResponse<byte[]> postAnonymous(String path, String json) throws Exception {
            return HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create(base() + path))
                    .timeout(Duration.ofSeconds(5))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json))
                    .build(),
                HttpResponse.BodyHandlers.ofByteArray());
        }

        /** Same request, but announcing a nonce, which is what makes a response signable. */
        HttpResponse<byte[]> getWithNonce(String path, String nonce) throws Exception {
            return HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create(base() + path))
                    .timeout(Duration.ofSeconds(5))
                    .header("Authorization", "Bearer " + bearer)
                    .header("X-BP-Site-Id", SITE_A.toString())
                    .header("X-BP-Nonce", nonce)
                    .GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
        }

        @Override public void close() { api.stop(); }
    }

    @Test void bindingRouteServesTheAttachedStore() throws Exception {
        try (Started started = new Started()) {
            HttpResponse<byte[]> response = started.get("/v1/site/bindings");
            // 404 here would mean the route exists but nothing was attached to it.
            assertEquals(200, response.statusCode(), "body: " + text(response));
            String body = text(response);
            assertTrue(body.contains("\"" + KEY_ID + "\""), "must render the stored key: " + body);
            assertTrue(body.startsWith("{\"data\":"), body);
            assertTrue(body.contains("\"boundAt\""), "bound_at must round-trip: " + body);
            assertTrue(started.script.sql.stream().anyMatch(s -> s.contains("FROM site_bindings")
                    && s.contains("site_id = ?")),
                "listing must scope by site in SQL: " + started.script.sql);
        }
    }

    @Test void orderRouteServesTheAttachedStore() throws Exception {
        try (Started started = new Started()) {
            HttpResponse<byte[]> response = started.get("/v1/site/orders");
            assertEquals(200, response.statusCode(), "body: " + text(response));
            String body = text(response);
            assertTrue(body.contains("\"" + ORDER_ID + "\""), "must render the stored order: " + body);
            assertTrue(body.contains("manual_placeholder"), body);
            assertTrue(started.script.sql.stream().anyMatch(s -> s.contains("FROM orders WHERE site_id = ?")),
                "orders must be site-scoped in SQL: " + started.script.sql);
        }
    }

    @Test void machineAuthorizeRunsThroughTheAssembledVerifierDirectoryAndNonceStore() throws Exception {
        try (Started started = new Started()) {
            PlatformClient client = new PlatformClient(URI.create(started.base()), KEY_ID, SITE_SECRET,
                RESPONSE_KEY, Duration.ofSeconds(5));
            try {
                String body = "{\"siteId\":\"" + SITE_A + "\",\"keyId\":\"" + KEY_ID + "\"}";
                PlatformClient.Response response = client.send("POST", "/v1/site/authorize", null,
                    body.getBytes(StandardCharsets.UTF_8), Map.of());
                assertEquals(200, response.status(), "body: " + response.bodyText());
                assertTrue(response.signatureVerified(), "machine responses must be verifiable");
                assertTrue(response.bodyText().contains("\"authorized\":true"), response.bodyText());
                assertTrue(response.bodyText().contains("\"bindingVersion\":7"), response.bodyText());
                assertTrue(response.bodyText().contains("\"graceDays\":3"), response.bodyText());
                // Each of these three statements belongs to a different wired component; a missing
                // adapter shows up as a 401/404 long before the assertions above run.
                assertEquals(1, started.script.nonceInserts.get(), "nonce store must be JDBC-backed");
                assertTrue(started.script.sql.stream().anyMatch(s -> s.contains("FROM site_bindings WHERE key_id = ?")
                        && !s.startsWith("SELECT status")),
                    "directory lookup must be issued: " + started.script.sql);
                assertTrue(started.script.auditInserts.get() >= 1,
                    "the assembled audit recorder must persist");
            } finally {
                client.close();
            }
        }
    }

    /**
     * The composition root, not just the handler: this is the only place that proves
     * {@code PlatformMain} hands {@code attachSiteMachine} a real secret resolver and a real
     * subscription cursor, and that the projection it signs is the one the site can verify. A handler
     * unit test with doubles could pass with the assembly still passing {@code null} for both.
     */
    @Test void refreshRouteIssuesAProjectionTheAssembledKeyCanVerify() throws Exception {
        try (Started started = new Started()) {
            PlatformClient client = new PlatformClient(URI.create(started.base()), KEY_ID, SITE_SECRET,
                RESPONSE_KEY, Duration.ofSeconds(5));
            try {
                String body = "{\"siteId\":\"" + SITE_A + "\",\"keyId\":\"" + KEY_ID + "\"}";
                PlatformClient.Response response = client.send("POST", "/v1/site/refresh", null,
                    body.getBytes(StandardCharsets.UTF_8), Map.of());
                assertEquals(200, response.status(), "body: " + response.bodyText());
                assertTrue(response.signatureVerified(), "refresh responses must be verifiable");
                SiteRefreshResponse parsed = SiteRefreshResponse.parse(response.body());
                assertNotNull(parsed, response.bodyText());
                assertTrue(parsed.authorized(), response.bodyText());
                assertEquals(7L, parsed.bindingVersion(), "from the wired binding directory");
                assertEquals(4L, parsed.subscriptionVersion(), "from the wired subscription cursor");
                assertEquals(9L, parsed.tierRevision(), "from the wired tier catalog");
                String content = new String(parsed.projection(), StandardCharsets.UTF_8);
                assertTrue(content.contains("\"code\":\"pro\""), content);
                assertTrue(content.contains("专业版"), content);
                assertTrue(content.contains("\"expiresAt\":\"2027-01-01T00:00:00Z\""),
                    "the subscription row must reach the projection: " + content);
                assertTrue(content.contains("\"readOnlyUntil\":null"),
                    "the horizon column must be carried in the body even when absent: " + content);
                assertTrue(content.startsWith("{\"version\":2,"),
                    "the body schema version moved with the added field: " + content);
                assertTrue(started.script.sql.stream().anyMatch(s -> s.contains("s.read_only_until")),
                    "the refresh cursor must select the horizon column: " + started.script.sql);
                byte[] projectionKey = ProjectionSignature.deriveProjectionKey(SITE_SECRET);
                try {
                    assertTrue(ProjectionSignature.verify(projectionKey,
                        new ProjectionCache.Metadata(parsed.siteId(), parsed.bindingVersion(),
                            parsed.subscriptionVersion(), parsed.tierRevision(), parsed.fetchedAt(),
                            parsed.validUntil(), parsed.serverTime(), parsed.sourceSignature()),
                        parsed.projection(), parsed.sourceSignature()),
                        "the assembled platform signs with the derived projection key");
                } finally {
                    java.util.Arrays.fill(projectionKey, (byte) 0);
                }
                assertTrue(started.script.sql.stream()
                        .anyMatch(s -> s.contains("FROM subscriptions s JOIN site_bindings b")),
                    "the JDBC cursor must be the attached adapter: " + started.script.sql);
                assertTrue(started.script.sql.stream().anyMatch(s -> s.contains("FROM tiers WHERE active = TRUE")),
                    "the projection must read the wired catalog, not an empty default: " + started.script.sql);
                assertTrue(started.script.auditInserts.get() >= 1, "refresh must audit like the other routes");
            } finally {
                client.close();
            }
        }
    }
    /**
     * The subscription read route is wired to the persisted row now that read_only_until exists, so it
     * must answer 200 with the stored projection and scope the query through the binding's account. The
     * audit route reads the persisted table too, and answers 200 with an empty page for a site with no
     * events. Session-authenticated responses are signed only when the caller announces a nonce: without
     * one there is nothing to bind the signature to, and with one a captured response cannot be replayed.
     */
    @Test void subscriptionIsWiredAndNonceBindsSessionResponses() throws Exception {
        try (Started started = new Started()) {
            HttpResponse<byte[]> subscription = started.get("/v1/site/subscription");
            assertEquals(200, subscription.statusCode(), "body: " + text(subscription));
            String subscriptionBody = text(subscription);
            assertTrue(subscriptionBody.contains("\"version\":4"), subscriptionBody);
            assertTrue(subscriptionBody.contains("\"state\":\"ACTIVE\""), subscriptionBody);
            assertTrue(subscriptionBody.contains("\"readOnlyUntil\":null"),
                "a row with no horizon must render as absent, never as an invented date: " + subscriptionBody);
            assertTrue(started.script.sql.stream().anyMatch(s -> s.contains("FROM subscriptions s JOIN site_bindings b")
                    && s.contains("b.account_id = s.account_id") && s.contains("s.read_only_until")),
                "the route must scope the subscription through the bound account: " + started.script.sql);
            HttpResponse<byte[]> audit = started.get("/v1/site/audit");
            assertEquals(200, audit.statusCode(), "an empty persisted trail is a valid answer: " + text(audit));
            assertTrue(text(audit).contains("\"entries\":[]"), text(audit));
            assertTrue(started.script.sql.stream().anyMatch(s -> s.startsWith("SELECT count(*)")
                    && s.contains("FROM audit_events WHERE site_id = ?")),
                "the audit route must count the persisted table, not the in-memory ring: " + started.script.sql);


            HttpResponse<byte[]> unsigned = started.get("/v1/site/bindings");
            assertEquals(200, unsigned.statusCode());
            assertNull(unsigned.headers().firstValue("X-BP-Response-Signature").orElse(null),
                "no nonce means no signature input; the server must not invent one");
            assertNotNull(unsigned.headers().firstValue("X-BP-Server-Time").orElse(null));

            String nonce = canonicalNonce();
            HttpResponse<byte[]> signed = started.getWithNonce("/v1/site/bindings", nonce);
            assertEquals(200, signed.statusCode());
            String signature = signed.headers().firstValue("X-BP-Response-Signature").orElse(null);
            String serverTime = signed.headers().firstValue("X-BP-Server-Time").orElse(null);
            assertNotNull(signature, "a nonce-carrying session request must get a signed response");
            assertNotNull(serverTime);
            ResponseSigner verifier = new ResponseSigner(RESPONSE_KEY);
            long now = Instant.now().getEpochSecond();
            assertTrue(verifier.verify(signed.statusCode(), signed.body(), nonce,
                Long.parseLong(serverTime), signature, now), "signature must cover this exact body");
            byte[] tampered = signed.body().clone();
            tampered[8] ^= 0x01;
            assertFalse(verifier.verify(signed.statusCode(), tampered, nonce,
                Long.parseLong(serverTime), signature, now),
                "positive control: flipping a body byte must break verification");
            assertFalse(verifier.verify(signed.statusCode(), signed.body(), nonce + "x",
                Long.parseLong(serverTime), signature, now),
                "positive control: replaying onto another nonce must break verification");
        }
    }

    /** A nonce header the signer cannot cover must degrade to unsigned, never to a dropped connection. */
    @Test void malformedNonceHeadersDoNotBreakTheResponse() throws Exception {
        try (Started started = new Started()) {
            // The third and fourth values are the regression: they are decodable base64url, so a naive
            // length/charset check lets them through, and ResponseSigner.sign then throws. Before the
            // fix that exception escaped the handler and the connection was reset with no response,
            // which any client could trigger at will on a session route.
            String padded = java.util.Base64.getUrlEncoder().encodeToString(random16());
            String fifteenBytes = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString(new byte[15]);
            String[] bad = {"short", "x".repeat(200), "nonce\u00e9withlatin1", padded, fifteenBytes};
            for (String value : bad) {
                HttpResponse<byte[]> response = started.getWithNonce("/v1/site/bindings", value);
                assertEquals(200, response.statusCode(),
                    "nonce of length " + value.length() + " must not fail the read");
                assertNull(response.headers().firstValue("X-BP-Response-Signature").orElse(null),
                    "an unsignable nonce must produce no signature, not a garbage one");
                assertNotNull(response.headers().firstValue("X-BP-Server-Time").orElse(null));
            }
        }
    }

    private static byte[] random16() {
        byte[] value = new byte[16];
        new java.security.SecureRandom().nextBytes(value);
        return value;
    }

    /** Exactly the form ResponseSigner accepts: unpadded canonical base64url of 16 bytes. */
    private static String canonicalNonce() {
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(random16());
    }

    @Test void unknownSessionTokenIsRejectedWithoutTouchingTheDatabase() throws Exception {
        try (Started started = new Started()) {
            HttpResponse<byte[]> response = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create(started.base() + "/v1/site/bindings"))
                    .timeout(Duration.ofSeconds(5))
                    .header("Authorization", "Bearer not-a-real-token")
                    .header("X-BP-Site-Id", SITE_A.toString())
                    .GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(401, response.statusCode(), "body: " + text(response));
            assertTrue(started.script.sql.stream().noneMatch(s -> s.contains("FROM site_bindings")
                    && s.contains("site_id = ?")),
                "an unauthenticated request must not reach the binding store: " + started.script.sql);
        }
    }

    /**
     * The audit route over the assembled platform: entries come from the scripted audit_events table,
     * rendered with the same page shape, and the query is scoped to the requesting site in SQL.
     */
    @Test void auditRouteServesPersistedEntriesForTheRequestingSite() throws Exception {
        try (Started started = new Started()) {
            Map<String, Object> first = new LinkedHashMap<>();
            first.put("actor_id", ACCOUNT.toString());
            first.put("site_id", SITE_A.toString());
            first.put("action", "binding.create");
            first.put("subject_type", "binding");
            first.put("subject_id", KEY_ID);
            first.put("outcome", "created");
            first.put("trace_id", "trace-1");
            first.put("safe_metadata", "{\"version\":\"1\"}");
            first.put("created_at", Timestamp.from(Instant.parse("2026-12-17T06:00:00Z")));
            started.script.auditRows.add(first);

            HttpResponse<byte[]> response = started.get("/v1/site/audit?limit=10");
            assertEquals(200, response.statusCode(), "body: " + text(response));
            String body = text(response);
            assertTrue(body.contains("\"action\":\"binding.create\""), body);
            assertTrue(body.contains("\"outcome\":\"created\""), body);
            assertTrue(body.contains("\"included\":1"), body);
            assertTrue(body.contains("\"nextBefore\":0"), body);
            assertTrue(body.contains("\"metadata\":{\"version\":\"1\"}"), "metadata must round-trip: " + body);
            assertTrue(started.script.sql.stream().anyMatch(s -> s.contains("FROM audit_events WHERE site_id = ?")
                    && s.contains("ORDER BY created_at ASC, id ASC")
                    && s.contains("LIMIT ? OFFSET ?")),
                "the page must be scoped and ordered in SQL: " + started.script.sql);
            assertTrue(started.script.auditInserts.get() >= 1, "serving the trail is itself an audited action");
        }
    }

    @Test void bindingAdminRoutesRequirePostAndASession() throws Exception {
        try (Started started = new Started()) {
            String body = "{\"siteId\":\"" + SITE_A + "\",\"keyId\":\"" + KEY_ID + "\",\"version\":7}";
            // No bearer: the site's own key would be a credential, but these routes never accept one.
            assertEquals(401, started.postAnonymous("/v1/site/bindings:suspend", body).statusCode());
            // The same path with GET is not a read route; it must not fall through to the listing.
            assertEquals(405, started.get("/v1/site/bindings:suspend").statusCode());
            assertEquals(404, started.post("/v1/site/bindings:explode", body).statusCode());
            // A body without the version the operator read is refused before any store call.
            assertEquals(400, started.post("/v1/site/bindings:suspend",
                "{\"siteId\":\"" + SITE_A + "\",\"keyId\":\"" + KEY_ID + "\"}").statusCode());
            assertEquals(0, started.script.bindingSwitches.get(), "nothing may be written: " + started.script.sql);
        }
    }

    @Test void bindingCreateNeedsAPlatformAdministrator() throws Exception {
        String create = "{\"siteId\":\"" + SITE_A + "\",\"accountId\":\"" + ACCOUNT
            + "\",\"keyId\":\"key_fresh\",\"graceDays\":14}";
        try (Started started = new Started()) {                  // signed in as SITE_ADMIN for SITE_A
            HttpResponse<byte[]> denied = started.post("/v1/site/bindings:create", create);
            assertEquals(403, denied.statusCode(), "body: " + text(denied));
            assertEquals("FORBIDDEN", denied.headers().firstValue("X-BP-Error-Code").orElse(null));
            assertEquals(0, started.script.bindingInserts.get(), "no INSERT may be attempted: " + started.script.sql);
        }
        try (Started started = new Started(true)) {              // platform administrator, row already there
            HttpResponse<byte[]> clash = started.post("/v1/site/bindings:create", create);
            // site_id is unique: the clash comes from the constraint, not from a prior lookup.
            assertEquals(409, clash.statusCode(), "body: " + text(clash));
            assertEquals("CONFLICT", clash.headers().firstValue("X-BP-Error-Code").orElse(null));
            assertEquals(1, started.script.bindingInserts.get());
            assertTrue(started.script.sql.stream().anyMatch(s -> s.startsWith("INSERT INTO site_bindings")
                && s.contains("ON CONFLICT DO NOTHING")),
                "the insert must not replace an existing binding: " + started.script.sql);
            assertTrue(started.script.sql.stream().filter(s -> s.startsWith("INSERT INTO site_bindings"))
                .noneMatch(s -> s.toLowerCase().contains("secret")),
                "binding SQL must never carry secret material: " + started.script.sql);
        }
    }

    @Test void pendingBindingIsVisibleThenActivatesAndStaleReplayLoses() throws Exception {
        String key = "key_fresh";
        String fingerprint = "ab".repeat(32);
        try (Started started = new Started(true)) {
            started.script.bindingPresent = false;               // nothing bound yet
            HttpResponse<byte[]> created = started.post("/v1/site/bindings:create",
                "{\"siteId\":\"" + SITE_A + "\",\"accountId\":\"" + ACCOUNT + "\",\"keyId\":\"" + key
                    + "\",\"graceDays\":14}");
            assertEquals(201, created.statusCode(), "body: " + text(created));
            String createdBody = text(created);
            assertTrue(createdBody.contains("\"status\":\"pending\""), createdBody);
            assertTrue(createdBody.contains("\"version\":1"), createdBody);
            // The defect fixed this round: a pending row has no bound_at, and it must still be rendered.
            assertTrue(createdBody.contains("\"boundAt\":null"), createdBody);
            assertTrue(createdBody.contains("\"allowedTransitions\":[\"active\",\"revoked\"]"), createdBody);
            assertEquals("pending", started.script.bindingStatus);

            HttpResponse<byte[]> listed = started.get("/v1/site/bindings");
            assertEquals(200, listed.statusCode(), "body: " + text(listed));
            assertTrue(text(listed).contains("\"included\":1"), "the pending row must appear in the listing: " + text(listed));
            assertTrue(text(listed).contains("\"status\":\"pending\""), text(listed));
            assertTrue(text(listed).contains("\"boundAt\":null"), text(listed));

            HttpResponse<byte[]> activated = started.post("/v1/site/bindings:activate",
                "{\"siteId\":\"" + SITE_A + "\",\"keyId\":\"" + key + "\",\"version\":1,\"fingerprintDigestHex\":\""
                    + fingerprint + "\"}");
            assertEquals(200, activated.statusCode(), "body: " + text(activated));
            String activeBody = text(activated);
            assertTrue(activeBody.contains("\"outcome\":\"activated\""), activeBody);
            assertTrue(activeBody.contains("\"status\":\"active\""), activeBody);
            assertTrue(activeBody.contains("\"version\":2"), activeBody);
            assertFalse(activeBody.contains("\"boundAt\":null"), "activation must stamp bound_at: " + activeBody);
            assertEquals("active", started.script.bindingStatus);
            assertEquals(2L, started.script.bindingVersion);
            assertEquals(fingerprint, started.script.bindingFingerprint);

            // Same body again: the version the operator read is gone, so the change must not apply.
            HttpResponse<byte[]> stale = started.post("/v1/site/bindings:activate",
                "{\"siteId\":\"" + SITE_A + "\",\"keyId\":\"" + key + "\",\"version\":1}");
            assertEquals(409, stale.statusCode(), "body: " + text(stale));
            assertEquals(2L, started.script.bindingVersion, "a stale activate must not move the version");
            assertEquals(1, started.script.bindingSwitches.get(), "only the accepted change may write: " + started.script.sql);
            assertTrue(started.script.sql.stream().anyMatch(s -> s.startsWith("UPDATE site_bindings")
                && s.contains("WHERE site_id = ? AND key_id = ? AND status = ? AND version = ?")),
                "the state change must be a guarded compare-and-switch: " + started.script.sql);
            assertTrue(started.script.sql.stream().filter(s -> s.startsWith("UPDATE site_bindings"))
                .noneMatch(s -> s.contains("last_seen_at")),
                "an administrative write must not forge heartbeat evidence: " + started.script.sql);
            assertTrue(started.script.auditInserts.get() >= 3,
                "create, activate and the refused replay are all audited: " + started.script.auditInserts.get());
        }
    }

    @Test void suspendedSiteCanBeReactivatedButRevocationIsTerminal() throws Exception {
        String body = "{\"siteId\":\"" + SITE_A + "\",\"keyId\":\"" + KEY_ID + "\",\"version\":";
        try (Started started = new Started(true)) {
            HttpResponse<byte[]> suspended = started.post("/v1/site/bindings:suspend", body + "7}");
            assertEquals(200, suspended.statusCode(), "body: " + text(suspended));
            assertTrue(text(suspended).contains("\"status\":\"suspended\""), text(suspended));
            assertEquals(8L, started.script.bindingVersion);

            HttpResponse<byte[]> reactivated = started.post("/v1/site/bindings:activate", body + "8}");
            assertEquals(200, reactivated.statusCode(), "body: " + text(reactivated));
            assertTrue(text(reactivated).contains("\"status\":\"active\""), text(reactivated));
            assertEquals(9L, started.script.bindingVersion);

            HttpResponse<byte[]> revoked = started.post("/v1/site/bindings:revoke", body + "9}");
            assertEquals(200, revoked.statusCode(), "body: " + text(revoked));
            assertTrue(text(revoked).contains("\"status\":\"revoked\""), text(revoked));
            assertEquals(10L, started.script.bindingVersion);

            // revoked is terminal: neither re-activation nor suspension may revive it.
            assertEquals(409, started.post("/v1/site/bindings:activate", body + "10}").statusCode());
            assertEquals(409, started.post("/v1/site/bindings:suspend", body + "10}").statusCode());
            assertEquals("revoked", started.script.bindingStatus);
            assertEquals(10L, started.script.bindingVersion, "refused transitions must not write");
            assertEquals(3, started.script.bindingSwitches.get(), "exactly three accepted changes: " + started.script.sql);

            // and a site admin of a different site cannot touch this binding
            HttpResponse<byte[]> otherSite = started.post("/v1/site/bindings:suspend",
                "{\"siteId\":\"22222222-2222-4222-8222-222222222222\",\"keyId\":\"" + KEY_ID + "\",\"version\":10}");
            // platform administrators are global, so this reaches the store and finds nothing there.
            assertEquals(404, otherSite.statusCode(), "body: " + text(otherSite));
        }
    }
    private static String text(HttpResponse<byte[]> response) {
        return new String(response.body(), StandardCharsets.UTF_8);
    }
}
