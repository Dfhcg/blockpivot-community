package com.blockpivot.platform.sites;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;

/**
 * Statement shapes and row mapping of {@link JdbcSiteBindingStore} under a fake JDBC driver.
 *
 * <p>This is NOT a PostgreSQL test - nothing parses or executes SQL. It pins what the production code
 * submits and how it interprets rows back, which is where the two safety properties live: a listing must
 * show a pending binding (the row an operator acts on), and a status change must be unable to apply to a
 * row the caller did not read.
 */
class JdbcSiteBindingStoreTest {

    private static final UUID SITE = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID ACCOUNT = UUID.fromString("33333333-3333-4333-8333-333333333333");
    private static final String KEY = "key_active";
    private static final Instant T0 = Instant.parse("2026-12-17T06:00:00Z");

    private static final class Recorder {
        final List<String> sql = new ArrayList<>();
        final Map<Integer, Object> params = new LinkedHashMap<>();
        Map<String, Object> columns = new LinkedHashMap<>();
        boolean hasRow = true;
        int updateCount = 1;

        String lastSql() { return sql.get(sql.size() - 1); }
    }

    private static JdbcSiteBindingStore store(Recorder recorder) {
        ClassLoader loader = JdbcSiteBindingStoreTest.class.getClassLoader();
        DataSource source = (DataSource) Proxy.newProxyInstance(loader, new Class<?>[]{DataSource.class},
            (proxy, method, args) -> "getConnection".equals(method.getName())
                ? connection(loader, recorder) : null);
        return new JdbcSiteBindingStore(source);
    }

    private static Connection connection(ClassLoader loader, Recorder recorder) {
        return (Connection) Proxy.newProxyInstance(loader, new Class<?>[]{Connection.class},
            (proxy, method, args) -> "prepareStatement".equals(method.getName())
                ? statement(loader, recorder, (String) args[0]) : null);
    }

    private static PreparedStatement statement(ClassLoader loader, Recorder recorder, String sql) {
        recorder.sql.add(sql);
        recorder.params.clear();
        return (PreparedStatement) Proxy.newProxyInstance(loader, new Class<?>[]{PreparedStatement.class},
            (proxy, method, args) -> {
                switch (method.getName()) {
                    case "setObject": case "setString": case "setBytes": case "setTimestamp":
                    case "setInt": case "setLong":
                        recorder.params.put((Integer) args[0], args[1]);
                        return null;
                    case "executeQuery": return recorder.hasRow ? rows(loader, recorder) : empty(loader);
                    case "executeUpdate": return recorder.updateCount;
                    default: return null;
                }
            });
    }

    private static ResultSet rows(ClassLoader loader, Recorder recorder) {
        int[] cursor = {-1};
        return (ResultSet) Proxy.newProxyInstance(loader, new Class<?>[]{ResultSet.class},
            (proxy, method, args) -> {
                switch (method.getName()) {
                    case "next": return ++cursor[0] < 1;
                    case "getString": return recorder.columns.get((String) args[0]);
                    case "getBytes": return recorder.columns.get((String) args[0]);
                    case "getTimestamp": return recorder.columns.get((String) args[0]);
                    case "getObject": return recorder.columns.get((String) args[0]);
                    case "getInt": {
                        Object value = recorder.columns.get((String) args[0]);
                        return value == null ? 0 : ((Number) value).intValue();
                    }
                    case "getLong": {
                        Object value = recorder.columns.get((String) args[0]);
                        return value == null ? 0L : ((Number) value).longValue();
                    }
                    case "wasNull": return recorder.columns.get((String) args[0]) == null;
                    default: return null;
                }
            });
    }

    private static ResultSet empty(ClassLoader loader) {
        return (ResultSet) Proxy.newProxyInstance(loader, new Class<?>[]{ResultSet.class},
            (proxy, method, args) -> "next".equals(method.getName()) ? Boolean.FALSE : null);
    }

    private static Map<String, Object> pendingColumns() {
        Map<String, Object> columns = new LinkedHashMap<>();
        columns.put("site_id", SITE);
        columns.put("account_id", null);          // not yet claimed
        columns.put("key_id", KEY);
        columns.put("status", "pending");
        columns.put("fingerprint_digest", null);
        columns.put("last_seen_at", null);
        columns.put("grace_days", 3);
        columns.put("version", 1L);
        columns.put("bound_at", null);            // never activated
        return columns;
    }

