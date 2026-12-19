package com.blockpivot.daemon.core;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/** Bounded resource samples; TPS is supplied by an authorized local adapter. */
public final class ResourceSampler implements AutoCloseable {
    public record Sample(Instant at,long heapUsedBytes,long heapCommittedBytes,int activeThreads,Double tps) { }
    private final int capacity;
    private static final java.util.concurrent.atomic.AtomicLong METRIC_THREAD_KEYS=new java.util.concurrent.atomic.AtomicLong();
    private final Deque<Sample> samples=new ArrayDeque<>();
    private final AtomicReference<Double> tps=new AtomicReference<>();
    private final ScheduledExecutorService scheduler;
    private final Supplier<Runtime> runtimeSupplier;
    public ResourceSampler(int capacity,long intervalSeconds){this(capacity,intervalSeconds,Runtime::getRuntime);}
    ResourceSampler(int capacity,long intervalSeconds,Supplier<Runtime> runtimeSupplier){
        if(capacity<1||intervalSeconds<1)throw new IllegalArgumentException("Invalid sampler configuration");
        this.capacity=capacity;this.runtimeSupplier=runtimeSupplier;
        scheduler=Executors.newSingleThreadScheduledExecutor(runnable->{Thread thread=new Thread(runnable,"bp-metrics-"+METRIC_THREAD_KEYS.getAndIncrement());thread.setDaemon(true);return thread;});
        scheduler.scheduleAtFixedRate(this::sampleSafely,0,intervalSeconds,TimeUnit.SECONDS);
    }
    public void reportTps(double value){if(!Double.isFinite(value)||value<0||value>1000)throw new IllegalArgumentException("Invalid TPS");tps.set(value);}
    private void sampleSafely(){try{sample();}catch(RuntimeException ignored){/* sampling must not cancel future scheduled runs */}}
    private void sample(){Runtime runtime=runtimeSupplier.get();long committed=runtime.totalMemory(),used=committed-runtime.freeMemory();Sample value=new Sample(Instant.now(),Math.max(0,used),Math.max(0,committed),Thread.activeCount(),tps.get());synchronized(samples){samples.addLast(value);while(samples.size()>capacity)samples.removeFirst();}}
    public List<Sample> snapshot(){synchronized(samples){return List.copyOf(samples);}}
    @Override public void close(){scheduler.shutdownNow();}
}
