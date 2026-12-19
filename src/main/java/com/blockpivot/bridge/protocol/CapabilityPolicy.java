package com.blockpivot.bridge.protocol;

import java.util.Set;

/** Intersects plugin-requested capabilities with host-side administrator grants. */
public final class CapabilityPolicy {
    private CapabilityPolicy() { }
    public static Set<String> negotiate(Set<String> requested, Set<String> administratorGranted) {
        if(requested==null||administratorGranted==null)throw new IllegalArgumentException("Capability sets are required");
        if(requested.size()>32||administratorGranted.size()>32)throw new IllegalArgumentException("Too many capabilities");
        if(requested.stream().anyMatch(c->!BridgeCapabilities.allowed(c))||administratorGranted.stream().anyMatch(c->!BridgeCapabilities.allowed(c)))throw new IllegalArgumentException("Unknown capability");
        // Sorted, not toUnmodifiableSet. That collector randomises iteration order per JVM run, so
        // HelloResponse.grantedCapabilities - and any digest or log line built from it - differed
        // between restarts for an identical handshake. SortedSet keeps the protocol output canonical.
        return java.util.Collections.unmodifiableSortedSet(new java.util.TreeSet<>(
            requested.stream().filter(administratorGranted::contains).toList()));
    }
}
