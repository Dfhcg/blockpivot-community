package com.blockpivot.platform.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.blockpivot.platform.audit.AuditLog;
import com.blockpivot.platform.audit.AuditReader;
import java.lang.reflect.Proxy;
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
 * Statement shapes, window arithmetic and row mapping of {@link JdbcAuditReader} under a fake JDBC
 * driver.
 *
 * <p>This is NOT a PostgreSQL test: nothing parses or executes SQL. What it pins is the part where an
 * audit endpoint goes wrong silently - the window a client asked for, the scope of both statements, and
 * whether a row with awkward decoration still shows up instead of disappearing.
 */
class JdbcAuditReaderTest {

    private static final UUID SITE = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID ACTOR = UUID.fromString("33333333-3333-4333-8333-333333333333");

    private static final class Recorder {
        final List<String> sql = new ArrayList<>();
        final List<Map<Integer, Object>> params = new ArrayList<>();
        long total;
        List<Map<String, Object>> rows = new ArrayList<>();
        SQLException failure;

        String lastSql() { return sql.get(sql.size() - 1); }
        Map<Integer, Object> lastParams() { return params.get(params.size() - 1); }
    }

    private static JdbcAuditReader reader(Recorder recorder) {
        ClassLoader loader = JdbcAuditReaderTest.class.getClassLoader();
        DataSource source = (DataSource) Proxy.newProxyInstance(loader, new Class<?>[]{DataSource.class},
            (proxy, method, args) -> "getConnection".equals(method.getName()) ? connection(loader, recorder) : null);
        return new JdbcAuditReader(source);
    }

    private static Connection connection(ClassLoader loader, Recorder recorder) {
        return (Connection) Proxy.newProxyInstance(loader, new Class<?>[]{Connection.class},
            (proxy, method, args) -> "prepareStatement".equals(method.getName())
                ? statement(loader, recorder, (String) args[0]) : null);
    }

    private static PreparedStatement statement(ClassLoader loader, Recorder recorder, String sql) {
        recorder.sql.add(sql);
        recorder.params.add(new LinkedHashMap<>());
        Map<Integer, Object> bound = recorder.params.get(recorder.params.size() - 1);
        boolean count = sql.startsWith("SELECT count(*)");
        return (PreparedStatement) Proxy.newProxyInstance(loader, new Class<?>[]{PreparedStatement.class},
            (proxy, method, args) -> {
                switch (method.getName()) {
                    case "setObject": case "setString": case "setInt": case "setLong": case "setTimestamp":
                        bound.put((Integer) args[0], args[1]);
                        return null;
                    case "executeQuery":
                        if (recorder.failure != null) throw recorder.failure;
                        return count
                            ? rows(loader, List.of(Map.<String, Object>of("total", recorder.total)))
                            : rows(loader, recorder.rows);
                    default:
                        return null;
                }
            });
    }

    private static ResultSet rows(ClassLoader loader, List<Map<String, Object>> rows) {
        int[] cursor = {-1};
        return (ResultSet) Proxy.newProxyInstance(loader, new Class<?>[]{ResultSet.class},
            (proxy, method, args) -> {
                switch (method.getName()) {
                    case "next": return ++cursor[0] < rows.size();
                    case "getString": { Object v = rows.get(cursor[0]).get((String) args[0]); return v == null ? null : (String) v; }
                    case "getObject": return rows.get(cursor[0]).get((String) args[0]);
                    case "getTimestamp": return rows.get(cursor[0]).get((String) args[0]);
                    case "getLong": {
                        Object v = rows.get(cursor[0]).get((String) args[0]);
                        return v == null ? 0L : ((Number) v).longValue();
                    }
                    case "close": return null;
                    default: return null;
                }
            });
    }

