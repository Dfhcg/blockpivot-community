package com.blockpivot.platform.http;

import com.blockpivot.platform.orders.OrderService;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Rendering rules for the order listing.
 *
 * <p>Two properties are pinned here because both were easy to get wrong: a null providerRef must
 * serialise as JSON null rather than the string "null" (the page distinguishes them), and a foreign
 * site's orders must never be rendered even when they sit inside the requested slice.
 */
class OrderJsonTest {
    private static final UUID SITE_A = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID SITE_B = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final UUID ACCOUNT = UUID.fromString("33333333-3333-4333-8333-333333333333");
    private static final UUID TIER = UUID.fromString("44444444-4444-4444-8444-444444444444");

    private static OrderService.Order order(UUID site, long amount, String currency, String key) {
        return OrderService.create(UUID.randomUUID(), site, ACCOUNT, TIER, amount, currency, key, Instant.now());
    }

    @Test void rendersPaidOrderWithProviderReference() {
        OrderService.Order created = order(SITE_A, 4900, "CNY", "idem-1");
        OrderService.Order paid = OrderService.apply(created, OrderService.State.PAID, "pay-1", Instant.now());
        assertNotNull(paid);
        OrderJson.Page page = OrderJson.render(List.of(paid), SITE_A, 50, -1);
        assertEquals(1, page.included());
        assertTrue(page.json().contains("\"amountMinor\":4900"));
        assertTrue(page.json().contains("\"currency\":\"CNY\""));
        assertTrue(page.json().contains("\"state\":\"PAID\""));
        assertTrue(page.json().contains("\"providerRef\":\"pay-1\""));
        assertTrue(page.json().contains("\"mayCredit\":true"));
        assertTrue(page.json().contains("\"version\":2"));
    }

    @Test void nullProviderReferenceRendersAsJsonNull() {
        OrderJson.Page page = OrderJson.render(List.of(order(SITE_A, 1, "CNY", "idem-2")), SITE_A, 50, -1);
        assertTrue(page.json().contains("\"providerRef\":null"));
        assertFalse(page.json().contains("\"providerRef\":\"null\""));
    }

    @Test void foreignSiteOrdersAreNeverRendered() {
        List<OrderService.Order> orders = List.of(
            order(SITE_A, 1000, "CNY", "a"),
            order(SITE_B, 2000, "USD", "b"));
        OrderJson.Page page = OrderJson.render(orders, SITE_A, 50, -1);
        assertEquals(1, page.included());
        assertFalse(page.json().contains(SITE_B.toString()));
        assertTrue(page.json().contains("\"amountMinor\":1000"));
        assertFalse(page.json().contains("\"amountMinor\":2000"));
    }

    @Test void pagingFiltersBeforeSlicing() {
        // Interleave sites so a slice-then-filter implementation would produce a short page.
        List<OrderService.Order> orders = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            orders.add(order(SITE_A, 100 + i, "CNY", "a" + i));
            orders.add(order(SITE_B, 900 + i, "CNY", "b" + i));
        }
        OrderJson.Page first = OrderJson.render(orders, SITE_A, 4, -1);
        assertEquals(4, first.included(), "a page must be full when enough same-site orders exist");
        assertTrue(first.truncated());
        int next = Integer.parseInt(first.json().replaceAll(".*\"nextBefore\":(\\d+).*", "$1"));
        OrderJson.Page second = OrderJson.render(orders, SITE_A, 4, next);
        assertEquals(2, second.included());
        assertFalse(second.truncated());
    }

    @Test void limitIsClampedAndNullInputsAreEmpty() {
        List<OrderService.Order> orders = List.of(order(SITE_A, 1, "CNY", "x"));
        assertEquals(1, OrderJson.render(orders, SITE_A, 0, -1).included());
        assertEquals(1, OrderJson.render(orders, SITE_A, -3, -1).included());
        assertEquals(0, OrderJson.render(null, SITE_A, 10, -1).included());
        assertEquals(0, OrderJson.render(orders, null, 10, -1).included());
    }

    @Test void mayCreditMatchesPaidOnly() {
        OrderService.Order created = order(SITE_A, 1, "CNY", "c1");
        assertFalse(OrderService.mayCredit(created));
        OrderService.Order paid = OrderService.apply(created, OrderService.State.PAID, "ref", Instant.now());
        assertTrue(OrderService.mayCredit(paid));
        OrderService.Order refunded = OrderService.apply(paid, OrderService.State.REFUNDED, null, Instant.now());
        assertFalse(OrderService.mayCredit(refunded));
        // A refund must not erase the settled payment reference.
        assertEquals("ref", refunded.providerRef());
    }
}