    @Test void pendingBindingsAreReturnedRatherThanSilentlyDropped() {
        Recorder recorder = new Recorder();
        recorder.columns = pendingColumns();
        SiteBinding binding = store(recorder).find(SITE, KEY);
        assertNotNull(binding, "a row the operator must act on cannot be invisible");
        assertEquals("pending", binding.status());
        assertNull(binding.accountId());
        assertNull(binding.boundAt());
        assertFalse(binding.authorising());
        assertEquals(KEY, recorder.params.get(2));
        assertTrue(recorder.lastSql().contains("WHERE site_id = ? AND key_id = ?"),
            "single-row reads stay scoped by both keys: " + recorder.lastSql());
    }

    /** Rows that genuinely cannot be interpreted stay hidden; a listing must not die on them. */
    @Test void genuinelyUninterpretableRowsAreSkipped() {
        Recorder unknownStatus = new Recorder();
        Map<String, Object> columns = pendingColumns();
        columns.put("status", "enabled");
        unknownStatus.columns = columns;
        assertNull(store(unknownStatus).find(SITE, KEY));

        Recorder badKey = new Recorder();
        Map<String, Object> bad = pendingColumns();
        bad.put("key_id", "has space");
        badKey.columns = bad;
        assertNull(store(badKey).find(SITE, KEY));

        Recorder noSite = new Recorder();
        Map<String, Object> orphan = pendingColumns();
        orphan.put("site_id", null);
        noSite.columns = orphan;
        assertNull(store(noSite).find(SITE, KEY), "a binding with no site cannot be scoped");

        Recorder absent = new Recorder();
        absent.hasRow = false;
        assertNull(store(absent).find(SITE, KEY));

        // A site id that differs from the request is never returned, even if the driver ignored the
        // predicate: the post-read check is defence in depth against a view or a driver bug.
        Recorder foreign = new Recorder();
        Map<String, Object> other = pendingColumns();
        other.put("site_id", UUID.fromString("99999999-9999-4999-8999-999999999999"));
        foreign.columns = other;
        assertNull(store(foreign).find(SITE, KEY));
        // null arguments never reach the driver at all.
        Recorder untouched = new Recorder();
        JdbcSiteBindingStore store = store(untouched);
        assertNull(store.find(null, KEY));
        assertNull(store.find(SITE, null));
        assertTrue(untouched.sql.isEmpty());
    }

    @Test void insertIsGuardedByTheUniqueKeysAndCarriesNoSecretMaterial() {
        Recorder recorder = new Recorder();
        SiteBinding pending = new SiteBinding(SITE, ACCOUNT, KEY, "pending", null, null, 3, 1L, null);
        assertTrue(store(recorder).insert(pending));
        String sql = recorder.lastSql();
        assertTrue(sql.startsWith("INSERT INTO site_bindings"), sql);
        assertTrue(sql.endsWith("ON CONFLICT DO NOTHING"),
            "a duplicate site id or key id must be a no-op, not an overwrite: " + sql);
        assertFalse(sql.toLowerCase().contains("secret"), "no column may hold key material: " + sql);
        assertFalse(sql.toLowerCase().contains("hmac"), sql);
        assertFalse(sql.contains("created_at") || sql.contains("updated_at"),
            "the database clock stamps those: " + sql);
        assertTrue(sql.contains("account_id") && sql.contains("bound_at"));
        assertEquals(SITE, recorder.params.get(2));
        assertEquals(ACCOUNT, recorder.params.get(3));
        assertEquals(KEY, recorder.params.get(4));
        assertEquals("pending", recorder.params.get(6));
        assertEquals(1L, recorder.params.get(9));
        assertNull(recorder.params.get(5), "no fingerprint yet");
        assertNull(recorder.params.get(10), "no binding moment yet");

        Recorder clash = new Recorder();
        clash.updateCount = 0;
        assertFalse(store(clash).insert(pending), "zero rows means the unique key was taken");
    }

