package com.blockpivot.platform.cards;

import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class CardRedemptionServiceTest {
    private static final class RecordingTransaction implements CardRedemptionService.Transaction {
        final List<String> log;final boolean failCommit;
        RecordingTransaction(List<String> log,boolean failCommit){this.log=log;this.failCommit=failCommit;}
        @Override public void commit() throws Exception {if(failCommit)throw new Exception("commit failed");log.add("commit");}
        @Override public void rollback() {log.add("rollback");}
        @Override public void close() {log.add("close");}
    }
    @Test void commitOnSuccessRollbackOnDenial() throws Exception {
        List<String> log=new ArrayList<>();
        var repo=new CardRedemptionService.Repository(){
            @Override public CardRedemptionService.Transaction begin(){return new RecordingTransaction(log,false);}
            @Override public CardRedemptionService.Result redeem(CardRedemptionService.Transaction tx,UUID s,UUID a,byte[] d,String k,byte[] h){return CardRedemptionService.Result.REDEEMED;}
        };
        var service=new CardRedemptionService(repo,v->new byte[32]);
        assertEquals(CardRedemptionService.Result.REDEEMED,service.redeem(UUID.randomUUID(),UUID.randomUUID(),CardCode.generate(),"idempotency-key-1",new byte[32],1));
        assertEquals(0,log.stream().filter(l->l.equals("rollback")).count());
        var denying=new CardRedemptionService.Repository(){
            @Override public CardRedemptionService.Transaction begin(){return new RecordingTransaction(log,false);}
            @Override public CardRedemptionService.Result redeem(CardRedemptionService.Transaction tx,UUID s,UUID a,byte[] d,String k,byte[] h){return CardRedemptionService.Result.UNAVAILABLE;}
        };
        // Two problems compounded here. The denying repository was constructed but never used, so
        // the assertion drove the accepting service and no rollback could occur. And "bad-code" is
        // rejected by CardCode.normalize before repository.begin() is ever called, so even the
        // right service would never open a transaction. A malformed code is covered by
        // malformedInputNeverTouchesDatabase; this test must supply a well-formed code and let the
        // repository deny it, which is the only way the rollback branch is reached.
        var denyingService=new CardRedemptionService(denying,v->new byte[32]);
        assertEquals(CardRedemptionService.Result.UNAVAILABLE,denyingService.redeem(UUID.randomUUID(),UUID.randomUUID(),CardCode.generate(),"idempotency-key-2",new byte[32],1));
        assertTrue(log.contains("rollback"));
    }
    @Test void malformedInputNeverTouchesDatabase() throws Exception {
        List<String> log=new ArrayList<>();
        var service=new CardRedemptionService(new CardRedemptionService.Repository(){
            @Override public CardRedemptionService.Transaction begin(){log.add("begin");return new RecordingTransaction(log,false);}
            @Override public CardRedemptionService.Result redeem(CardRedemptionService.Transaction tx,UUID s,UUID a,byte[] d,String k,byte[] h){return CardRedemptionService.Result.REDEEMED;}
        },v->new byte[32]);
        assertEquals(CardRedemptionService.Result.UNAVAILABLE,service.redeem(UUID.randomUUID(),UUID.randomUUID(),"!!!","short",new byte[32],1));
        assertEquals(CardRedemptionService.Result.UNAVAILABLE,service.redeem(UUID.randomUUID(),UUID.randomUUID(),CardCode.generate(),"idempotency-key-3",new byte[16],1));
        assertTrue(log.isEmpty());
    }
    @Test void replayAndRenewalCommitWithoutMutationResult() throws Exception {
        List<String> events=new ArrayList<>();
        var repository=new CardRedemptionService.Repository(){
            @Override public CardRedemptionService.Transaction begin(){return new CardRedemptionService.Transaction(){
                @Override public void commit(){events.add("commit");} @Override public void rollback(){events.add("rollback");} @Override public void close(){events.add("close");}
            };}
            @Override public CardRedemptionService.Result redeem(CardRedemptionService.Transaction tx,UUID s,UUID a,byte[] d,String k,byte[] h){return CardRedemptionService.Result.REPLAYED;}
        };
        var service=new CardRedemptionService(repository,v->new byte[32]);
        assertEquals(CardRedemptionService.Result.REPLAYED,service.redeem(UUID.randomUUID(),UUID.randomUUID(),CardCode.generate(),"idempotency-key-4",new byte[32],1));
        assertTrue(events.contains("commit"));
    }
}
