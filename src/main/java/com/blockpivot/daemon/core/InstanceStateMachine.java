package com.blockpivot.daemon.core;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/** Thread-safe, validated instance lifecycle. */
public final class InstanceStateMachine {
    private static final Map<InstanceState, Set<InstanceState>> ALLOWED = new EnumMap<>(InstanceState.class);
    static {
        ALLOWED.put(InstanceState.STOPPED, EnumSet.of(InstanceState.STARTING));
        ALLOWED.put(InstanceState.STARTING, EnumSet.of(InstanceState.RUNNING, InstanceState.STOPPING, InstanceState.STOPPED));
        ALLOWED.put(InstanceState.RUNNING, EnumSet.of(InstanceState.STOPPING));
        ALLOWED.put(InstanceState.STOPPING, EnumSet.of(InstanceState.STOPPED, InstanceState.RUNNING));
    }
    private final AtomicReference<InstanceState> state = new AtomicReference<>(InstanceState.STOPPED);
    public InstanceState state() { return state.get(); }

    public void transition(InstanceState next) {
        if (next == null) throw new IllegalArgumentException("Next state is required");
        while (true) {
            InstanceState current = state.get();
            if (!ALLOWED.get(current).contains(next)) throw new IllegalStateException("Invalid instance transition: " + current + " -> " + next);
            if (state.compareAndSet(current, next)) return;
        }
    }

    /** Recovery-only compare-and-set used when a process operation fails after a transition. */
    public boolean recover(InstanceState expected, InstanceState fallback) {
        if (!ALLOWED.getOrDefault(expected, Set.of()).contains(fallback)) throw new IllegalArgumentException("Invalid recovery transition");
        return state.compareAndSet(expected, fallback);
    }
}
