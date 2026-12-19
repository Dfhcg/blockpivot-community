package com.blockpivot.platform.http;

import com.blockpivot.platform.sites.SiteBinding;
import java.util.List;
import java.util.UUID;

/**
 * Serialises site bindings for the management UI.
 *
 * <p>Two invariants matter here. First, the fingerprint is only ever emitted as a hex digest - the
 * record has no field that could hold raw hardware material. Second, {@code allowedTransitions} is
 * emitted so the UI can disable impossible actions instead of letting an operator submit a move the
 * server will reject; the server still validates independently.
 */
public final class SiteJson {
    /** Hard cap mirroring the other list endpoints. */
    public static final int MAX_BINDINGS = 200;

    private SiteJson() { }

    /** Rendered page plus the paging state callers need to decide whether to keep going. */
    public record Page(String json, int included, boolean truncated, int nextBefore) { }

    public static String renderOne(SiteBinding binding) {
        if (binding == null) return "null";
        // accountId and boundAt are null for a binding that has been created but not yet claimed; they
        // render as JSON null rather than throwing, because the pending row is the one an operator needs
        // in order to activate it.
        StringBuilder out = new StringBuilder(320);
        out.append("{\"siteId\":").append(AuditJson.quote(binding.siteId().toString()))
           .append(",\"accountId\":").append(AuditJson.quote(
               binding.accountId() == null ? null : binding.accountId().toString()))
           .append(",\"keyId\":").append(AuditJson.quote(binding.keyId()))
           .append(",\"status\":").append(AuditJson.quote(binding.status()))
           .append(",\"authorising\":").append(binding.authorising())
           .append(",\"fingerprintDigest\":").append(AuditJson.quote(binding.fingerprintDigestHex()))
           .append(",\"lastSeenAt\":").append(AuditJson.quote(binding.lastSeenAt() == null ? null : binding.lastSeenAt().toString()))
           .append(",\"graceDays\":").append(binding.graceDays())
           .append(",\"version\":").append(binding.version())
           .append(",\"boundAt\":").append(AuditJson.quote(binding.boundAt() == null ? null : binding.boundAt().toString()))
           .append(",\"allowedTransitions\":[");
        // Sorted so the bytes are stable across JVM runs; SiteBinding.allowedTransitions returns a
        // Set.of(...), whose iteration order is randomised per process.
        java.util.List<String> transitions = new java.util.ArrayList<>(binding.allowedTransitions());
        java.util.Collections.sort(transitions);
        for (int i = 0; i < transitions.size(); i++) {
            if (i > 0) out.append(',');
            out.append(AuditJson.quote(transitions.get(i)));
        }
        return out.append("]}").toString();
    }

    /**
     * Renders a bounded list, filtering to the requested site before slicing.
     *
     * <p>{@code siteId == null} means "all sites" and is only for platform administrators; the caller
     * must have checked that. Filtering first keeps page sizes honest and prevents a cursor from
     * skipping or repeating rows.
     */
    public static Page render(List<SiteBinding> bindings, UUID siteId, int limit, int before) {
        if (bindings == null) return new Page(emptyJson(), 0, false, 0);
        int effectiveLimit = limit < 1 ? 1 : Math.min(limit, MAX_BINDINGS);

        String site = siteId == null ? null : siteId.toString();
        List<Integer> visible = new java.util.ArrayList<>(bindings.size());
        for (int i = 0; i < bindings.size(); i++) {
            SiteBinding binding = bindings.get(i);
            if (binding == null) continue;
            if (site != null && !site.equals(binding.siteId().toString())) continue;
            visible.add(i);
        }
        int end = before < 0 || before > visible.size() ? visible.size() : Math.min(before, visible.size());
        int start = Math.max(0, end - effectiveLimit);

        StringBuilder body = new StringBuilder(320);
        body.append("{\"data\":{\"bindings\":[");
        int included = 0;
        for (int i = start; i < end; i++) {
            if (included > 0) body.append(',');
            body.append(renderOne(bindings.get(visible.get(i))));
            included++;
        }
        body.append("],\"included\":").append(included)
            .append(",\"truncated\":").append(start > 0)
            .append(",\"nextBefore\":").append(start > 0 ? start : 0)
            .append("}}");
        return new Page(body.toString(), included, start > 0, start > 0 ? start : 0);
    }

    /**
     * Renders just the {@code data} payload so callers can wrap it with their own traceId envelope.
     *
     * <p>Built by unwrapping {@link #render} with an explicit prefix/suffix check rather than by
     * offset arithmetic. The first attempt used an {@code indexOf} guard and emitted
     * {@code {"data"::{...}} - not valid JSON - which the endpoint probe caught.
     */
    public static String renderData(List<SiteBinding> bindings, UUID siteId, int limit, int before) {
        String page = render(bindings, siteId, limit, before).json();
        String prefix = "{\"data\":";
        if (!page.startsWith(prefix) || !page.endsWith("}}")) return emptyDataJson();
        return page.substring(prefix.length(), page.length() - 1);
    }

    public static String emptyDataJson() {
        return "{\"bindings\":[],\"included\":0,\"truncated\":false,\"nextBefore\":0}";
    }

    public static String emptyJson() {
        return "{\"data\":{\"bindings\":[],\"included\":0,\"truncated\":false,\"nextBefore\":0}}";
    }
}