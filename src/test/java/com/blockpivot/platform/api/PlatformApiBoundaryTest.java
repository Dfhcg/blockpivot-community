package com.blockpivot.platform.api;

import com.blockpivot.platform.security.PlatformRbac;
import com.blockpivot.platform.signature.HmacRequestVerifier;
import com.blockpivot.platform.signature.HmacSignature;
import com.blockpivot.platform.signature.NonceStore;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class PlatformApiBoundaryTest {
    @Test void verifiesSignatureBeforeEnforcingPrincipalAndPermission() throws Exception {
        byte[] key=new byte[32];java.util.Arrays.fill(key,(byte)4);long ts=1_800_000_000L;Instant now=Instant.ofEpochSecond(ts);
        UUID site=UUID.randomUUID(),account=UUID.randomUUID();
        var verifier=new HmacRequestVerifier(id->key.clone(),HmacRequestVerifier.inMemory(new NonceStore(Duration.ofMinutes(10))));
        var boundary=new PlatformApiBoundary(verifier);
        byte[] body="{}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        String nonce=HmacSignature.newNonce();String sig=HmacSignature.sign("GET","/v1/site/subscription","",ts,nonce,body,"k-site",key);
        var req=new PlatformApiBoundary.SignedRequest("GET","/v1/site/subscription","",ts,nonce,body,"k-site",sig);
        var principal=new PlatformRbac.Principal(account,true,Set.of(new PlatformRbac.Grant(PlatformRbac.Role.SITE_VIEWER,site,null)));
        var auth=boundary.authenticateAndAuthorize(req,account.toString(),principal,site,PlatformRbac.Permission.SUBSCRIPTION_READ,now);
        assertEquals(account,auth.principal().accountId());
        assertEquals(PlatformApiBoundary.Denial.REPLAY,assertThrows(PlatformApiBoundary.BoundaryException.class,()->boundary.authenticateAndAuthorize(req,account.toString(),principal,site,PlatformRbac.Permission.SUBSCRIPTION_READ,now)).denial());

        String nonce2=HmacSignature.newNonce();String sig2=HmacSignature.sign("POST","/v1/cards/issue","",ts,nonce2,body,"k-site",key);
        var denied=new PlatformApiBoundary.SignedRequest("POST","/v1/cards/issue","",ts,nonce2,body,"k-site",sig2);
        assertEquals(PlatformApiBoundary.Denial.AUTHORIZATION,assertThrows(PlatformApiBoundary.BoundaryException.class,()->boundary.authenticateAndAuthorize(denied,account.toString(),principal,site,PlatformRbac.Permission.CARD_ISSUE,now)).denial());
        String nonce3=HmacSignature.newNonce();String sig3=HmacSignature.sign("GET","/v1/site/subscription","",ts,nonce3,body,"k-site",key);
        var badPrincipal=new PlatformRbac.Principal(UUID.randomUUID(),true,Set.of(new PlatformRbac.Grant(PlatformRbac.Role.SITE_ADMIN,site,null)));
        var bad=new PlatformApiBoundary.SignedRequest("GET","/v1/site/subscription","",ts,nonce3,body,"k-site",sig3);
        assertEquals(PlatformApiBoundary.Denial.AUTHENTICATION,assertThrows(PlatformApiBoundary.BoundaryException.class,()->boundary.authenticateAndAuthorize(bad,account.toString(),badPrincipal,site,PlatformRbac.Permission.SUBSCRIPTION_READ,now)).denial());
    }
}
