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
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;

/**
 * Statement shape and result mapping of {@link JdbcSiteBindingDirectory}, driven by a fake JDBC driver.
 *
 * <p>This is NOT a PostgreSQL test: the fake neither parses nor executes SQL. What it can pin is the
 * text the production code submits and the values it binds - which is exactly where the safety property
 * lives. If someone drops {@code status = 'active'} from the heartbeat update, or moves the filter from
 * SQL into Java after {@code executeUpdate}, the assertions below fail.
 */
class JdbcSiteBindingDirectoryTest {

    private static final UUID SITE = UUID.fromString("11111111-1111-4111-8111-111111111111");

    /** Records what the code under test submitted. */
    private static final class Recorder {
        final List<String> sql = new ArrayList<>();
        final Map<Integer, Object> params = new LinkedHashMap<>();
        Map<String, Object> columns = new LinkedHashMap<>();
        boolean hasRow = true;
        int updateCount = 1;
    }

    private static JdbcSiteBindingDirectory directory(Recorder recorder) {
        DataSource source = (DataSource) Proxy.newProxyInstance(
            JdbcSiteBindingDirectoryTest.class.getClassLoader(), new Class<?>[]{DataSource.class},
            (proxy, method, args) -> method.getName().equals("getConnection")
                ? connection(recorder) : method.getName().equals("toString") ? "FakeDataSource" : null);
        return new JdbcSiteBindingDirectory(source);
    }

    private static Connection connection(Recorder recorder) {
        return (Connection) Proxy.newProxyInstance(
            JdbcSiteBindingDirectoryTest.class.getClassLoader(), new Class<?>[]{Connection.class},
            (proxy, method, args) -> method.getName().equals("prepareStatement")
                ? statement(recorder, (String) args[0]) : null);
    }

    private static PreparedStatement statement(Recorder recorder, String sql) {
        recorder.sql.add(sql);
        PreparedStatement statement = (PreparedStatement) Proxy.newProxyInstance(
            JdbcSiteBindingDirectoryTest.class.getClassLoader(),
            new Class<?>[]{PreparedStatement.class}, (proxy, method, args) -> {
                switch (method.getName()) {
                    case "setString": case "setObject": case "setTimestamp":
                        recorder.params.put((Integer) args[0], args[1]);
                        return null;
                    case "executeQuery":
                        return recorder.hasRow ? rows(recorder) : empty();
                    case "executeUpdate":
                        return recorder.updateCount;
                    case "close":
                        return null;
                    default:
                        return null;
                }
            });
        return statement;
    }

    private static ResultSet empty() {
        return (ResultSet) Proxy.newProxyInstance(
            JdbcSiteBindingDirectoryTest.class.getClassLoader(), new Class<?>[]{ResultSet.class},
            (proxy, method, args) -> method.getName().equals("next") ? Boolean.FALSE : null);
    }

    private static ResultSet rows(Recorder recorder) {
        int[] cursor = {-1};
        return (ResultSet) Proxy.newProxyInstance(
            JdbcSiteBindingDirectoryTest.class.getClassLoader(), new Class<?>[]{ResultSet.class},
            (proxy, method, args) -> {
                switch (method.getName()) {
                    case "next": return ++cursor[0] < 1;
                    case "getString": return recorder.columns.get((String) args[0]);
                    case "getObject": return recorder.columns.get((String) args[0]);
                    case "getBytes": return recorder.columns.get((String) args[0]);
                    case "getTimestamp": return recorder.columns.get((String) args[0]);
                    case "getInt": {
                        Object value = recorder.columns.get((String) args[0]);
                        return value == null ? 0 : (Integer) value;
                    }
                    case "getLong": {
                        Object value = recorder.columns.get((String) args[0]);
                        return value == null ? 0L : (Long) value;
                    }
                    case "close": return null;
                    default: return null;
                }
            });
    }

    private static Map<String, Object> activeRow() {
        Map<String, Object> columns = new LinkedHashMap<>();
        columns.put("site_id", SITE);
        columns.put("key_id", "key_a");
        columns.put("status", "active");
        columns.put("fingerprint_digest", null);
        columns.put("last_seen_at", null);
        columns.put("grace_days", 3);
        columns.put("version", 7L);
        return columns;
    }

