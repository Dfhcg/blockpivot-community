package com.blockpivot.daemon.core;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/** Bounded line-count and UTF-8-byte console ring; oversized lines are truncated before storage. */
public final class ConsoleRingBuffer {
    public record Line(long sequence,Instant at,String stream,String text) { }
    private final Line[] entries;private final int maxLineBytes;private final AtomicLong sequence=new AtomicLong();private final java.time.Clock clock;private int next,size;
    public ConsoleRingBuffer(int capacity,int maxLineBytes){this(capacity,maxLineBytes,java.time.Clock.systemUTC());}
    /** @param clock injectable clock for deterministic timestamp tests */
    public ConsoleRingBuffer(int capacity,int maxLineBytes,java.time.Clock clock){if(capacity<1||maxLineBytes<32)throw new IllegalArgumentException("Invalid buffer limits");if(clock==null)throw new IllegalArgumentException("Clock required");this.clock=clock;entries=new Line[capacity];this.maxLineBytes=maxLineBytes;}
    public synchronized Line append(String stream,String raw){if(!"stdout".equals(stream)&&!"stderr".equals(stream))throw new IllegalArgumentException("Invalid stream");String safe=sanitize(com.blockpivot.daemon.security.OutputRedactor.redact(raw==null?"":raw),maxLineBytes);Line line=new Line(sequence.incrementAndGet(),clock.instant(),stream,safe);entries[next]=line;next=(next+1)%entries.length;if(size<entries.length)size++;return line;}
    public synchronized List<Line> after(long afterSequence,int limit){if(afterSequence<0||limit<1||limit>500)throw new IllegalArgumentException("Invalid limit or sequence");List<Line> result=new ArrayList<>(Math.min(limit,size));int start=(next-size+entries.length)%entries.length;for(int i=0;i<size&&result.size()<limit;i++){Line item=entries[(start+i)%entries.length];if(item.sequence()>afterSequence)result.add(item);}return List.copyOf(result);}
    private static String sanitize(String text,int maxBytes){StringBuilder out=new StringBuilder();int bytes=0;for(int i=0;i<text.length();){int cp=text.codePointAt(i);i+=Character.charCount(cp);if(Character.isISOControl(cp)&&cp!='\t')cp=0xFFFD;int n=utf8Length(cp);if(bytes+n>maxBytes)break;out.appendCodePoint(cp);bytes+=n;}return out.toString();}
    private static int utf8Length(int cp){if(cp<=0x7F)return 1;if(cp<=0x7FF)return 2;if(cp<=0xFFFF)return 3;return 4;}
    public synchronized int size(){return size;}
    public synchronized boolean isEmpty(){return size==0;}
}
