package com.blockpivot.daemon.core;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class InstanceStateMachineTest {
    @Test void followsLifecycleAndRejectsInvalidTransitions() {
        var machine = new InstanceStateMachine();
        assertEquals(InstanceState.STOPPED, machine.state());
        machine.transition(InstanceState.STARTING);
        machine.transition(InstanceState.RUNNING);
        machine.transition(InstanceState.STOPPING);
        machine.transition(InstanceState.STOPPED);
        assertThrows(IllegalStateException.class, () -> machine.transition(InstanceState.RUNNING));
    }

    @Test void rejectsConcurrentIllegalTransition() {
        var machine = new InstanceStateMachine();
        assertThrows(IllegalStateException.class, () -> machine.transition(InstanceState.STOPPING));
    }
}
