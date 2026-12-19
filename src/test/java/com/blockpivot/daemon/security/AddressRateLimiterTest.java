package com.blockpivot.daemon.security;

import org.junit.jupiter.api.Test;
import java.net.InetAddress;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class AddressRateLimiterTest {
    @Test void limitsRequestsAndCountsRejections()throws Exception{var limiter=new AddressRateLimiter(2,Duration.ofMinutes(1));var address=InetAddress.getByName("127.0.0.1");assertTrue(limiter.allow(address));assertTrue(limiter.allow(address));assertFalse(limiter.allow(address));assertEquals(1,limiter.rejectedCount());assertEquals(1,limiter.trackedAddressCount());}
    @Test void concurrentRequestsCannotExceedQuota()throws Exception{int limit=64,threads=128;var limiter=new AddressRateLimiter(limit,Duration.ofMinutes(1));var address=InetAddress.getByName("192.0.2.2");var start=new CountDownLatch(1);var done=new CountDownLatch(threads);var allowed=new AtomicInteger();for(int i=0;i<threads;i++)new Thread(()->{try{start.await();if(limiter.allow(address))allowed.incrementAndGet();}catch(InterruptedException e){Thread.currentThread().interrupt();}finally{done.countDown();}}).start();start.countDown();done.await();assertEquals(limit,allowed.get());assertEquals(threads-limit,limiter.rejectedCount());}
}
