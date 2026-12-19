package com.blockpivot.daemon.core;

/** Process-wide optional runtime event stream for lifecycle notifications. */
public final class Events {
    private static volatile RuntimeEvents current;
    private Events() { }
    public static void install(RuntimeEvents events){current=events;}
    static void publish(RuntimeEvents.Kind kind, java.util.UUID instanceId, String detail){RuntimeEvents events=current;if(events==null)return;try{events.publish(kind,instanceId,detail);}catch(RuntimeException ignored){/* lifecycle events must not fail operations */}}
}
