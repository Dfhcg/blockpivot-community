package com.blockpivot.platform.sites;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
 * Statement shape and result mapping of {@link JdbcSiteSubscriptionCursor} under a fake JDBC driver.
 *
 * <p>This is NOT a PostgreSQL test: nothing is parsed or executed. What it pins is the text the
 * production code submits and the values it binds, because the tenancy property lives there - the
 * subscription is chosen through the binding's account in SQL. Dropping the join, dropping
 * {@code b.status = 'active'}, or filtering in Java after fetching would all turn this green-to-red.
 */
class JdbcSiteSubscriptionCursorTest {

    private static final UUID SITE = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final String KEY = "key_active";

    private static final class Recorder {
        final List<String> sql = new ArrayList<>();
        final Map<Integer, Object> params = new LinkedHashMap<>();
        Map<String, Object> columns = new LinkedHashMap<>();
        boolean hasRow = true;
        RuntimeException onExecute;
    }

    private static SiteSubscriptionCursor cursor(Recorder recorder) {
        ClassLoader loader = JdbcSiteSubscriptionCursorTest.class.getClassLoader();
        DataSource source = (DataSource) Proxy.newProxyInstance(loader, new Class<?>[]{DataSource.class},
            (proxy, method, args) -> "getConnection".equals(method.getName()) ? connection(recorder, loader) : null);
        return new JdbcSiteSubscriptionCursor(source);
    }

    private static Connection connection(Recorder recorder, ClassLoader loader) {
        return (Connection) Proxy.newProxyInstance(loader, new Class<?>[]{Connection.class},
            (proxy, method, args) -> "prepareStatement".equals(method.getName())
                ? statement(recorder, loader, (String) args[0]) : null);
    }

    private static PreparedStatement statement(Recorder recorder, ClassLoader loader, String sql) {
        recorder.sql.add(sql);
        return (PreparedStatement) Proxy.newProxyInstance(loader, new Class<?>[]{PreparedStatement.class},
            (proxy, method, args) -> {
                switch (method.getName()) {
                    case "setObject": case "setString":
                        recorder.params.put((Integer) args[0], args[1]);
                        return null;
                    case "executeQuery":
                        if (recorder.onExecute != null) throw recorder.onExecute;
                        return recorder.hasRow ? rows(recorder, loader) : empty(loader);
                    default:
                        return null;
                }
            });
    }

    private static ResultSet rows(Recorder recorder, ClassLoader loader) {
        int[] cursor = {-1};
        return (ResultSet) Proxy.newProxyInstance(loader, new Class<?>[]{ResultSet.class},
            (proxy, method, args) -> {
                switch (method.getName()) {
                    case "next": return ++cursor[0] < 1;
                    case "getString": return recorder.columns.get((String) args[0]);
                    case "getTimestamp": return recorder.columns.get((String) args[0]);
                    case "getLong": {
                        Object value = recorder.columns.get((String) args[0]);
                        return value == null ? 0L : ((Number) value).longValue();
                    }
                    default: return null;
                }
            });
    }

    private static ResultSet empty(ClassLoader loader) {
        int[] cursor = {-1};
        return (ResultSet) Proxy.newProxyInstance(loader, new Class<?>[]{ResultSet.class},
            (proxy, method, args) -> "next".equals(method.getName()) ? Boolean.FALSE : null);
    }

    private static Map<String, Object> activeRow() {
        Map<String, Object> columns = new LinkedHashMap<>();
        columns.put("status", "active");
        columns.put("expires_at", Timestamp.from(Instant.parse("2027-01-01T00:00:00Z")));
        columns.put("grace_until", Timestamp.from(Instant.parse("2027-01-08T00:00:00Z")));
        columns.put("read_only_until", null);
        columns.put("version", 4L);
        return columns;
    }

    @Test void selectsThroughTheBindingAccountAndRequiresAnActiveBinding() throws Exception {
        Recorder recorder = new Recorder();
        recorder.columns = activeRow();
        SiteSubscriptionCursor.Row row = cursor(recorder).findByKeyBinding(SITE, KEY);
        assertNotNull(row, "a well-formed row must map");
        assertEquals("active", row.status());
        assertEquals(4L, row.version());
        assertEquals(Instant.parse("2027-01-01T00:00:00Z"), row.expiresAt());
        assertEquals(1, recorder.sql.size());
        String sql = recorder.sql.get(0).replaceAll("\\s+", " ").trim();
        assertTrue(sql.contains("JOIN site_bindings b ON b.site_id = s.site_id AND b.account_id = s.account_id"),
            "subscription must be reached through the binding's account: " + sql);
        assertTrue(sql.contains("WHERE s.site_id = ? AND b.key_id = ? AND b.status = 'active'"),
            "both identifiers and the active filter must be in SQL: " + sql);
        assertTrue(sql.startsWith("SELECT s.status, s.expires_at, s.grace_until, s.read_only_until, s.version"),
            "only the five projection columns may be read: " + sql);
        assertNull(row.readOnlyUntil(), "an active row with no horizon must map to null, not to a date");
        assertEquals(SITE, recorder.params.get(1));
        assertEquals(KEY, recorder.params.get(2));
    }


