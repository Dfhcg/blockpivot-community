package com.blockpivot.platform.http;

import java.net.InetAddress;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Bounded per-address login failure tracker: blocks an address after max failures within the window
 * until the earliest failure ages out.
 *
 * <p>The address table is a hard-bounded cache. An address whose failures have all aged out is
 * removed from the table entirely, so the table tracks live lockouts rather than every address ever
 * seen. When the table is full of live entries a new address cannot be tracked; those failures are
 * counted in {@link #droppedFailures()} instead of silently disabling the limiter.
 */
public final class LoginFailureTracker {
    private static final int MAX_ADDRESSES=100_000;
    private final int maxFailures;private final long windowSeconds;private final ConcurrentHashMap<InetAddress,Deque<Long>> failures=new ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicLong droppedFailures=new java.util.concurrent.atomic.AtomicLong();
    /**
     * Earliest epoch second at which any tracked address could fully expire. A sweep is only worth
     * running once this bound has passed, which keeps a full table of live entries from costing a
     * scan per attempt while still reclaiming capacity as soon as anything actually expires.
     */
    private long nextExpiryEpochSecond=Long.MAX_VALUE;
    public LoginFailureTracker(int maxFailures,long windowSeconds){if(maxFailures<1||maxFailures>100||windowSeconds<60||windowSeconds>86400)throw new IllegalArgumentException("Invalid failure tracker configuration");this.maxFailures=maxFailures;this.windowSeconds=windowSeconds;}
    /**
     * Returns true when the address may attempt login now; prunes expired entries opportunistically.
     * An address whose failures have all aged out is forgotten entirely, not just emptied.
     */
    public boolean allow(InetAddress address,long nowEpochSeconds){
        if(address==null||nowEpochSeconds<0)return false;
        Deque<Long> deque=failures.get(address);
        if(deque==null)return true;
        synchronized(deque){
            Long earliest;
            while((earliest=deque.peekFirst())!=null&&nowEpochSeconds-earliest>=windowSeconds)deque.pollFirst();
            if(deque.isEmpty()){
                // Dropping the emptied deque matters: keeping it left a permanent map entry per
                // address ever seen, so trackedAddresses() only ever grew until MAX_ADDRESSES and
                // every later address became untrackable — the limiter silently stopped working.
                failures.remove(address,deque);
                return true;
            }
            return deque.size()<maxFailures;
        }
    }
    /** Records a failure; bounded to 100k addresses and maxFailures entries per address. */
    public synchronized void recordFailure(InetAddress address,long nowEpochSeconds){
        if(address==null||nowEpochSeconds<0)return;
        if(failures.size()>=MAX_ADDRESSES&&!failures.containsKey(address)){
            // Reclaim aged-out addresses before giving up: otherwise a table filled once (even by
            // failures that expired long ago) permanently disables tracking for every new address.
            // The sweep is gated by the earliest possible expiry rather than by a timer, so it runs
            // exactly when it can reclaim something — not once per attacker-controlled second
            // (which let a caller force a 100k-entry scan per attempt) and not on a wall-clock
            // schedule (which delayed reclamation and re-opened the bypass).
            if(nowEpochSeconds>=nextExpiryEpochSecond){
                sweepExpired(nowEpochSeconds);
            }
            if(failures.size()>=MAX_ADDRESSES&&!failures.containsKey(address)){
                droppedFailures.incrementAndGet();
                return;
            }
        }
        Deque<Long> deque=failures.computeIfAbsent(address,k->new ArrayDeque<>());
        synchronized(deque){
            deque.addLast(nowEpochSeconds);
            while(deque.size()>maxFailures)deque.pollFirst();
            long expiry=deque.peekFirst()+windowSeconds;
            if(expiry<nextExpiryEpochSecond)nextExpiryEpochSecond=expiry;
        }
    }
    /**
     * Removes every address whose failures have all aged out; returns how many were removed.
     * The cheap age check runs before the per-deque lock so a full table of live entries costs one
     * read per entry instead of a lock acquisition.
     */
    private int sweepExpired(long nowEpochSeconds){
        int removed=0;
        long earliestExpiry=Long.MAX_VALUE;
        for(var entry:failures.entrySet()){
            Deque<Long> deque=entry.getValue();
            Long earliest=deque.peekFirst();
            if(earliest!=null&&nowEpochSeconds-earliest<windowSeconds){
                long expiry=earliest+windowSeconds;
                if(expiry<earliestExpiry)earliestExpiry=expiry;
                continue;
            }
            synchronized(deque){
                Long head;
                while((head=deque.peekFirst())!=null&&nowEpochSeconds-head>=windowSeconds)deque.pollFirst();
                if(deque.isEmpty()){
                    if(failures.remove(entry.getKey(),deque))removed++;
                }else{
                    long expiry=deque.peekFirst()+windowSeconds;
                    if(expiry<earliestExpiry)earliestExpiry=expiry;
                }
            }
        }
        nextExpiryEpochSecond=earliestExpiry;
        return removed;
    }
    /** Clears failures for the address after a successful login. */
    public void clear(InetAddress address){if(address!=null)failures.remove(address);}
    public int trackedAddresses(){return failures.size();}
    /** Failures that could not be stored because the address table was full of live entries. */
    public long droppedFailures(){return droppedFailures.get();}
}