    @Test void switchCannotTargetARowTheCallerDidNotRead() {
        byte[] digest = java.util.HexFormat.of().parseHex("ab".repeat(32));
        Recorder recorder = new Recorder();
        assertEquals(1, store(recorder).switchStatus(SITE, KEY, "pending", 1L, "active", digest, T0));
        String sql = recorder.lastSql();
        assertTrue(sql.contains("WHERE site_id = ? AND key_id = ? AND status = ? AND version = ?"),
            "the guard must be in SQL, not in Java after the write: " + sql);
        assertTrue(sql.contains("SET status = ?, fingerprint_digest = ?, bound_at = ?, version = version + 1"),
            sql);
        assertTrue(sql.contains("updated_at = now()"), sql);
        assertFalse(sql.contains("last_seen_at"),
            "an administrative change must not fabricate heartbeat evidence: " + sql);
        assertEquals("active", recorder.params.get(1));
        assertTrue(recorder.params.get(2) instanceof byte[], "the digest binds as binary, not hex text");
        assertEquals(32, ((byte[]) recorder.params.get(2)).length);
        assertEquals(T0, ((Timestamp) recorder.params.get(3)).toInstant());
        assertEquals(SITE, recorder.params.get(4));
        assertEquals(KEY, recorder.params.get(5));
        assertEquals("pending", recorder.params.get(6));
        assertEquals(1L, recorder.params.get(7));

        // Zero rows is a lost race, surfaced as such rather than as success.
        Recorder loser = new Recorder();
        loser.updateCount = 0;
        assertEquals(0, store(loser).switchStatus(SITE, KEY, "pending", 1L, "active", null, null));
    }

    /** Optional columns are omitted, so no untyped NULL ever reaches a binary or timestamp parameter. */
    @Test void absentOptionalColumnsAreLeftOutOfTheStatement() {
        Recorder recorder = new Recorder();
        store(recorder).switchStatus(SITE, KEY, "active", 4L, "suspended", null, null);
        String sql = recorder.lastSql();
        assertFalse(sql.contains("fingerprint_digest"), sql);
        assertFalse(sql.contains("bound_at"), sql);
        assertEquals("suspended", recorder.params.get(1));
        assertEquals(SITE, recorder.params.get(2));
        assertEquals(KEY, recorder.params.get(3));
        assertEquals("active", recorder.params.get(4));
        assertEquals(4L, recorder.params.get(5));
        assertEquals(5, recorder.params.size(), "no phantom binding slot for omitted columns");
    }

    @Test void invalidArgumentsFailBeforeAnyStatementIsPrepared() {
        Recorder recorder = new Recorder();
        JdbcSiteBindingStore store = store(recorder);
        byte[] short31 = new byte[31];
        assertThrows(IllegalArgumentException.class,
            () -> store.switchStatus(SITE, "bad key!", "active", 1L, "revoked", null, null));
        assertThrows(IllegalArgumentException.class,
            () -> store.switchStatus(SITE, KEY, "active", 1L, "enabled", null, null));
        assertThrows(IllegalArgumentException.class,
            () -> store.switchStatus(SITE, KEY, "unknown", 1L, "active", null, null));
        assertThrows(IllegalArgumentException.class,
            () -> store.switchStatus(SITE, KEY, null, 1L, "active", null, null));
        assertThrows(IllegalArgumentException.class,
            () -> store.switchStatus(SITE, KEY, "active", 1L, "revoked", short31, null));
        assertThrows(NullPointerException.class, () -> store.switchStatus(null, KEY, "active", 1L, "revoked", null, null));
        assertThrows(NullPointerException.class, () -> store.insert(null));
        assertTrue(recorder.sql.isEmpty(), "validation must precede the database: " + recorder.sql);
    }

    @Test void listingStaysSiteScopedAndBoundedInSql() {
        Recorder recorder = new Recorder();
        recorder.columns = pendingColumns();
        recorder.columns.put("account_id", ACCOUNT);
        recorder.columns.put("bound_at", Timestamp.from(T0));
        recorder.columns.put("status", "active");
        List<SiteBinding> bindings = store(recorder).listBySite(SITE, 5_000, -3);
        assertEquals(1, bindings.size());
        String sql = recorder.lastSql();
        assertTrue(sql.contains("WHERE site_id = ?"), sql);
        assertTrue(sql.contains("LIMIT ? OFFSET ?"), sql);
        assertEquals(JdbcSiteBindingStore.MAX_LIST_LIMIT, recorder.params.get(2),
            "an oversized limit must be clamped, not honoured");
        assertEquals(0, recorder.params.get(3), "a negative offset is not a backwards page");
        assertTrue(sql.contains("ORDER BY bound_at DESC"),
            "the page order must be declared in SQL: " + sql);

        Recorder all = new Recorder();
        all.columns = recorder.columns;
        store(all).listAll(10, 20);
        assertFalse(all.lastSql().contains("WHERE"), "listAll is the administrator view");
        assertEquals(10, all.params.get(1));
        assertEquals(20, all.params.get(2));
    }
}
