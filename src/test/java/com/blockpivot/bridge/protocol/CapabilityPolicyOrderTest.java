package com.blockpivot.bridge.protocol;

import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Negotiated capability ordering.
 *
 * <p>The defect pinned here: {@code negotiate} collected into {@code toUnmodifiableSet()}, which
 * randomises iteration order between JVM runs. {@code HelloResponse.grantedCapabilities} is built
 * from that set, so an identical handshake produced a different capability order on every restart -
 * visible to the plugin and to anything comparing response bytes.
 */
class CapabilityPolicyOrderTest {
    private static final List<String> ALL = List.of(
        BridgeCapabilities.PLAYER_INVENTORY_READ, BridgeCapabilities.OFFLINE_PLAYERDATA_READ,
        BridgeCapabilities.SKILL_REGISTER, BridgeCapabilities.SKILL_INVOKE);

    @Test void negotiatedOrderIsCanonicalForAnyRequestOrder() {
        // Repeating the call inside one JVM cannot detect randomised iteration, so permute the input.
        List<List<String>> permutations = List.of(
            List.of(ALL.get(0), ALL.get(1), ALL.get(2), ALL.get(3)),
            List.of(ALL.get(3), ALL.get(2), ALL.get(1), ALL.get(0)),
            List.of(ALL.get(2), ALL.get(0), ALL.get(3), ALL.get(1)));
        for (List<String> permutation : permutations) {
            Set<String> requested = new LinkedHashSet<>(permutation);
            Set<String> granted = new LinkedHashSet<>(permutation);
            assertEquals(List.of(BridgeCapabilities.OFFLINE_PLAYERDATA_READ,
                    BridgeCapabilities.PLAYER_INVENTORY_READ,
                    BridgeCapabilities.SKILL_INVOKE,
                    BridgeCapabilities.SKILL_REGISTER),
                new ArrayList<>(CapabilityPolicy.negotiate(requested, granted)),
                "input order " + permutation);
        }
    }

    @Test void intersectionKeepsOnlyGrantedCapabilities() {
        Set<String> requested = new LinkedHashSet<>(List.of(
            BridgeCapabilities.PLAYER_INVENTORY_READ, BridgeCapabilities.SKILL_INVOKE));
        Set<String> granted = new LinkedHashSet<>(List.of(BridgeCapabilities.PLAYER_INVENTORY_READ));
        assertEquals(List.of(BridgeCapabilities.PLAYER_INVENTORY_READ),
            new ArrayList<>(CapabilityPolicy.negotiate(requested, granted)));
    }

    @Test void unknownCapabilitiesAreRejected() {
        Set<String> requested = new LinkedHashSet<>(List.of("game.cheat"));
        assertThrows(IllegalArgumentException.class, () -> CapabilityPolicy.negotiate(requested, requested));
        Set<String> good = new LinkedHashSet<>(List.of(BridgeCapabilities.SKILL_INVOKE));
        assertThrows(IllegalArgumentException.class, () -> CapabilityPolicy.negotiate(good, new LinkedHashSet<>(List.of("game.cheat"))));
        assertThrows(IllegalArgumentException.class, () -> CapabilityPolicy.negotiate(null, good));
        assertThrows(IllegalArgumentException.class, () -> CapabilityPolicy.negotiate(good, null));
    }

    @Test void digestIsStableRegardlessOfGrantedOrder() {
        var service = new BridgeHandshakeService(java.time.Clock.systemUTC(), java.time.Duration.ofSeconds(30),
            30, 4096, java.util.Set.of(ALL.get(0), ALL.get(1), ALL.get(2), ALL.get(3)));
        var first = service.hello(new HelloRequest(BridgeSchemas.HELLO, java.util.UUID.randomUUID(),
            LoaderKind.PAPER, "1.21.4", "1.0.0", new LinkedHashSet<>(ALL), 1));
        assertNotNull(first);
        // The service digests a sorted copy, so a digest built the same way must be accepted even
        // though the negotiated set now arrives in canonical order.
        assertTrue(service.heartbeat(new HeartbeatRequest(BridgeSchemas.HEARTBEAT, first.sessionId(), 1,
                digestOf(first.grantedCapabilities()), java.time.Instant.now())),
            "heartbeat must accept the digest derived from granted capabilities");
    }

    private static String digestOf(Set<String> capabilities) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(String.join("\n", new java.util.TreeSet<>(capabilities))
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
