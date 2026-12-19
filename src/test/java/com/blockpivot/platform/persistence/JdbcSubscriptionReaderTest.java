package com.blockpivot.platform.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.blockpivot.platform.subscriptions.SubscriptionStateMachine;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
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
 * Statement shape and row mapping of {@link JdbcSubscriptionReader} under a fake JDBC driver.
 *
 * <p>Not a PostgreSQL test - nothing executes the SQL. What is pinned here is whose subscription "the
 * site's subscription" means (the bound account's, via the join) and that a row this code cannot
 * represent is reported instead of being turned into "no subscription".
 */
class JdbcSubscriptionReaderTest {

    private static final UUID SITE = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID SUBSCRIPTION_ID = UUID.fromString("44444444-4444-4444-8444-444444444444");
    private static final Instant EXPIRES = Instant.parse("2027-01-01T00:00:00Z");
    private static final Instant GRACE = Instant.parse("2027-01-08T00:00:00Z");
    private static final Instant READ_ONLY = Instant.parse("2027-02-07T00:00:00Z");

    private static final class Recorder {
        final List<String> sql = new ArrayList<>();
        final List<Map<Integer, Object>> params = new ArrayList<>();
        Map<String, Object> row = new LinkedHashMap<>();
        boolean hasRow = true;
        SQLException failure;

        String lastSql() { return sql.get(sql.size() - 1); }
        Map<Integer, Object> lastParams() { return params.get(params.size() - 1); }
    }

    private static JdbcSubscriptionReader reader(Recorder recorder) {
        ClassLoader loader = JdbcSubscriptionReaderTest.class.getClassLoader();
        DataSource source = (DataSource) Proxy.newProxyInstance(loader, new Class<?>[]{DataSource.class},
            (proxy, method, args) -> "getConnection".equals(method.getName()) ? connection(loader, recorder) : null);
        return new JdbcSubscriptionReader(source);
    }

    private static Connection connection(ClassLoader loader, Recorder recorder) {
        return (Connection) Proxy.newProxyInstance(loader, new Class<?>[]{Connection.class},
            (proxy, method, args) -> "prepareStatement".equals(method.getName())
                ? statement(loader, recorder, (String) args[0]) : null);
    }

    private static PreparedStatement statement(ClassLoader loader, Recorder recorder, String sql) {
        recorder.sql.add(sql);
        Map<Integer, Object> bound = new LinkedHashMap<>();
        recorder.params.add(bound);
        return (PreparedStatement) Proxy.newProxyInstance(loader, new Class<?>[]{PreparedStatement.class},
            (proxy, method, args) -> {
                switch (method.getName()) {
                    case "setObject": case "setString": case "setInt": case "setLong":
                        bound.put((Integer) args[0], args[1]);
                        return null;
                    case "executeQuery":
                        if (recorder.failure != null) throw recorder.failure;
                        return recorder.hasRow ? rows(loader, recorder, new boolean[]{false}) : empty(loader);
                    default:
                        return null;
                }
            });
    }

    private static ResultSet rows(ClassLoader loader, Recorder recorder, boolean[] cursor) {
        String[] last = {null};
        return (ResultSet) Proxy.newProxyInstance(loader, new Class<?>[]{ResultSet.class},
            (proxy, method, args) -> {
                switch (method.getName()) {
                    case "next": { if (cursor[0]) return false; cursor[0] = true; return true; }
                    case "getObject": return recorder.row.get((String) args[0]);
                    case "getString": {
                        Object value = recorder.row.get((String) args[0]);
                        return value == null ? null : (String) value;
                    }
                    case "getTimestamp": return recorder.row.get((String) args[0]);
                    case "getLong": {
                        last[0] = (String) args[0];
                        Object value = recorder.row.get(last[0]);
                        return value == null ? 0L : ((Number) value).longValue();
                    }
                    case "wasNull": return last[0] != null && recorder.row.get(last[0]) == null;
                    default: return null;
                }
            });
    }

    private static ResultSet empty(ClassLoader loader) {
        return (ResultSet) Proxy.newProxyInstance(loader, new Class<?>[]{ResultSet.class},
            (proxy, method, args) -> "next".equals(method.getName()) ? Boolean.FALSE : null);
    }

