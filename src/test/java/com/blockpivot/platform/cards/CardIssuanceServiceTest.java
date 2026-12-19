package com.blockpivot.platform.cards;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.ArrayList;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class CardIssuanceServiceTest {
    @Test void issuesBoundedCardsWithOnlyOneTimePlaintextOutput() throws Exception {
        byte[] index=new byte[32];java.util.Arrays.fill(index,(byte)2);var records=new ArrayList<CardIssuanceService.CardRecord>();
        var service=new CardIssuanceService(r->{records.add(r);return true;},v->index.clone());
        var issued=service.issue(UUID.randomUUID(),UUID.randomUUID(),3600,Instant.now().plusSeconds(7200),UUID.randomUUID(),1,1,3);
        assertEquals(3,issued.size());assertEquals(3,records.size());
        for(int i=0;i<issued.size();i++){assertEquals(24,CardCode.normalize(issued.get(i).code()).length());assertEquals(issued.get(i).id(),records.get(i).id());assertEquals(32,records.get(i).lookupDigest().length);}
        assertThrows(IllegalArgumentException.class,()->service.issue(UUID.randomUUID(),UUID.randomUUID(),1,Instant.now().minusSeconds(1),UUID.randomUUID(),1,1,1));
    }
    @Test void stopsAfterFiniteCollisionRetries() {
        var service=new CardIssuanceService(r->false,v->new byte[32]);
        assertThrows(IllegalStateException.class,()->service.issue(UUID.randomUUID(),UUID.randomUUID(),60,Instant.now().plusSeconds(600),UUID.randomUUID(),1,1,1));
    }
}
