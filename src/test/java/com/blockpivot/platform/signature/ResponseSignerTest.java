package com.blockpivot.platform.signature;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ResponseSignerTest {
    @Test void bindsStatusBodyNonceAndServerTime() {
        byte[] key=new byte[32];java.util.Arrays.fill(key,(byte)5);var signer=new ResponseSigner(key);String nonce=HmacSignature.newNonce();byte[] body="{\"status\":\"active\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8);long now=1_800_000_000L;String signature=signer.sign(200,body,nonce,now);
        assertTrue(signer.verify(200,body,nonce,now,signature));
        assertFalse(signer.verify(201,body,nonce,now,signature));
        assertFalse(signer.verify(200,"{}".getBytes(java.nio.charset.StandardCharsets.UTF_8),nonce,now,signature));
        assertFalse(signer.verify(200,body,HmacSignature.newNonce(),now,signature));
        assertFalse(signer.verify(200,body,nonce,now+1,signature));
        assertFalse(signer.verify(200,body,nonce,now,signature,now+301));
        assertFalse(signer.verify(200,body,"AAAAAAAAAAAAAAAAAAAAAA",now,signature));
        assertFalse(signer.verify(200,body,nonce,now,signature+"="));
    }

    /**
     * The predicate a server must consult before calling {@code sign}. Signing rejects non-canonical
     * nonces with an unchecked exception, and an exception that escapes an HTTP handler resets the
     * connection instead of returning a response - so anything fed from a header needs this test first.
     */
    @Test void signableNoncePredicateMatchesWhatSignRejects() {
        byte[] key=new byte[32];java.util.Arrays.fill(key,(byte)5);var signer=new ResponseSigner(key);
        String canonical=HmacSignature.newNonce();
        assertTrue(ResponseSigner.isSignableNonce(canonical),"client-generated nonce must be signable");
        String padded=java.util.Base64.getUrlEncoder().encodeToString(new byte[16]);
        String fifteenBytes=java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[15]);
        for(String bad:new String[]{null,"","short",canonical+"=",padded,fifteenBytes,"AAAAAAAAAAAAAAAAAAAA=="}){
            assertFalse(ResponseSigner.isSignableNonce(bad),"predicate must reject: "+bad);
            assertThrows(IllegalArgumentException.class,
                ()->{signer.sign(200,new byte[0],bad,1_800_000_000L);},"sign must reject: "+bad);
        }
    }
}