    private static Map<String, Object> activeRow() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", SUBSCRIPTION_ID);
        row.put("status", "active");
        row.put("expires_at", Timestamp.from(EXPIRES));
        row.put("grace_until", Timestamp.from(GRACE));
        row.put("read_only_until", null);
        row.put("version", 4L);
        return row;
    }

    @Test void selectJoinsThroughTheBindingsAccountAndScopesBySite() {
        Recorder recorder = new Recorder();
        recorder.row = activeRow();
        reader(recorder).find(SITE);
        assertEquals(1, recorder.sql.size());
        String sql = recorder.lastSql();
        assertTrue(sql.contains("FROM subscriptions s JOIN site_bindings b"), sql);
        assertTrue(sql.contains("ON b.site_id = s.site_id AND b.account_id = s.account_id"),
            "the subscriber is the account the site is bound to, not any account in the site: " + sql);
        assertTrue(sql.contains("WHERE s.site_id = ?"), "scope is bound and site-only: " + sql);
        assertFalse(sql.toUpperCase().contains("ORDER BY"), "site_bindings.site_id is unique; no row may be picked arbitrarily: " + sql);
        assertTrue(sql.contains("s.read_only_until"), "the read_only horizon must be read, not defaulted: " + sql);
        assertEquals(SITE, recorder.lastParams().get(1));
    }

    @Test void activeRowMapsIncludingAbsentReadOnlyHorizon() {
        Recorder recorder = new Recorder();
        recorder.row = activeRow();
        SubscriptionStateMachine.Subscription subscription = reader(recorder).find(SITE);
        assertEquals(SUBSCRIPTION_ID, subscription.id());
        assertEquals(SubscriptionStateMachine.State.ACTIVE, subscription.state());
        assertEquals(EXPIRES, subscription.expiresAt());
        assertEquals(GRACE, subscription.graceUntil());
        assertNull(subscription.readOnlyUntil());
        assertEquals(4L, subscription.version());
    }

    @Test void readOnlyRowCarriesItsHorizon() {
        Recorder recorder = new Recorder();
        Map<String, Object> row = activeRow();
        row.put("status", "read_only");
        row.put("read_only_until", Timestamp.from(READ_ONLY));
        recorder.row = row;
        SubscriptionStateMachine.Subscription subscription = reader(recorder).find(SITE);
        assertEquals(SubscriptionStateMachine.State.READ_ONLY, subscription.state());
        assertEquals(READ_ONLY, subscription.readOnlyUntil());
    }

    @Test void readOnlyWithoutHorizonIsReportedNotInvented() {
        Recorder recorder = new Recorder();
        Map<String, Object> row = activeRow();
        row.put("status", "read_only");
        row.put("read_only_until", null);
        recorder.row = row;
        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> reader(recorder).find(SITE));
        assertTrue(failure.getMessage().contains("read only") || failure.getMessage().contains("Read-only"),
            "the reason must name the missing horizon: " + failure.getMessage());
    }

    @Test void graceWithoutGraceUntilIsReported() {
        Recorder recorder = new Recorder();
        Map<String, Object> row = activeRow();
        row.put("status", "grace");
        row.put("grace_until", null);
        recorder.row = row;
        assertThrows(IllegalStateException.class, () -> reader(recorder).find(SITE));
    }

    @Test void unknownStatusAndUnreadableColumnsAreReported() {
        for (Object[] broken : new Object[][]{
                {"status", "paused"}, {"status", null}, {"id", "not-a-uuid"}, {"id", null},
                {"expires_at", null}, {"version", null}}) {
                Recorder recorder = new Recorder();
            Map<String, Object> row = activeRow();
            row.put((String) broken[0], broken[1]);
            recorder.row = row;
            assertThrows(IllegalStateException.class, () -> reader(recorder).find(SITE),
                "row must not silently become 'no subscription': " + broken[0] + "=" + broken[1]);
        }
    }

    @Test void uuidColumnsMayArriveAsText() {
        Recorder recorder = new Recorder();
        Map<String, Object> row = activeRow();
        row.put("id", SUBSCRIPTION_ID.toString());
        recorder.row = row;
        assertEquals(SUBSCRIPTION_ID, reader(recorder).find(SITE).id());
    }

    @Test void noRowMeansNoSubscription() {
        Recorder recorder = new Recorder();
        recorder.hasRow = false;
        assertNull(reader(recorder).find(SITE));
    }

    /** The claim in the javadoc is that operators get told; this pins that a log line is actually emitted. */
    @Test void invalidRowIsLoggedWithItsSiteAndReasonWithoutRowContent() {
        Recorder recorder = new Recorder();
        Map<String, Object> row = activeRow();
        row.put("status", "read_only");
        row.put("read_only_until", null);
        recorder.row = row;
        PrintStream original = System.err;
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try {
            System.setErr(new PrintStream(buffer, true, StandardCharsets.UTF_8));
            assertThrows(IllegalStateException.class, () -> reader(recorder).find(SITE));
        } finally {
            System.setErr(original);
        }
        String logged = buffer.toString(StandardCharsets.UTF_8);
        assertTrue(logged.contains("BLOCKPIVOT_SUBSCRIPTION_ROW_INVALID"), logged);
        assertTrue(logged.contains(SITE.toString()), "the log must name the site: " + logged);
        assertTrue(logged.contains("readOnlyUntil"), "and the reason: " + logged);
        assertFalse(logged.contains(EXPIRES.toString()), "no row content may reach the log: " + logged);
    }

    @Test void storageFailurePropagates() {
        Recorder recorder = new Recorder();
        recorder.failure = new SQLException("subscriptions unreadable");
        Exception failure = assertThrows(Exception.class, () -> reader(recorder).find(SITE));
        assertTrue(failure instanceof IllegalStateException, failure.toString());
        assertTrue(failure.getCause() instanceof SQLException, "the SQL cause must be preserved: " + failure);
    }

    @Test void nullSiteIsRejectedBeforeAnyQuery() {
        Recorder recorder = new Recorder();
        assertThrows(NullPointerException.class, () -> reader(recorder).find(null));
        assertTrue(recorder.sql.isEmpty(), "no statement may run for a null scope: " + recorder.sql);
    }
}
