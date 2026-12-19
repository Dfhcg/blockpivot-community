package com.blockpivot.platform.cards;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Card issuance core; persistence transaction and one-time response delivery are supplied by caller. */
public final class CardIssuanceService {
    @FunctionalInterface public interface Insert { boolean insert(CardRecord record) throws Exception; }
    @FunctionalInterface public interface KeySource { byte[] lookupKey(int version); }
    public record CardRecord(UUID id,UUID siteId,String prefix,byte[] salt,byte[] secretHash,byte[] lookupDigest,int lookupKeyVersion,int hashVersion,UUID tierId,long durationSeconds,Instant expiresAt) {
        public CardRecord { salt=salt.clone();secretHash=secretHash.clone();lookupDigest=lookupDigest.clone(); }
        @Override public byte[] salt(){return salt.clone();}@Override public byte[] secretHash(){return secretHash.clone();}@Override public byte[] lookupDigest(){return lookupDigest.clone();}
    }
    public record IssuedCard(UUID id,String code) { }
    private static final int MAX_BATCH=1000,RETRIES=5;
    private final Insert insert;private final KeySource keys;private final SecureRandom random=new SecureRandom();
    public CardIssuanceService(Insert insert,KeySource keys){this.insert=Objects.requireNonNull(insert);this.keys=Objects.requireNonNull(keys);}
    public List<IssuedCard> issue(UUID siteId,UUID tierId,long durationSeconds,Instant expiresAt,UUID issuer,int keyVersion,int hashVersion,int count)throws Exception{
        Objects.requireNonNull(siteId);Objects.requireNonNull(tierId);Objects.requireNonNull(expiresAt);Objects.requireNonNull(issuer);
        if(durationSeconds<1||keyVersion<1||hashVersion<1||count<1||count>MAX_BATCH||!expiresAt.isAfter(Instant.now()))throw new IllegalArgumentException("Invalid card batch");
        byte[] indexKey=keys.lookupKey(keyVersion);if(indexKey==null||indexKey.length<32)throw new IllegalStateException("Card index key unavailable");
        // Clone so wiping our working copy never destroys a shared keyring entry.
        indexKey=indexKey.clone();
        List<IssuedCard> result=new ArrayList<>(count);Set<String> digests=new HashSet<>();
        try {for(int n=0;n<count;n++){boolean stored=false;for(int attempt=0;attempt<RETRIES&&!stored;attempt++){String code=CardCode.generate();byte[] salt=new byte[16];random.nextBytes(salt);byte[] hash=CardCode.secretHash(code,salt),lookup=CardCode.lookupDigest(code,indexKey);String digest=java.util.HexFormat.of().formatHex(lookup);if(digests.contains(digest)){Arrays.fill(salt,(byte)0);Arrays.fill(hash,(byte)0);Arrays.fill(lookup,(byte)0);continue;}CardRecord row=new CardRecord(UUID.randomUUID(),siteId,CardCode.prefix(code),salt,hash,lookup,keyVersion,hashVersion,tierId,durationSeconds,expiresAt);try{stored=insert.insert(row);if(stored){result.add(new IssuedCard(row.id(),code));digests.add(digest);}}finally{Arrays.fill(salt,(byte)0);Arrays.fill(hash,(byte)0);Arrays.fill(lookup,(byte)0);}}if(!stored)throw new IllegalStateException("Card code collision retry limit exceeded");}return List.copyOf(result);}finally{Arrays.fill(indexKey,(byte)0);}
    }
}
