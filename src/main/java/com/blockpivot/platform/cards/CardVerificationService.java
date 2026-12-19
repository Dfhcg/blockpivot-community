package com.blockpivot.platform.cards;

import java.security.MessageDigest;
import java.util.Objects;

/** Site-scoped card verifier. It returns only generic availability, not candidate or ownership details. */
public final class CardVerificationService {
    public enum Result { AVAILABLE, UNAVAILABLE }
    @FunctionalInterface public interface CandidateReader { Candidate find(String siteId,String prefix,String lookupHex) throws Exception; }
    @FunctionalInterface public interface IndexKeyResolver { byte[] resolve(int keyVersion); }
    public record Candidate(String siteId,String prefix,byte[] salt,byte[] secretHash,int hashVersion,boolean active) {
        public Candidate { salt=salt.clone();secretHash=secretHash.clone(); }
        @Override public byte[] salt(){return salt.clone();}@Override public byte[] secretHash(){return secretHash.clone();}
    }
    private final CandidateReader reader;private final IndexKeyResolver keys;
    public CardVerificationService(CandidateReader reader,IndexKeyResolver keys){this.reader=Objects.requireNonNull(reader);this.keys=Objects.requireNonNull(keys);}
    public Result check(String siteId,String input,int lookupKeyVersion){
        if(siteId==null||siteId.isBlank()||input==null||lookupKeyVersion<1)return Result.UNAVAILABLE;
        String normalized;
        try{normalized=CardCode.normalize(input);}catch(IllegalArgumentException e){return Result.UNAVAILABLE;}
        byte[] index=keys.resolve(lookupKeyVersion);
        if(index==null||index.length<32)return Result.UNAVAILABLE;
        // The resolver may hand back a long-lived keyring entry; never zero the caller's array.
        index=index.clone();
        try{
            String lookup=CardCode.cardLookupHex(normalized,index);Candidate c=reader.find(siteId,normalized.substring(0,4),lookup);
            if(c==null||!c.active()||!siteId.equals(c.siteId())||!normalized.substring(0,4).equals(c.prefix())||c.hashVersion()<1)return Result.UNAVAILABLE;
            byte[] salt=c.salt(),stored=c.secretHash(),actual=null;
            try{if(salt.length!=16||stored.length!=32)return Result.UNAVAILABLE;actual=CardCode.secretHash(normalized,salt);return MessageDigest.isEqual(stored,actual)?Result.AVAILABLE:Result.UNAVAILABLE;}
            finally{java.util.Arrays.fill(salt,(byte)0);java.util.Arrays.fill(stored,(byte)0);if(actual!=null)java.util.Arrays.fill(actual,(byte)0);}
        }catch(Exception e){return Result.UNAVAILABLE;}finally{java.util.Arrays.fill(index,(byte)0);}
    }
}
