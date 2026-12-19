package com.blockpivot.platform.http;

import com.blockpivot.platform.orders.OrderService;
import java.util.List;
import java.util.UUID;

/**
 * Serialises orders for the read-only order page.
 *
 * <p>Escaping is delegated to {@link AuditJson#quote} so there is exactly one JSON string encoder in
 * this package; two independent escapers would drift. Order fields are all server-generated or
 * validated by the {@link OrderService.Order} record constructor, but they are escaped anyway
 * because the page renders them and a future field could carry provider text.
 */
public final class OrderJson {
    /** Hard cap so one query cannot produce an unbounded body. */
    public static final int MAX_ORDERS = 200;

    private OrderJson() { }

    /** Rendered page plus the paging state callers need to decide whether to keep going. */
    public record Page(String json, int included, boolean truncated, int nextBefore) { }

    /**
     * Selects orders for one site, newest last.
     *
     * <p>Filtering by site happens before slicing, for the same reason the audit page needed it:
     * slicing first yields short pages and a cursor that points into an unfiltered list.
     *
     * @param orders all orders visible to the store
     * @param siteId the caller's authorized site; foreign orders are never rendered
     * @param limit  requested page size, clamped to 1..{@link #MAX_ORDERS}
     * @param before exclusive upper bound in the filtered sequence; negative means "from the end"
     */
    public static Page render(List<OrderService.Order> orders, UUID siteId, int limit, int before) {
        if (orders == null || siteId == null) return new Page(emptyJson(), 0, false, 0);
        int effectiveLimit = limit < 1 ? 1 : Math.min(limit, MAX_ORDERS);

        String site = siteId.toString();
        List<Integer> visible = new java.util.ArrayList<>(orders.size());
        for (int i = 0; i < orders.size(); i++) {
            OrderService.Order order = orders.get(i);
            if (order.siteId() == null || !site.equals(order.siteId().toString())) continue;
            visible.add(i);
        }
        int end = before < 0 || before > visible.size() ? visible.size() : Math.min(before, visible.size());
        int start = Math.max(0, end - effectiveLimit);

        StringBuilder body = new StringBuilder(256);
        body.append("{\"data\":{\"orders\":[");
        int included = 0;
        for (int i = start; i < end; i++) {
            if (included > 0) body.append(',');
            appendOrder(body, orders.get(visible.get(i)));
            included++;
        }
        body.append("],\"included\":").append(included)
            .append(",\"truncated\":").append(start > 0)
            .append(",\"nextBefore\":").append(start > 0 ? start : 0)
            .append("}}");
        return new Page(body.toString(), included, start > 0, start > 0 ? start : 0);
    }

    private static void appendOrder(StringBuilder out, OrderService.Order order) {
        out.append("{\"id\":").append(AuditJson.quote(order.id().toString()))
           .append(",\"accountId\":").append(AuditJson.quote(order.accountId().toString()))
           .append(",\"tierId\":").append(AuditJson.quote(order.tierId().toString()))
           .append(",\"amountMinor\":").append(order.amountMinor())
           .append(",\"currency\":").append(AuditJson.quote(order.currency()))
           .append(",\"state\":").append(AuditJson.quote(order.state().name()))
           .append(",\"providerCode\":").append(AuditJson.quote(order.providerCode()))
           // providerRef is null for orders that never reached PAID; emit null, not "null".
           .append(",\"providerRef\":").append(AuditJson.quote(order.providerRef()))
           .append(",\"version\":").append(order.version())
           .append(",\"mayCredit\":").append(OrderService.mayCredit(order))
           .append('}');
    }

    public static String emptyJson() {
        return "{\"data\":{\"orders\":[],\"included\":0,\"truncated\":false,\"nextBefore\":0}}";
    }
}