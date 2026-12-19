package com.blockpivot.platform.security;

import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class SessionTokensTest {
    @Test void validatesMacExpiryAndAuthVersion() throws Exception {
        byte[] key=new byte[32];java.util.Arrays.fill(key,(byte)6);var sessions=new SessionTokens("s1",key,Duration.ofMinutes(10));UUID account=UUID.randomUUID();Instant now=Instant.parse("2026-12-16T00:00:00Z");
        String token=sessions.issue(account,7,now);var lookup=(SessionTokens.AuthVersionLookup)id->id.equals(account)?7:0;
        assertEquals(account,sessions.verify(token,now.plusSeconds(1),lookup).accountId());
        assertNull(sessions.verify(token+"x",now.plusSeconds(1),lookup));
        assertNull(sessions.verify(token,now.plusSeconds(1),id->8));
        assertNull(sessions.verify(token,now.plus(Duration.ofMinutes(11)),lookup));
        byte[] raw=java.util.Base64.getUrlDecoder().decode(token.substring(0,token.indexOf('.')));String[] p=new String(raw,java.nio.charset.StandardCharsets.UTF_8).split("\\n");p[4]=Long.toString(Long.parseLong(p[4])+1);String modified=java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(String.join("\\n",p).getBytes(java.nio.charset.StandardCharsets.UTF_8));assertNull(sessions.verify(modified+"."+token.substring(token.indexOf('.')+1),now.plusSeconds(1),lookup));
    }
    @Test void rejectsInvalidConfiguration() {
        assertThrows(IllegalArgumentException.class,()->new SessionTokens("bad key",new byte[32],Duration.ofMinutes(1)));
        assertThrows(IllegalArgumentException.class,()->new SessionTokens("k1",new byte[16],Duration.ofMinutes(1)));
        assertThrows(IllegalArgumentException.class,()->new SessionTokens("k1",new byte[32],Duration.ofMinutes(16)));
    }
}
