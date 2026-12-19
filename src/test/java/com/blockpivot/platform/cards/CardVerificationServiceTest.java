package com.blockpivot.platform.cards;

import org.junit.jupiter.api.Test;
import java.security.SecureRandom;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class CardVerificationServiceTest {
    @Test void returnsGenericResultAndEnforcesSiteScope() {
        String code=CardCode.generate();String normalized=CardCode.normalize(code);byte[] salt=new byte[16],index=new byte[32];new SecureRandom().nextBytes(salt);UUID site=UUID.randomUUID();byte[] hash=CardCode.secretHash(code,salt);String digest=CardCode.cardLookupHex(code,index);
        var valid=new CardVerificationService((siteId,prefix,lookup)->new CardVerificationService.Candidate(site.toString(),prefix,salt,hash,1,lookup.equals(digest)),v->index.clone());
        assertEquals(CardVerificationService.Result.AVAILABLE,valid.check(site.toString(),code,1));
        assertEquals(CardVerificationService.Result.UNAVAILABLE,valid.check(UUID.randomUUID().toString(),code,1));
        assertEquals(CardVerificationService.Result.UNAVAILABLE,valid.check(site.toString(),"not-a-card",1));
        assertEquals(CardVerificationService.Result.UNAVAILABLE,valid.check(site.toString(),normalized,0));
    }
}
