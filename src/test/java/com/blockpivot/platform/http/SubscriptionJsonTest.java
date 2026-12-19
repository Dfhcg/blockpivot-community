package com.blockpivot.platform.http;

import com.blockpivot.platform.subscriptions.SubscriptionStateMachine;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Rendering rules for the subscription endpoint.
 *
 * <p>Two defects are pinned here. First, {@code SubscriptionStateMachine.capabilities} returns an
 * immutable {@code Set.of(...)} whose iteration order is randomised per JVM run, so rendering it
 * directly made the response bytes - and therefore the response signature - differ between runs for
 * an unchanged subscription. Second, the state machine's {@code Subscription} carries no site id, so
 * an earlier signature that took a bare list plus a siteId rendered every row under that site.
 */
class SubscriptionJsonTest {
    private static final UUID SITE_A = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID SITE_B = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final Instant T0 = Instant.parse("2030-01-01T00:00:00Z");

    private static SubscriptionStateMachine.Subscription active() {
        return new SubscriptionStateMachine.Subscription(UUID.randomUUID(),
            SubscriptionStateMachine.State.ACTIVE,
            T0.plusSeconds(7200), T0.plusSeconds(10800), T0.plusSeconds(2592000), 1);
    }

    @Test void capabilityListIsSortedSoResponseBytesAreStable() {
        SubscriptionStateMachine.Subscription s = active();
        String first = SubscriptionJson.renderOne(SITE_A, s, T0);
        String second = SubscriptionJson.renderOne(SITE_A, s, T0);
        assertEquals(first, second, "identical state must render identical bytes");

        int start = first.indexOf("\"capabilities\":[");
        assertTrue(start > 0);
        List<String> names = new ArrayList<>();
        var matcher = java.util.regex.Pattern.compile("\"([A-Z_]+)\"").matcher(first.substring(start));
        while (matcher.find()) names.add(matcher.group(1));
        List<String> sorted = new ArrayList<>(names);
        java.util.Collections.sort(sorted);
        assertEquals(sorted, names, "capability list must be sorted");
        assertEquals(SubscriptionStateMachine.capabilities(SubscriptionStateMachine.State.ACTIVE).size(), names.size());
    }

    @Test void effectiveStateOverridesStoredStateWhenTimeHasPassed() {
        SubscriptionStateMachine.Subscription s = active();
        String atStart = SubscriptionJson.renderOne(SITE_A, s, T0);
        assertTrue(atStart.contains("\"state\":\"ACTIVE\""));
        assertTrue(atStart.contains("\"storedState\":\"ACTIVE\""));
        assertTrue(atStart.contains("CREATE_INSTANCE"));

        // Past expiresAt but inside graceUntil.
        String inGrace = SubscriptionJson.renderOne(SITE_A, s, T0.plusSeconds(8000));
        assertTrue(inGrace.contains("\"state\":\"GRACE\""));
        assertTrue(inGrace.contains("\"storedState\":\"ACTIVE\""), "the row still says ACTIVE");
        assertFalse(inGrace.contains("CREATE_INSTANCE"), "GRACE must not grant CREATE_INSTANCE");

        // Past graceUntil: READ_ONLY.
        String readOnly = SubscriptionJson.renderOne(SITE_A, s, T0.plusSeconds(11000));
        assertTrue(readOnly.contains("\"state\":\"READ_ONLY\""));
        assertFalse(readOnly.contains("WRITE_COMMANDS"));
    }

    @Test void expireKeepsOriginalExpiryAndOnlyAppliesAfterIt() {
        SubscriptionStateMachine.Subscription s = active();
        // Before expiry the event is meaningless and must be refused.
        assertNull(SubscriptionStateMachine.apply(s, SubscriptionStateMachine.Event.EXPIRE, T0, null, T0.plusSeconds(9000), null));
        var expired = SubscriptionStateMachine.apply(s, SubscriptionStateMachine.Event.EXPIRE, T0.plusSeconds(7300), null, T0.plusSeconds(9000), null);
        assertNotNull(expired);
        assertEquals(SubscriptionStateMachine.State.GRACE, expired.state());
        assertEquals(s.expiresAt(), expired.expiresAt(), "the paid-for period must stay on record");
        assertEquals(s.version() + 1, expired.version());
    }

    @Test void foreignSiteRowsAreNeverRendered() {
        var rowA = new SubscriptionJson.Row(SITE_A, active());
        var rowB = new SubscriptionJson.Row(SITE_B, active());
        SubscriptionJson.Page page = SubscriptionJson.render(List.of(rowA, rowB), SITE_A, T0, 10, -1);
        assertEquals(1, page.included());
        assertFalse(page.json().contains(SITE_B.toString()));
        assertTrue(page.json().contains(SITE_A.toString()));
    }

    @Test void pagingFiltersBeforeSlicing() {
        List<SubscriptionJson.Row> rows = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            rows.add(new SubscriptionJson.Row(SITE_A, active()));
            rows.add(new SubscriptionJson.Row(SITE_B, active()));
        }
        SubscriptionJson.Page first = SubscriptionJson.render(rows, SITE_A, T0, 4, -1);
        assertEquals(4, first.included(), "a page must be full when enough same-site rows exist");
        assertTrue(first.truncated());
        SubscriptionJson.Page second = SubscriptionJson.render(rows, SITE_A, T0, 4, first.nextBefore());
        assertEquals(2, second.included());
        assertFalse(second.truncated());
    }

    @Test void nullInputsAndRowsAreHandled() {
        assertTrue(SubscriptionJson.renderOne(SITE_A, null, T0).equals("null"));
        assertEquals(0, SubscriptionJson.render(null, SITE_A, T0, 10, -1).included());
        assertEquals(0, SubscriptionJson.render(List.of(new SubscriptionJson.Row(SITE_A, active())), null, T0, 10, -1).included());
        assertEquals(1, SubscriptionJson.render(java.util.Arrays.asList(null, new SubscriptionJson.Row(SITE_A, active())), SITE_A, T0, 10, -1).included());
        assertEquals(1, SubscriptionJson.render(List.of(new SubscriptionJson.Row(SITE_A, active())), SITE_A, T0, 0, -1).included());
    }
}