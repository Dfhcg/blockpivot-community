package com.blockpivot.platform.http;

import java.net.InetAddress;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;

/** Bounded per-address fixed-window limiter; capacity-bounded to 100k addresses without eviction. */
public final class PlatformRateLimiter {
    private record Window(long bucket, int count) { }
    private static final int MAX_ADDRESSES=100_000;
    private final long windowSeconds;private final int limit;private final ConcurrentHashMap<InetAddress,Window> state=new ConcurrentHashMap<>();
    public PlatformRateLimiter(int limit,Duration window){if(limit<1||limit>10_000||window==null||window.isZero()||window.isNegative()||window.toSeconds()<1||window.toSeconds()>3600)throw new IllegalArgumentException("Invalid rate limit configuration");this.limit=limit;this.windowSeconds=window.toSeconds();}
    /**
     * Returns false when this call would exceed the window quota.
     * The decision is recorded inside the atomic {@code compute} remapping function so a concurrent
     * caller that already replaced the map value can never turn a rejection into an allowance.
     */
    public boolean allow(InetAddress address,long nowEpochSeconds){
        if(address==null||nowEpochSeconds<0)return false;
        if(state.size()>=MAX_ADDRESSES&&!state.containsKey(address))return false;
        long bucket=Math.floorDiv(nowEpochSeconds,windowSeconds);
        boolean[] granted={false};
        state.compute(address,(k,previous)->{
            if(previous==null||previous.bucket()!=bucket){granted[0]=true;return new Window(bucket,1);}
            if(previous.count()>=limit){granted[0]=false;return previous;}
            granted[0]=true;return new Window(bucket,previous.count()+1);
        });
        return granted[0];
    }
    public int trackedAddresses(){return state.size();}
}