    private static Map<String, Object> row(String action, String metadata, Instant at) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("actor_id", ACTOR);
        row.put("site_id", SITE);
        row.put("action", action);
        row.put("subject_type", "site");
        row.put("subject_id", SITE.toString());
        row.put("outcome", "ok");
        row.put("trace_id", "trace-" + action);
        row.put("safe_metadata", metadata);
        row.put("created_at", at == null ? null : Timestamp.from(at));
        return row;
    }

    @Test void newestPageIsTheLastWindowOfTheSitesTimeline() throws Exception {
        Recorder recorder = new Recorder();
        recorder.total = 5;
        recorder.rows = List.of(row("binding.create", "{}", Instant.parse("2026-12-17T00:00:01Z")),
            row("binding.activate", "{}", Instant.parse("2026-12-17T00:00:02Z")));

        AuditReader.Page page = reader(recorder).page(SITE, 2, -1);

        assertEquals(2, recorder.sql.size(), "one count, one page query: " + recorder.sql);
        assertTrue(recorder.sql.get(0).contains("WHERE site_id = ?"), recorder.sql.get(0));
        assertTrue(recorder.lastSql().contains("WHERE site_id = ?"), recorder.lastSql());
        assertTrue(recorder.lastSql().contains("ORDER BY created_at ASC, id ASC"), recorder.lastSql());
        assertEquals(SITE, recorder.lastParams().get(1), "scope is bound, not interpolated");
        assertEquals(2, ((Number) recorder.lastParams().get(2)).intValue(), "LIMIT is the window length");
        assertEquals(3L, ((Number) recorder.lastParams().get(3)).longValue(), "OFFSET skips the newer rows");

        assertEquals(2, page.entries().size());
        assertEquals("binding.create", page.entries().get(0).action(), "oldest first inside the page");
        assertEquals("binding.activate", page.entries().get(1).action());
        assertEquals(3, page.nextBefore(), "next page continues at the same filtered position");
        assertTrue(page.truncated(), "older rows exist in front of this window");
    }

    @Test void olderPageEndsAtTheRequestedPosition() throws Exception {
        Recorder recorder = new Recorder();
        recorder.total = 5;
        recorder.rows = List.of(row("older", "{}", Instant.parse("2026-12-17T00:00:01Z")));

        AuditReader.Page page = reader(recorder).page(SITE, 2, 3);

        assertEquals(2, ((Number) recorder.lastParams().get(2)).intValue());
        assertEquals(1L, ((Number) recorder.lastParams().get(3)).longValue());
        assertEquals(1, page.nextBefore());
        assertTrue(page.truncated());
    }

    @Test void firstPageHasNoNextBeforeAndIsNotTruncated() throws Exception {
        Recorder recorder = new Recorder();
        recorder.total = 5;
        recorder.rows = List.of(row("a", "{}", Instant.parse("2026-12-17T00:00:01Z")));
        assertEquals(0, reader(recorder).page(SITE, 10, -1).nextBefore());
        assertEquals(5, ((Number) recorder.lastParams().get(2)).intValue(), "LIMIT is clamped to the available rows");
        assertEquals(0L, ((Number) recorder.lastParams().get(3)).longValue());
        assertTrue(!reader(recorder).page(SITE, 10, -1).truncated());

        // before smaller than the limit: the window starts at zero, so nothing is older than it.
        Recorder small = new Recorder();
        small.total = 5;
        small.rows = List.of(row("a", "{}", Instant.parse("2026-12-17T00:00:01Z")));
        AuditReader.Page page = reader(small).page(SITE, 2, 1);
        assertEquals(1, ((Number) small.lastParams().get(2)).intValue());
        assertEquals(0L, ((Number) small.lastParams().get(3)).longValue());
        assertEquals(0, page.nextBefore());
        assertTrue(!page.truncated());
    }

    @Test void emptySiteSkipsThePageQuery() throws Exception {
        Recorder recorder = new Recorder();
        recorder.total = 0;
        AuditReader.Page page = reader(recorder).page(SITE, 50, -1);
        assertEquals(1, recorder.sql.size(), "no page query when there is nothing to page: " + recorder.sql);
        assertTrue(page.entries().isEmpty());
        assertEquals(0, page.nextBefore());
        assertTrue(!page.truncated());
    }

    @Test void limitIsClampedBothWays() throws Exception {
        Recorder recorder = new Recorder();
        recorder.total = 300;
        recorder.rows = List.of();
        reader(recorder).page(SITE, 999, -1);
        assertEquals(JdbcAuditReader.MAX_PAGE, ((Number) recorder.lastParams().get(2)).intValue());
        assertEquals(100L, ((Number) recorder.lastParams().get(3)).longValue(), "300 - 200");

        Recorder tiny = new Recorder();
        tiny.total = 10;
        tiny.rows = List.of();
        reader(tiny).page(SITE, 0, -1);
        assertEquals(1, ((Number) tiny.lastParams().get(2)).intValue(), "a non-positive limit still asks for one row");
        assertEquals(9L, ((Number) tiny.lastParams().get(3)).longValue());
    }

    @Test void beforeBeyondTheTotalIsClampedToTheTotal() throws Exception {
        Recorder recorder = new Recorder();
        recorder.total = 3;
        recorder.rows = List.of(row("a", "{}", Instant.parse("2026-12-17T00:00:01Z")),
            row("b", "{}", Instant.parse("2026-12-17T00:00:02Z")));
        AuditReader.Page page = reader(recorder).page(SITE, 2, 99);
        assertEquals(2, ((Number) recorder.lastParams().get(2)).intValue());
        assertEquals(1L, ((Number) recorder.lastParams().get(3)).longValue());
        assertEquals(1, page.nextBefore());
        assertTrue(page.truncated());
    }

    @Test void rowsMapToEntriesAndKeepTheirSafeMetadata() throws Exception {
        Recorder recorder = new Recorder();
        recorder.total = 1;
        Map<String, Object> row = row("binding.activate",
            "{\"version\":\"7\",\"source\":\"operator\",\"status_to\":\"active\"}",
            Instant.parse("2026-12-17T06:00:00Z"));
        row.put("actor_id", ACTOR.toString());   // a driver that hands UUID columns back as text
        recorder.rows = List.of(row);

        AuditLog.Entry entry = reader(recorder).page(SITE, 50, -1).entries().get(0);
        assertEquals(ACTOR.toString(), entry.actorId());
        assertEquals(SITE.toString(), entry.siteId());
        assertEquals("binding.activate", entry.action());
        assertEquals("site", entry.subjectType());
        assertEquals(SITE.toString(), entry.subjectId());
        assertEquals("ok", entry.outcome());
        assertEquals("trace-binding.activate", entry.traceId());
        assertEquals(Instant.parse("2026-12-17T06:00:00Z"), entry.at());
        assertEquals("7", entry.safeMetadata().get("version"));
        assertEquals("operator", entry.safeMetadata().get("source"));
        assertEquals("active", entry.safeMetadata().get("status_to"));
        assertEquals(3, entry.safeMetadata().size());
    }

    @Test void rowsWithMissingNullableColumnsStillComeBack() throws Exception {
        Recorder recorder = new Recorder();
        recorder.total = 1;
        Map<String, Object> row = row("auth.login", "{}", null);
        row.put("actor_id", null);
        row.put("subject_type", null);
        row.put("subject_id", null);
        recorder.rows = List.of(row);

        AuditLog.Entry entry = reader(recorder).page(SITE, 50, -1).entries().get(0);
        assertNull(entry.actorId());
        assertNull(entry.subjectType());
        assertNull(entry.subjectId());
        assertNull(entry.at(), "a missing timestamp renders as absent, it does not become now()");
        assertNotNull(entry.safeMetadata());
    }

    @Test void metadataThisDialectDoesNotUnderstandIsDroppedNotTheEntry() throws Exception {
        for (String metadata : List.of(
                "{\"nested\":{\"a\":\"b\"}}", "[\"version\"]", "{\"version\":7}",
                "{\"admin\":\"true\"}", "not json", "{\"version\":\"7\",\"version\":\"8\"}")) {
            Recorder recorder = new Recorder();
            recorder.total = 1;
            Map<String, Object> row = row("binding.create", metadata, Instant.parse("2026-12-17T00:00:01Z"));
            recorder.rows = List.of(row);
            AuditLog.Entry entry = reader(recorder).page(SITE, 50, -1).entries().get(0);
            assertEquals("binding.create", entry.action(), "row must survive metadata it cannot render: " + metadata);
            assertTrue(entry.safeMetadata().isEmpty(), "unknown or non-string metadata is dropped: " + metadata);
        }
    }

    @Test void unparseableIdsRenderAsAbsentInsteadOfFailingThePage() throws Exception {
        Recorder recorder = new Recorder();
        recorder.total = 1;
        Map<String, Object> row = row("binding.create", "{}", Instant.parse("2026-12-17T00:00:01Z"));
        row.put("actor_id", "not-a-uuid");
        recorder.rows = List.of(row);
        AuditLog.Entry entry = reader(recorder).page(SITE, 50, -1).entries().get(0);
        assertNull(entry.actorId());
        assertEquals(SITE.toString(), entry.siteId(), "the site id is what keeps the row in scope");
    }

    @Test void storeFailurePropagatesSoTheRouteCannotShowAnEmptyPage() {
        Recorder recorder = new Recorder();
        recorder.failure = new SQLException("audit_events unreadable");
        Exception thrown = assertThrows(Exception.class, () -> reader(recorder).page(SITE, 50, -1));
        assertTrue(thrown instanceof SQLException, "the caller needs the failure, not an empty list: " + thrown);
    }

    @Test void nullSiteIsRejectedBeforeAnyQuery() {
        Recorder recorder = new Recorder();
        assertThrows(IllegalArgumentException.class, () -> reader(recorder).page(null, 50, -1));
        assertTrue(recorder.sql.isEmpty(), "no statement may run for a null scope: " + recorder.sql);
    }
}
