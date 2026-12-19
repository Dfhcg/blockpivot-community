package com.blockpivot.platform.api;

import com.blockpivot.platform.security.PlatformRbac;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class TierCatalogTest {
    @Test void returnsActiveSortedSnapshotAndRejectsUnauthorizedReader() throws Exception {
        UUID site=UUID.randomUUID();var calls=new AtomicInteger();
        var catalog=new TierCatalog(()->{calls.incrementAndGet();return List.of(
                new TierCatalog.Tier(UUID.randomUUID(),"pro","Pro",Set.of("console.read"),1200L,"USD",2,true),
                new TierCatalog.Tier(UUID.randomUUID(),"free","Free",Set.of(),null,null,1,true),
                new TierCatalog.Tier(UUID.randomUUID(),"hidden","Hidden",Set.of(),null,null,1,false));});
        var reader=new PlatformRbac.Principal(UUID.randomUUID(),true,Set.of(new PlatformRbac.Grant(PlatformRbac.Role.SITE_VIEWER,site,null)));
        var snapshot=catalog.read(reader,site,Instant.parse("2026-12-16T00:00:00Z"));
        assertEquals(List.of("free","pro"),snapshot.tiers().stream().map(TierCatalog.Tier::code).toList());
        assertTrue(snapshot.etag().startsWith("\"")&&snapshot.etag().endsWith("\""));assertEquals(1,calls.get());
        var unrelated=new PlatformRbac.Principal(UUID.randomUUID(),true,Set.of(new PlatformRbac.Grant(PlatformRbac.Role.SITE_VIEWER,UUID.randomUUID(),null)));
        assertThrows(PlatformRbac.AuthorizationDeniedException.class,()->catalog.read(unrelated,site,Instant.now()));
        assertEquals(1,calls.get());
        assertThrows(IllegalArgumentException.class,()->new TierCatalog.Tier(UUID.randomUUID(),"bad","Bad",Set.of("../admin"),null,null,1,true));
    }
}
