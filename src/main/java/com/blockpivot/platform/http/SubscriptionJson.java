package com.blockpivot.platform.http;

import com.blockpivot.platform.subscriptions.SubscriptionProjection;
import com.blockpivot.platform.subscriptions.SubscriptionStateMachine;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Serialises subscription projections for the read-only subscription page.
 *
 * <p>The capability list is never taken from the caller. It is recomputed through
 * {@link SubscriptionStateMachine#capabilities} for the state observed at render time, so a stored
 * projection whose window has since closed cannot present stale capabilities. Escaping goes through
 * {@link AuditJson#quote} to keep one encoder in this package.
 */
public final class SubscriptionJson {
    /** Hard cap so one query cannot produce an unbounded body. */
    public static final int MAX_SUBSCRIPTIONS = 200;

    private SubscriptionJson() { }

    /** Rendered page plus the paging state callers need to decide whether to keep going. */
    public record Page(String json, int included, boolean truncated, int nextBefore) { }

    /**
     * Renders one projection.
     *
     * <p>{@code state} is the effective state at {@code now}, not the stored state: a subscription
     * whose grace window has elapsed reports READ_ONLY even if the row still says GRACE.
     */
    public static String renderOne(UUID siteId, SubscriptionStateMachine.Subscription subscription, Instant now) {
        if (siteId == null || subscription == null || now == null) return "null";
        SubscriptionStateMachine.State effective = SubscriptionStateMachine.effectiveState(subscription, now);
        // SubscriptionStateMachine.capabilities returns an immutable Set.of(...), whose iteration
        // order is randomised per JVM run. Iterating it directly produced a different capability
        // order on every start, which made the response bytes - and therefore the response
        // signature and any ETag-style comparison - unstable for an unchanged subscription. Sort
        // by name so identical state always yields identical output.
        java.util.List<String> capabilities = new java.util.ArrayList<>();
        for (SubscriptionStateMachine.Capability capability : SubscriptionStateMachine.capabilities(effective)) {
            capabilities.add(capability.name());
        }
        java.util.Collections.sort(capabilities);
        StringBuilder out = new StringBuilder(256);
        out.append("{\"siteId\":").append(AuditJson.quote(siteId.toString()))
           .append(",\"state\":").append(AuditJson.quote(effective.name()))
           .append(",\"storedState\":").append(AuditJson.quote(subscription.state().name()))
           .append(",\"version\":").append(subscription.version())
           .append(",\"expiresAt\":").append(AuditJson.quote(subscription.expiresAt().toString()))
           .append(",\"graceUntil\":").append(AuditJson.quote(subscription.graceUntil() == null ? null : subscription.graceUntil().toString()))
           .append(",\"readOnlyUntil\":").append(AuditJson.quote(subscription.readOnlyUntil() == null ? null : subscription.readOnlyUntil().toString()))
           .append(",\"computedAt\":").append(AuditJson.quote(now.toString()))
           .append(",\"capabilities\":[");
        boolean first = true;
        for (String capability : capabilities) {
            if (!first) out.append(',');
            first = false;
            out.append(AuditJson.quote(capability));
        }
        return out.append("]}").toString();
    }

    /**
     * One row as stored: the site a subscription belongs to plus the subscription itself.
     *
     * <p>{@link SubscriptionStateMachine.Subscription} carries no site id, so scoping cannot be done
     * from the subscription alone. Passing the pair makes the association explicit and keeps the
     * filter honest; an earlier signature took a bare list plus a siteId and silently rendered every
     * row under that site, which would have leaked other sites' subscriptions.
     */
    public record Row(UUID siteId, SubscriptionStateMachine.Subscription subscription) { }

    /**
     * Renders a bounded list, filtering to the requested site before slicing.
     *
     * <p>Filtering first matters for the same reason it did on the audit page: slicing an unfiltered
     * list yields short pages and a cursor that skips or repeats rows.
     */
    public static Page render(List<Row> rows, UUID siteId, Instant now, int limit, int before) {
        if (rows == null || siteId == null || now == null) return new Page(emptyJson(), 0, false, 0);
        int effectiveLimit = limit < 1 ? 1 : Math.min(limit, MAX_SUBSCRIPTIONS);

        String site = siteId.toString();
        List<Integer> visible = new java.util.ArrayList<>(rows.size());
        for (int i = 0; i < rows.size(); i++) {
            Row row = rows.get(i);
            if (row == null || row.siteId() == null || row.subscription() == null) continue;
            if (!site.equals(row.siteId().toString())) continue;
            visible.add(i);
        }
        int end = before < 0 || before > visible.size() ? visible.size() : Math.min(before, visible.size());
        int start = Math.max(0, end - effectiveLimit);

        StringBuilder body = new StringBuilder(256);
        body.append("{\"data\":{\"subscriptions\":[");
        int included = 0;
        for (int i = start; i < end; i++) {
            Row row = rows.get(visible.get(i));
            if (included > 0) body.append(',');
            body.append(renderOne(siteId, row.subscription(), now));
            included++;
        }
        body.append("],\"included\":").append(included)
            .append(",\"truncated\":").append(start > 0)
            .append(",\"nextBefore\":").append(start > 0 ? start : 0)
            .append("}}");
        return new Page(body.toString(), included, start > 0, start > 0 ? start : 0);
    }

    /**
     * Projects a subscription through {@link SubscriptionProjection} for callers that need the
     * signed-cache shape rather than the page shape.
     */
    public static SubscriptionProjection.Projection project(UUID siteId,
                                                            SubscriptionStateMachine.Subscription subscription,
                                                            Instant now, int maxValiditySeconds) {
        return SubscriptionProjection.project(siteId, subscription, now, maxValiditySeconds);
    }

    public static String emptyJson() {
        return "{\"data\":{\"subscriptions\":[],\"included\":0,\"truncated\":false,\"nextBefore\":0}}";
    }
}