    @Test void findByKeyIdScopesTheStatementAndMapsTheRow() {
        Recorder recorder = new Recorder();
        recorder.columns = activeRow();
        SiteBindingDirectory.KeyBinding binding = directory(recorder).findByKeyId("key_a");
        assertNotNull(binding);
        assertEquals(1, recorder.sql.size());
        assertTrue(recorder.sql.get(0).contains("WHERE key_id = ?"),
            "lookup must scope in SQL: " + recorder.sql.get(0));
        assertEquals("key_a", recorder.params.get(1), "key id must be a bound parameter");
        assertEquals(SITE, binding.siteId());
        assertTrue(binding.authorising());
        assertEquals(7L, binding.version());
        assertEquals(3, binding.graceDays());
        assertNull(binding.lastSeenAt());
    }

    @Test void digestIsRenderedAsLowercaseHex() {
        Recorder recorder = new Recorder();
        Map<String, Object> columns = activeRow();
        byte[] digest = new byte[32];
        java.util.Arrays.fill(digest, (byte) 0xab);
        columns.put("fingerprint_digest", digest);
        recorder.columns = columns;
        SiteBindingDirectory.KeyBinding binding = directory(recorder).findByKeyId("key_a");
        assertNotNull(binding);
        assertEquals(HexFormat.of().formatHex(digest), binding.fingerprintDigestHex());
    }

    @Test void absentKeyMapsToNull() {
        Recorder recorder = new Recorder();
        recorder.hasRow = false;
        assertNull(directory(recorder).findByKeyId("key_a"));
    }

    /** A row the record would reject must read as absent instead of throwing at the request path. */
    @Test void unknownStatusIsTreatedAsAbsent() {
        Recorder recorder = new Recorder();
        Map<String, Object> columns = activeRow();
        columns.put("status", "banana");
        recorder.columns = columns;
        assertNull(directory(recorder).findByKeyId("key_a"));
    }

    @Test void foreignRowIsDiscarded() {
        // The driver returning a different key id than asked for must not authorise that other binding.
        Recorder recorder = new Recorder();
        Map<String, Object> columns = activeRow();
        columns.put("key_id", "key_victim");
        recorder.columns = columns;
        assertNull(directory(recorder).findByKeyId("key_a"));
    }

    @Test void malformedKeyIdsNeverReachTheDatabase() {
        Recorder recorder = new Recorder();
        JdbcSiteBindingDirectory directory = directory(recorder);
        assertNull(directory.findByKeyId(null));
        assertNull(directory.findByKeyId("bad key!"));
        assertNull(directory.findByKeyId("a".repeat(65)));
        assertTrue(recorder.sql.isEmpty(), "no statement may be prepared: " + recorder.sql);
    }

    @Test void heartbeatUpdatesOnlyActiveRowsScopedBySiteAndKey() {
        Recorder recorder = new Recorder();
        Instant at = Instant.ofEpochSecond(1_800_000_000L);
        assertTrue(directory(recorder).touchLastSeen(SITE, "key_a", at));
        String sql = recorder.sql.get(0);
        assertTrue(sql.startsWith("UPDATE site_bindings"), sql);
        assertTrue(sql.contains("last_seen_at = ?"), "must set last_seen_at from a parameter: " + sql);
        assertTrue(sql.contains("site_id = ?") && sql.contains("key_id = ?"),
            "must scope by both identifiers in SQL: " + sql);
        assertTrue(sql.contains("status = 'active'"),
            "a non-active binding must not move last_seen_at: " + sql);
        assertTrue(sql.contains("updated_at"), "updated_at should track the write: " + sql);
        assertEquals(Timestamp.from(at), recorder.params.get(1));
        assertEquals(SITE, recorder.params.get(2));
        assertEquals("key_a", recorder.params.get(3));
    }

    /** Zero affected rows (concurrent revoke, or a suspended key) must surface as false, not success. */
    @Test void heartbeatReportsFalseWhenNoActiveRowChanged() {
        Recorder recorder = new Recorder();
        recorder.updateCount = 0;
        assertFalse(directory(recorder).touchLastSeen(SITE, "key_a", Instant.now()));
    }

    @Test void nullArgumentsAreRefusedBeforeTheDatabase() {
        Recorder recorder = new Recorder();
        JdbcSiteBindingDirectory directory = directory(recorder);
        assertThrows(NullPointerException.class, () -> directory.touchLastSeen(null, "key_a", Instant.now()));
        assertThrows(NullPointerException.class, () -> directory.touchLastSeen(SITE, null, Instant.now()));
        assertThrows(NullPointerException.class, () -> directory.touchLastSeen(SITE, "key_a", null));
        assertTrue(recorder.sql.isEmpty());
    }
}
