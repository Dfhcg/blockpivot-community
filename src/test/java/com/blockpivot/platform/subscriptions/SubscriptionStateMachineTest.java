package com.blockpivot.platform.subscriptions;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class SubscriptionStateMachineTest {
    private static final Instant T0=Instant.parse("2030-01-01T00:00:00Z");
    private SubscriptionStateMachine.Subscription active(){return new SubscriptionStateMachine.Subscription(UUID.randomUUID(),SubscriptionStateMachine.State.ACTIVE,T0.plusSeconds(7200),T0.plusSeconds(10800),T0.plusSeconds(2592000),1);}
    @Test void effectiveStateFollowsServerClock(){
        assertEquals(SubscriptionStateMachine.State.ACTIVE,SubscriptionStateMachine.effectiveState(active(),T0));
        assertEquals(SubscriptionStateMachine.State.GRACE,SubscriptionStateMachine.effectiveState(active(),T0.plusSeconds(8000)));
        assertEquals(SubscriptionStateMachine.State.READ_ONLY,SubscriptionStateMachine.effectiveState(active(),T0.plusSeconds(12000)));
        assertEquals(SubscriptionStateMachine.State.LOCKED,SubscriptionStateMachine.effectiveState(active(),T0.plusSeconds(3600000)));
    }
    @Test void cancelIsTerminalIntentButDegradesByTime(){
        var cancelled=SubscriptionStateMachine.apply(active(),SubscriptionStateMachine.Event.CANCEL,T0,T0.plusSeconds(7200),null,null);
        assertEquals(SubscriptionStateMachine.State.CANCELLED,cancelled.state());
        assertEquals(SubscriptionStateMachine.State.CANCELLED,SubscriptionStateMachine.effectiveState(cancelled,T0));
        assertNull(SubscriptionStateMachine.apply(cancelled,SubscriptionStateMachine.Event.RENEW,T0,T0.plusSeconds(7200),null,null));
    }
    @Test void explicitTransitionsAdvanceAndVersion(){
        var s=active();
        var grace=SubscriptionStateMachine.apply(s,SubscriptionStateMachine.Event.EXPIRE,T0.plusSeconds(8000),null,T0.plusSeconds(9000),null);
        assertEquals(SubscriptionStateMachine.State.GRACE,grace.state());assertEquals(2,grace.version());
        var readOnly=SubscriptionStateMachine.apply(grace,SubscriptionStateMachine.Event.GRACE_EXPIRE,T0.plusSeconds(9100),null,null,T0.plusSeconds(10000));
        assertEquals(SubscriptionStateMachine.State.READ_ONLY,readOnly.state());assertEquals(3,readOnly.version());
        var renewed=SubscriptionStateMachine.apply(readOnly,SubscriptionStateMachine.Event.RENEW,T0.plusSeconds(9200),T0.plusSeconds(20000),null,null);
        assertEquals(SubscriptionStateMachine.State.ACTIVE,renewed.state());assertEquals(4,renewed.version());
    }
    @Test void illegalTransitionsReturnNull(){
        var s=active();
        assertNull(SubscriptionStateMachine.apply(s,SubscriptionStateMachine.Event.EXPIRE,T0,null,T0.plusSeconds(9000),null));
        assertNull(SubscriptionStateMachine.apply(s,SubscriptionStateMachine.Event.EXPIRE,T0.plusSeconds(8000),null,T0,null));
        assertNull(SubscriptionStateMachine.apply(s,SubscriptionStateMachine.Event.GRACE_EXPIRE,T0,null,null,T0.plusSeconds(1000)));
        var locked=SubscriptionStateMachine.apply(s,SubscriptionStateMachine.Event.LOCK,T0,null,null,null);
        assertEquals(SubscriptionStateMachine.State.LOCKED,locked.state());
        assertNull(SubscriptionStateMachine.apply(locked,SubscriptionStateMachine.Event.RENEW,T0,T0.plusSeconds(7200),null,null));
        assertNull(SubscriptionStateMachine.apply(locked,SubscriptionStateMachine.Event.CANCEL,T0,null,null,null));
    }
    @Test void lockOverridesAndCapabilitiesMatchContract(){
        var locked=SubscriptionStateMachine.apply(active(),SubscriptionStateMachine.Event.LOCK,T0,null,null,null);
        assertEquals(SubscriptionStateMachine.State.LOCKED,SubscriptionStateMachine.effectiveState(locked,T0.plusSeconds(100000)));
        assertTrue(SubscriptionStateMachine.capabilities(SubscriptionStateMachine.State.ACTIVE).contains(SubscriptionStateMachine.Capability.REDEEM_CARD));
        assertFalse(SubscriptionStateMachine.capabilities(SubscriptionStateMachine.State.GRACE).contains(SubscriptionStateMachine.Capability.REDEEM_CARD));
        assertFalse(SubscriptionStateMachine.capabilities(SubscriptionStateMachine.State.READ_ONLY).contains(SubscriptionStateMachine.Capability.CREATE_INSTANCE));
        assertTrue(SubscriptionStateMachine.capabilities(SubscriptionStateMachine.State.LOCKED).contains(SubscriptionStateMachine.Capability.ADMIN_EXPORT));
    }
}
