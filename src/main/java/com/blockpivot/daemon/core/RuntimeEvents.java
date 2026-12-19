package com.blockpivot.daemon.core;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Bounded runtime event stream for daemon lifecycle notifications (console/WebSocket consumers).
 * Events carry metadata only (no console text, no command output). The ring is protected by a
 * monitor; delivery is pull-based (sinceSequence) so slow consumers never block producers.
 */
public final class RuntimeEvents {
    public enum Kind { INSTANCE_CREATED, INSTANCE_STARTED, INSTANCE_STOPPED, INSTANCE_RESTORED, INSTANCE_STOP_FAILED }
    public record Event(long sequence,Kind kind,UUID instanceId,String detail,Instant at) { }
    private final Deque<Event> events=new ArrayDeque<>();
    private final int capacity;
    private final AtomicLong sequence=new AtomicLong();
    public RuntimeEvents(int capacity){if(capacity<1||capacity>100_000)throw new IllegalArgumentException("Invalid event capacity");this.capacity=capacity;}
    public Event publish(Kind kind,UUID instanceId,String detail){
        Objects.requireNonNull(kind);Objects.requireNonNull(instanceId);
        if(detail!=null&&(detail.length()>200||detail.chars().anyMatch(Character::isISOControl)))throw new IllegalArgumentException("Invalid event detail");
        Event event=new Event(sequence.incrementAndGet(),kind,instanceId,detail,Instant.now());
        synchronized(events){events.addLast(event);while(events.size()>capacity)events.removeFirst();}
        return event;
    }
    /** Returns events with sequence strictly greater than sinceSequence, oldest first. */
    public java.util.List<Event> sinceSequence(long sinceSequence){
        synchronized(events){
            java.util.List<Event> out=new java.util.ArrayList<>();
            for(Event event:events)if(event.sequence()>sinceSequence)out.add(event);
            return java.util.List.copyOf(out);
        }
    }
    /** Latest assigned sequence (0 when nothing has been published). */
    public long latestSequence(){return sequence.get();}
    public int size(){synchronized(events){return events.size();}}
    public int capacity(){return capacity;}
}
