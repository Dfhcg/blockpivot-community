package com.blockpivot.platform.subscriptions;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Projection determinism and windowing.
 *
 * <p>The defect pinned here: {@code Projection}'s compact constructor called {@code Set.copyOf},
 * which randomises iteration order between JVM runs. The projection is precisely the object a site
 * caches and compares against its previous copy, so an unchanged subscription produced different
 * capability orderings on every platform restart and the cache could never register a match.
 */
class SubscriptionProjectionTest {
    private static final UUID SITE = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final Instant T0 = Instant.parse("2030-01-01T00:00:00Z");

    private static SubscriptionStateMachine.Subscription active() {
        return new SubscriptionStateMachine.Subscription(UUID.randomUUID(),
            SubscriptionStateMachine.State.ACTIVE,
            T0.plusSeconds(7200), T0.plusSeconds(10800), T0.plusSeconds(2592000), 1);
    }

    @Test void capabilityOrderIsCanonicalForAnyInputOrder() {
        // Repeat-construction inside one JVM cannot detect a randomised iteration order, so feed
        // several permutations of the same set and require identical output.
        List<String> pool = List.of("VIEW_DATA", "CREATE_INSTANCE", "PURCHASE", "WRITE_COMMANDS");
        List<List<String>> permutations = List.of(
            List.of(pool.get(0), pool.get(1), pool.get(2), pool.get(3)),
            List.of(pool.get(3), pool.get(2), pool.get(1), pool.get(0)),
            List.of(pool.get(1), pool.get(3), pool.get(0), pool.get(2)));
        for (List<String> permutation : permutations) {
            var projection = new SubscriptionProjection.Projection(SITE, SubscriptionStateMachine.State.ACTIVE,
                1, T0, T0.plusSeconds(300), new java.util.LinkedHashSet<>(permutation));
            assertEquals(List.of("CREATE_INSTANCE", "PURCHASE", "VIEW_DATA", "WRITE_COMMANDS"),
                new ArrayList<>(projection.capabilities()), "input order " + permutation);
        }
    }

    @Test void projectionMatchesStateMachineCapabilities() {
        var projection = SubscriptionProjection.project(SITE, active(), T0, 300);
        var expected = new ArrayList<String>();
        for (SubscriptionStateMachine.Capability capability : SubscriptionStateMachine.capabilities(SubscriptionStateMachine.State.ACTIVE)) {
            expected.add(capability.name());
        }
        java.util.Collections.sort(expected);
        assertEquals(expected, new ArrayList<>(projection.capabilities()));
        assertEquals(SubscriptionStateMachine.State.ACTIVE, projection.state());
        assertEquals(SITE, projection.siteId());
    }

    @Test void windowIsBoundedByNextTransition() {
        var subscription = active();
        // expiresAt is T0+7200, well inside a 3600s window from T0, so the window is not shortened.
        var atStart = SubscriptionProjection.project(SITE, subscription, T0, 3600);
        assertEquals(T0.plusSeconds(3600), atStart.validUntil());

        // Asking 3600s before expiry would cross into GRACE, so the window must stop at expiresAt.
        Instant justBefore = subscription.expiresAt().minusSeconds(600);
        var nearExpiry = SubscriptionProjection.project(SITE, subscription, justBefore, 3600);
        assertEquals(subscription.expiresAt(), nearExpiry.validUntil());
    }

    @Test void invalidWindowsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> SubscriptionProjection.project(SITE, active(), T0, 0));
        assertThrows(IllegalArgumentException.class, () -> SubscriptionProjection.project(SITE, active(), T0, 3601));
        assertThrows(IllegalArgumentException.class,
            () -> new SubscriptionProjection.Projection(SITE, SubscriptionStateMachine.State.ACTIVE, 1, T0, T0, java.util.Set.of()));
    }

    @Test void stateDowngradesAsTimePasses() {
        var subscription = active();
        assertEquals(SubscriptionStateMachine.State.GRACE,
            SubscriptionProjection.project(SITE, subscription, T0.plusSeconds(8000), 300).state());
        var grace = SubscriptionProjection.project(SITE, subscription, T0.plusSeconds(8000), 300);
        assertFalse(grace.capabilities().contains("CREATE_INSTANCE"));
        assertEquals(SubscriptionStateMachine.State.READ_ONLY,
            SubscriptionProjection.project(SITE, subscription, T0.plusSeconds(11000), 300).state());
    }
}