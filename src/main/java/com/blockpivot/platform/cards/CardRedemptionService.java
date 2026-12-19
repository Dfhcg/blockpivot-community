package com.blockpivot.platform.cards;

import java.util.Objects;
import java.util.UUID;

/** Transaction-bound redemption coordinator; repository owns eligibility, locking and idempotent outcome truth. */
public final class CardRedemptionService {
    public enum Result { REDEEMED, REPLAYED, UNAVAILABLE, IDEMPOTENCY_CONFLICT }
    public interface Transaction { void commit() throws Exception; void rollback() throws Exception; void close() throws Exception; }
    public interface Repository { Transaction begin() throws Exception; Result redeem(Transaction tx,UUID siteId,UUID accountId,byte[] lookupDigest,String idempotencyKey,byte[] requestHash) throws Exception; }
    private final Repository repository;private final CardIssuanceService.KeySource keys;
    public CardRedemptionService(Repository repository,CardIssuanceService.KeySource keys){this.repository=Objects.requireNonNull(repository);this.keys=Objects.requireNonNull(keys);}
    public Result redeem(UUID siteId,UUID accountId,String code,String idempotencyKey,byte[] requestHash,int keyVersion)throws Exception{
        if(siteId==null||accountId==null||idempotencyKey==null||!idempotencyKey.matches("[A-Za-z0-9._-]{16,128}")||requestHash==null||requestHash.length!=32||keyVersion<1)return Result.UNAVAILABLE;
        String normalized;try{normalized=CardCode.normalize(code);}catch(IllegalArgumentException e){return Result.UNAVAILABLE;}
        byte[] index=keys.lookupKey(keyVersion);if(index==null||index.length<32)return Result.UNAVAILABLE;
        // Copy before use so a shared keyring array is not wiped for every other caller.
        index=index.clone();
        byte[] digest;
        try{digest=CardCode.lookupDigest(normalized,index);}finally{java.util.Arrays.fill(index,(byte)0);}
        Transaction tx=null;
        try{tx=repository.begin();Result result=repository.redeem(tx,siteId,accountId,digest,idempotencyKey,requestHash.clone());if(result==Result.REDEEMED||result==Result.REPLAYED)tx.commit();else tx.rollback();return result;}
        catch(Exception e){if(tx!=null)try{tx.rollback();}catch(Exception rollback){e.addSuppressed(rollback);}throw e;}
        finally{java.util.Arrays.fill(digest,(byte)0);if(tx!=null)tx.close();}
    }
}
