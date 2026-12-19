package com.blockpivot.platform.http;

import com.blockpivot.platform.audit.AuditLog;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Serialises audit entries for the read-only audit page.
 *
 * <p>Two properties matter more than completeness here:
 *
 * <ul>
 *   <li><b>Site scoping.</b> {@link #render} refuses entries whose siteId differs from the requested
 *       site. A query for one site must never leak another site's activity, so filtering happens at
 *       serialisation time as well as at selection time. A mismatch is dropped rather than rendered.
 *   <li><b>Escaping.</b> Every string is escaped through {@link #escape}, which emits {@code \}{@code u00XX}
 *       for control characters and rejects lone surrogates. Audit metadata is attacker-influenced
 *       (it echoes request ids and reasons), so it must never reach the page as raw JSON.
 * </ul>
 */
public final class AuditJson {
    /** Hard cap so a large audit log cannot produce an unbounded response body. */
    public static final int MAX_ENTRIES = 200;
    private static final int MAX_STRING = 512;

    private AuditJson() { }

    /** Result of a query: rendered JSON plus the count actually included. */
    public record Page(String json, int included, boolean truncated) { }

    /**
     * Selects entries for one site, newest last, at most {@link #MAX_ENTRIES}.
     *
     * @param entries source entries, already in recording order
     * @param siteId  the site the caller is authorized for; entries for other sites are excluded
     * @param limit   requested page size; clamped to 1..{@link #MAX_ENTRIES}
     * @param before  optional exclusive upper bound on sequence position
     */
    public static Page render(List<AuditLog.Entry> entries, UUID siteId, int limit, int before) {
        if (entries == null || siteId == null) return new Page(emptyJson(), 0, false);
        int effectiveLimit = limit < 1 ? 1 : Math.min(limit, MAX_ENTRIES);

        // Filter to this site FIRST, then page. Slicing the raw list before filtering made a page
        // silently short whenever other sites' entries sat inside the slice, and made nextBefore
        // point into the unfiltered list so callers could skip or repeat entries.
        String site = siteId.toString();
        List<Integer> visible = new ArrayList<>(entries.size());
        for (int i = 0; i < entries.size(); i++) {
            AuditLog.Entry entry = entries.get(i);
            if (entry.siteId() == null || !site.equalsIgnoreCase(entry.siteId())) continue;
            visible.add(i);
        }
        int end = before < 0 || before > entries.size() ? visible.size() : Math.min(before, visible.size());
        int start = Math.max(0, end - effectiveLimit);
        // The window is cut here and rendered by renderWindow below, which the database-backed reader
        // also uses. Keeping one renderer means the page shape cannot drift between the two sources.
        List<AuditLog.Entry> window = new ArrayList<>(Math.max(0, end - start));
        for (int i = start; i < end; i++) window.add(entries.get(visible.get(i)));
        return renderWindow(window, siteId, start > 0 ? start : 0, start > 0);
    }

    /**
     * Renders a window that was already chosen for one site: entries oldest first, at most one page.
     *
     * <p>Site scoping is re-applied here even though both callers (the in-memory filter above and the
     * SQL {@code WHERE site_id = ?} of {@code JdbcAuditReader}) already scope the data. A rendering step
     * that trusts its input to be correctly scoped is one refactor away from leaking another tenant's
     * rows; dropping a mismatching entry costs nothing.
     *
     * @param nextBefore position the next older page should pass as {@code before}, or 0
     * @param truncated  whether older entries exist before this window (decided by the source, which
     *                   knows the total; the renderer cannot infer it from a page alone)
     */
    public static Page renderWindow(List<AuditLog.Entry> window, UUID siteId, int nextBefore, boolean truncated) {
        if (window == null || siteId == null) return new Page(emptyJson(), 0, false);
        String site = siteId.toString();
        StringBuilder body = new StringBuilder(256);
        body.append("{\"data\":{\"entries\":[");
        int included = 0;
        for (AuditLog.Entry entry : window) {
            if (entry == null || entry.siteId() == null || !site.equalsIgnoreCase(entry.siteId())) continue;
            if (included > 0) body.append(',');
            appendEntry(body, entry);
            included++;
        }
        // nextBefore is a position in the FILTERED sequence so the next page continues exactly where
        // this one stopped, with no gap and no overlap.
        body.append("],\"included\":").append(included)
            .append(",\"truncated\":").append(truncated)
            .append(",\"nextBefore\":").append(Math.max(0, nextBefore))
            .append("}}");
        return new Page(body.toString(), included, truncated);
    }

    private static void appendEntry(StringBuilder out, AuditLog.Entry entry) {
        out.append("{\"actorId\":").append(quote(entry.actorId()))
           .append(",\"action\":").append(quote(entry.action()))
           .append(",\"subjectType\":").append(quote(entry.subjectType()))
           .append(",\"subjectId\":").append(quote(entry.subjectId()))
           .append(",\"outcome\":").append(quote(entry.outcome()))
           .append(",\"traceId\":").append(quote(entry.traceId()))
           .append(",\"at\":").append(quote(entry.at() == null ? null : entry.at().toString()))
           .append(",\"metadata\":{");
        Map<String, String> metadata = entry.safeMetadata();
        if (metadata != null) {
            boolean first = true;
            for (Map.Entry<String, String> pair : metadata.entrySet()) {
                if (!first) out.append(',');
                first = false;
                out.append(quote(pair.getKey())).append(':').append(quote(pair.getValue()));
            }
        }
        out.append("}}");
    }

    /** JSON string literal, or {@code null}. Rejects lone surrogates instead of emitting invalid UTF-8. */
    static String quote(String value) {
        if (value == null) return "null";
        String bounded = value.length() > MAX_STRING ? value.substring(0, MAX_STRING) : value;
        StringBuilder out = new StringBuilder(bounded.length() + 2);
        out.append('"');
        for (int i = 0; i < bounded.length(); i++) {
            char ch = bounded.charAt(i);
            switch (ch) {
                case '"': out.append("\\\""); break;
                case '\\': out.append("\\\\"); break;
                case '\n': out.append("\\n"); break;
                case '\r': out.append("\\r"); break;
                case '\t': out.append("\\t"); break;
                default:
                    if (ch < 0x20 || ch == 0x7f) {
                        out.append(String.format("\\u%04x", (int) ch));
                    } else if (Character.isHighSurrogate(ch)) {
                        // A high surrogate must be followed by a low surrogate to form valid UTF-8.
                        if (i + 1 < bounded.length() && Character.isLowSurrogate(bounded.charAt(i + 1))) {
                            out.append(ch).append(bounded.charAt(++i));
                        } else {
                            out.append("\\ufffd");
                        }
                    } else if (Character.isLowSurrogate(ch)) {
                        // Unpaired low surrogate: replace rather than emit invalid UTF-8.
                        out.append("\\ufffd");
                    } else {
                        out.append(ch);
                    }
            }
        }
        return out.append('"').toString();
    }

    /** Stable empty page, used when the caller is not authorized for any site. */
    public static String emptyJson() {
        return "{\"data\":{\"entries\":[],\"included\":0,\"truncated\":false,\"nextBefore\":0}}";
    }

    /** Parses a query parameter as a bounded non-negative integer, or returns the fallback. */
    public static int parseBounded(String raw, int fallback, int max) {
        if (raw == null || raw.isEmpty() || raw.length() > 9) return fallback;
        for (int i = 0; i < raw.length(); i++) if (!Character.isDigit(raw.charAt(i))) return fallback;
        try {
            int parsed = Integer.parseInt(raw);
            return parsed < 0 ? fallback : Math.min(parsed, max);
        } catch (NumberFormatException overflow) {
            return fallback;
        }
    }

    /** Marker kept for callers that need a timestamp-free constant. */
    public static Instant epoch() { return Instant.EPOCH; }
}