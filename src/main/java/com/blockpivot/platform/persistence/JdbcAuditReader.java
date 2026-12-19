package com.blockpivot.platform.persistence;

import com.blockpivot.platform.audit.AuditLog;
import com.blockpivot.platform.audit.AuditReader;
import com.blockpivot.platform.json.FlatJson;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;

/**
 * Reads persisted {@code audit_events} rows for one site.
 *
 * <p>Two statements per page, deliberately. The count decides where the {@code before} position lands
 * and whether anything older exists; deriving that from a single {@code LIMIT} query would make a full
 * page indistinguishable from the last page. Both statements carry the same {@code site_id = ?} scope,
 * so the read cannot widen to another tenant even if the window arithmetic were wrong.
 *
 * <p>Ordering is {@code created_at, id}. {@code id} is a random UUID, so rows written in the same
 * microsecond have no natural order; including it makes a page boundary repeatable for one database
 * state instead of leaving ties to the planner. The index {@code audit_events_site_created_idx}
 * covers the leading columns, so this is the order the table is already organised for.
 */
public final class JdbcAuditReader implements AuditReader {

    /**
     * Mirrors {@code AuditJson.MAX_ENTRIES}. The HTTP layer clamps before calling; this is the second
     * line, because a reader that returns an unbounded list would be the more dangerous default.
     */
    public static final int MAX_PAGE = 200;

    static final String COUNT_SQL =
        "SELECT count(*) AS total FROM audit_events WHERE site_id = ?";
    static final String PAGE_SQL =
        "SELECT actor_id, site_id, action, subject_type, subject_id, outcome, trace_id,"
        + " safe_metadata, created_at FROM audit_events WHERE site_id = ?"
        + " ORDER BY created_at ASC, id ASC LIMIT ? OFFSET ?";

    /** The seven keys {@link AuditLog} permits; anything else in a stored object is not rendered. */
    private static final Set<String> ALLOWED_METADATA = Set.of(
        "version", "reason_code", "request_id", "source", "count", "status_from", "status_to");

    private final DataSource dataSource;

    public JdbcAuditReader(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource);
    }

    @Override
    public Page page(UUID siteId, int limit, int before) throws Exception {
        if (siteId == null) throw new IllegalArgumentException("siteId");
        int effectiveLimit = limit < 1 ? 1 : Math.min(limit, MAX_PAGE);
        long total;
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(COUNT_SQL)) {
            statement.setObject(1, siteId);
            try (ResultSet rows = statement.executeQuery()) {
                total = rows.next() ? rows.getLong("total") : 0L;
            }
        }
        if (total <= 0) return new Page(List.of(), 0, false);
        // before is a position in the site's chronological sequence; -1 means "newest page".
        long end = before < 0 ? total : Math.min((long) before, total);
        long start = Math.max(0L, end - effectiveLimit);
        int fetch = (int) Math.max(0L, end - start);
        List<AuditLog.Entry> entries = new ArrayList<>(fetch);
        if (fetch > 0) {
            try (Connection connection = dataSource.getConnection();
                 PreparedStatement statement = connection.prepareStatement(PAGE_SQL)) {
                statement.setObject(1, siteId);
                statement.setInt(2, fetch);
                statement.setLong(3, start);
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) entries.add(entry(rows));
                }
            }
        }
        int nextBefore = start > 0 ? (int) Math.min(start, Integer.MAX_VALUE) : 0;
        return new Page(entries, nextBefore, start > 0);
    }

    private static AuditLog.Entry entry(ResultSet rows) throws SQLException {
        String actor = id(rows.getObject("actor_id"));
        String site = id(rows.getObject("site_id"));
        Timestamp createdAt = rows.getTimestamp("created_at");
        return new AuditLog.Entry(
            actor, site,
            rows.getString("action"),
            rows.getString("subject_type"),
            rows.getString("subject_id"),
            rows.getString("outcome"),
            rows.getString("trace_id"),
            metadata(rows.getString("safe_metadata")),
            createdAt == null ? null : createdAt.toInstant());
    }

    /**
     * PostgreSQL returns a UUID column as {@link UUID}; a fake or a custom driver may hand back text.
     * An unparseable id is rendered as absent rather than failing the page: the row is the evidence,
     * and an operator losing the whole page over one column type would be worse than seeing a gap.
     */
    private static String id(Object value) {
        if (value instanceof UUID uuid) return uuid.toString();
        if (value instanceof String text && !text.isBlank()) {
            try {
                return UUID.fromString(text.trim()).toString();
            } catch (IllegalArgumentException malformed) {
                return null;
            }
        }
        return null;
    }

    /**
     * Parses the stored {@code safe_metadata} object into the renderable map.
     *
     * <p>The writer only ever stores a flat object of string values, so anything else means the row was
     * produced by other means. In that case the metadata is dropped but the entry is still returned and
     * still visible - silently hiding an audit row because of its decoration would defeat the point of
     * having an audit trail.
     */
    static Map<String, String> metadata(String json) {
        if (json == null || json.isBlank()) return Map.of();
        Map<String, Object> parsed = FlatJson.parseText(json.trim(), ALLOWED_METADATA);
        if (parsed == null) return Map.of();
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> member : parsed.entrySet()) {
            if (!(member.getValue() instanceof String text)) return Map.of();
            out.put(member.getKey(), text);
        }
        return out;
    }
}