    @Test void absentRowIsNoSubscriptionRatherThanAnError() throws Exception {
        Recorder recorder = new Recorder();
        recorder.hasRow = false;
        assertNull(cursor(recorder).findByKeyBinding(SITE, KEY));
        assertEquals(1, recorder.sql.size(), "the query must still have run with its filters");
    }

    @Test void unknownStatusOrNonPositiveVersionIsDiscardedNotThrown() throws Exception {
        Recorder badStatus = new Recorder();
        Map<String, Object> columns = activeRow();
        columns.put("status", "refunded");
        badStatus.columns = columns;
        assertNull(cursor(badStatus).findByKeyBinding(SITE, KEY), "an unmapped status must not become a projection");

        Recorder zeroVersion = new Recorder();
        Map<String, Object> zero = activeRow();
        zero.put("version", 0L);
        zeroVersion.columns = zero;
        assertNull(cursor(zeroVersion).findByKeyBinding(SITE, KEY), "version 0 would undercut the cache floor");

        Recorder graceWithoutEnd = new Recorder();
        Map<String, Object> grace = activeRow();
        grace.put("status", "grace");
        grace.put("grace_until", null);
        graceWithoutEnd.columns = grace;
        assertNull(cursor(graceWithoutEnd).findByKeyBinding(SITE, KEY));
    }

    /**
     * The read_only state exists in the projection only with a horizon. A row that claims the state
     * without one is malformed and must be dropped (the cursor's failure direction: the site loses a
     * projection rather than caching an invented boundary), never completed with a default.
     */
    @Test void readOnlyRowMapsWithItsHorizonAndIsRejectedWithoutOne() throws Exception {
        Recorder recorder = new Recorder();
        Map<String, Object> columns = activeRow();
        columns.put("status", "read_only");
        columns.put("read_only_until", Timestamp.from(Instant.parse("2027-02-07T00:00:00Z")));
        recorder.columns = columns;
        SiteSubscriptionCursor.Row row = cursor(recorder).findByKeyBinding(SITE, KEY);
        assertNotNull(row);
        assertEquals("read_only", row.status());
        assertEquals(Instant.parse("2027-02-07T00:00:00Z"), row.readOnlyUntil());

        Recorder missing = new Recorder();
        Map<String, Object> withoutHorizon = activeRow();
        withoutHorizon.put("status", "read_only");
        withoutHorizon.put("read_only_until", null);
        missing.columns = withoutHorizon;
        assertNull(cursor(missing).findByKeyBinding(SITE, KEY),
            "read_only without a horizon must not become a projection with an implied boundary");

        Recorder beforeExpiry = new Recorder();
        Map<String, Object> tooEarly = activeRow();
        tooEarly.put("status", "read_only");
        tooEarly.put("read_only_until", Timestamp.from(Instant.parse("2026-12-31T00:00:00Z")));
        beforeExpiry.columns = tooEarly;
        assertNull(cursor(beforeExpiry).findByKeyBinding(SITE, KEY),
            "a horizon before expiry contradicts the row it belongs to");
    }

    @Test void missingExpiryIsDiscarded() throws Exception {
        Recorder recorder = new Recorder();
        Map<String, Object> columns = activeRow();
        columns.put("expires_at", null);
        recorder.columns = columns;
        assertNull(cursor(recorder).findByKeyBinding(SITE, KEY));
    }

    /** A key id that cannot be a legal identifier must never reach the driver at all. */
    @Test void malformedKeyIdsNeverReachTheDatabase() throws Exception {
        Recorder recorder = new Recorder();
        SiteSubscriptionCursor cursor = cursor(recorder);
        for (String bad : new String[]{null, "", "has space", "x".repeat(65), "semi;colon"}) {
            assertNull(cursor.findByKeyBinding(SITE, bad));
        }
        assertTrue(recorder.sql.isEmpty(), "no statement may be prepared: " + recorder.sql);
    }

    @Test void nullSiteIdIsRejectedAndSqlFailureIsReportedAsStateFailure() throws Exception {
        Recorder recorder = new Recorder();
        SiteSubscriptionCursor cursor = cursor(recorder);
        assertThrows(NullPointerException.class, () -> cursor.findByKeyBinding(null, KEY));
        assertTrue(recorder.sql.isEmpty());

        Recorder broken = new Recorder();
        broken.onExecute = new IllegalStateException("connection lost");
        assertThrows(RuntimeException.class, () -> cursor(broken).findByKeyBinding(SITE, KEY),
            "an infrastructure failure must not be mistaken for 'no subscription'");
    }
}
