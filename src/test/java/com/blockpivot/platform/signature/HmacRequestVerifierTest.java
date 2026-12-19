package com.blockpivot.platform.signature;

import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.time.Instant;
import static org.junit.jupiter.api.Assertions.*;

class HmacRequestVerifierTest {
    @Test void verifiesBeforeConsumingAndRejectsReplay() throws Exception {
        byte[] secret=new byte[32];java.util.Arrays.fill(secret,(byte)9);long ts=1_800_000_000L;Instant now=Instant.ofEpochSecond(ts);String nonce=HmacSignature.newNonce();byte[] body="body".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var store=new NonceStore(Duration.ofMinutes(10));var verifier=new HmacRequestVerifier(id->secret.clone(),HmacRequestVerifier.inMemory(store));
        String sig=HmacSignature.sign("POST","/v1/site/heartbeat","",ts,nonce,body,"site-key",secret);
        assertEquals(HmacRequestVerifier.Result.ACCEPTED,verifier.verifyAndConsume("POST","/v1/site/heartbeat","",ts,nonce,body,"site-key",sig,now));
        assertEquals(HmacRequestVerifier.Result.REPLAY,verifier.verifyAndConsume("POST","/v1/site/heartbeat","",ts,nonce,body,"site-key",sig,now));
        String otherNonce=HmacSignature.newNonce();
        String bad=HmacSignature.sign("POST","/v1/site/heartbeat","",ts,otherNonce,body,"site-key",secret);
        assertEquals(HmacRequestVerifier.Result.INVALID,verifier.verifyAndConsume("POST","/v1/site/heartbeat","",ts,HmacSignature.newNonce(),body,"site-key",bad,now));
    }
}
