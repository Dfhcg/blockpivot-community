package com.blockpivot.platform.audit;

import java.util.List;
import java.util.UUID;

/**
 * Read side of the persisted audit trail for one site.
 *
 * <p>Split out from {@link AuditLog} on purpose: the in-memory log is a bounded prototype whose
 * {@code snapshot()} can be filtered and paged in the HTTP layer, while a database cannot be asked for
 * "everything so far" without an unbounded read. The reader therefore owns the window selection
 * ({@code LIMIT}/{@code OFFSET}) and the caller owns the rendering.
 *
 * <p>Paging uses the same contract the HTTP layer already documents: {@code before} is a position in
 * the site's chronological (oldest-first) sequence, {@code -1} means "the newest page", and the page
 * returned holds at most {@code limit} entries ending at that position.
 */
public interface AuditReader {

    /**
     * Selects one page for {@code siteId}.
     *
     * @throws Exception when the store cannot be read; callers must answer 500, never an empty page -
     *                   an empty audit page and an unreachable audit table are different facts
     */
    Page page(UUID siteId, int limit, int before) throws Exception;

    /**
     * @param entries    oldest first, at most {@code limit}, all belonging to the requested site
     * @param nextBefore position to pass as {@code before} for the next (older) page; 0 when none
     * @param truncated  true when older entries exist before this window
     */
    record Page(List<AuditLog.Entry> entries, int nextBefore, boolean truncated) {
        public Page {
            entries = entries == null ? List.of() : List.copyOf(entries);
        }
    }
}
