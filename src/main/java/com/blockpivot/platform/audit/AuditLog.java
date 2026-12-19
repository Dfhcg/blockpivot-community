package com.blockpivot.platform.audit;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Bounded in-memory audit collection; production must persist immutable records. */
public final class AuditLog {
    public record Entry(String actorId,String siteId,String action,String subjectType,String subjectId,String outcome,String traceId,Map<String,String> safeMetadata,Instant at) { }
    private static final Set<String> ALLOWED_META=Set.of("version","reason_code","request_id","source","count","status_from","status_to");
    private static final int MAX_METADATA_KEYS=16,MAX_VALUE_LENGTH=128;
    private final Deque<Entry> entries=new ArrayDeque<>();private final int capacity;
    public AuditLog(int capacity){if(capacity<1||capacity>100_000)throw new IllegalArgumentException("Invalid audit capacity");this.capacity=capacity;}
    public void record(String actorId,String siteId,String action,String subjectType,String subjectId,String outcome,String traceId,Map<String,String> metadata){
        if(!bounded(actorId,128)||!bounded(siteId,128)||!bounded(action,128)||!bounded(subjectType,64)||!bounded(subjectId,128)||!bounded(outcome,64)||!bounded(traceId,128)||(metadata!=null&&metadata.size()>MAX_METADATA_KEYS))throw new IllegalArgumentException("Invalid audit entry");
        if(metadata!=null)for(var e:metadata.entrySet()){String key=e.getKey()==null?"":e.getKey().toLowerCase(java.util.Locale.ROOT);if(!ALLOWED_META.contains(key)||!safeValue(e.getValue()))throw new IllegalArgumentException("Unsafe audit metadata");}
        synchronized(entries){if(entries.size()>=capacity)entries.removeFirst();Map<String,String> safe=metadata==null?Map.of():metadata.entrySet().stream().collect(java.util.stream.Collectors.toUnmodifiableMap(e->e.getKey().toLowerCase(java.util.Locale.ROOT),e->e.getValue(),(a,b)->b));entries.addLast(new Entry(actorId,siteId,action,subjectType,subjectId,outcome,traceId,safe,Instant.now()));}
    }
    private static boolean bounded(String s,int max){return s!=null&&!s.isBlank()&&s.length()<=max&&s.codePoints().noneMatch(Character::isISOControl);}
    private static boolean safeValue(String s){return s!=null&&!s.isBlank()&&s.length()<=MAX_VALUE_LENGTH&&s.codePoints().noneMatch(Character::isISOControl)&&!s.matches("(?i).*(password|token|secret|cardcode|signature|authorization|bearer|[A-Z0-9]{6}-[A-Z0-9]{6}).*");}
    public List<Entry> snapshot(){synchronized(entries){return List.copyOf(entries);}}
}
