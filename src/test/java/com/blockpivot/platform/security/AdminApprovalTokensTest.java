package com.blockpivot.platform.security;

import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import static org.junit.jupiter.api.Assertions.*;

class AdminApprovalTokensTest {
    @Test void bindsApprovalToDistinctApproverActorActionSubjectAndPayloadAndConsumesOnce() throws Exception {
        byte[] key=new byte[32];java.util.Arrays.fill(key,(byte)3);var consumed=ConcurrentHashMap.<UUID>newKeySet();
        var service=new AdminApprovalTokens("ap1",key,Duration.ofMinutes(3),(id,exp,now)->consumed.add(id));
        UUID approver=UUID.randomUUID(),actor=UUID.randomUUID(),subject=UUID.randomUUID();Instant now=Instant.parse("2026-12-16T01:00:00Z");byte[] payload="tier=pro;duration=30".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        String token=service.issue(approver,actor,"subscription.adjust",subject.toString(),payload,now);
        assertEquals(AdminApprovalTokens.Result.APPROVED,service.consume(token,approver,actor,"subscription.adjust",subject.toString(),payload,now.plusSeconds(1)));
        assertEquals(AdminApprovalTokens.Result.REPLAY,service.consume(token,approver,actor,"subscription.adjust",subject.toString(),payload,now.plusSeconds(1)));
        assertEquals(AdminApprovalTokens.Result.INVALID,service.consume(token,approver,actor,"card.issue",subject.toString(),payload,now.plusSeconds(1)));
        assertEquals(AdminApprovalTokens.Result.INVALID,service.consume(token,actor,actor,"subscription.adjust",subject.toString(),payload,now.plusSeconds(1)));
        assertEquals(AdminApprovalTokens.Result.INVALID,service.consume(token,approver,actor,"subscription.adjust",subject.toString(),"changed".getBytes(java.nio.charset.StandardCharsets.UTF_8),now.plusSeconds(1)));
        assertEquals(AdminApprovalTokens.Result.INVALID,service.consume(token,approver,actor,"subscription.adjust",subject.toString(),payload,now.plusSeconds(181)));
    }
    @Test void rejectsSelfApprovalAndInvalidConfiguration() {
        byte[] key=new byte[32];UUID id=UUID.randomUUID();Instant now=Instant.now();var s=new AdminApprovalTokens("ap1",key,Duration.ofMinutes(1),(a,b,c)->true);
        assertThrows(IllegalArgumentException.class,()->s.issue(id,id,"site.bind","x",new byte[0],now));
        assertThrows(IllegalArgumentException.class,()->new AdminApprovalTokens("x",new byte[16],Duration.ofMinutes(1),(a,b,c)->true));
    }
}
