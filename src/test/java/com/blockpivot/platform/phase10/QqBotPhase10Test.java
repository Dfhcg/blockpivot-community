package com.blockpivot.platform.phase10;

import com.blockpivot.platform.bot.QqBotCredentials;
import com.blockpivot.platform.bot.WebhookVerifier;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Duration;
import java.time.Instant;
import static org.junit.jupiter.api.Assertions.*;

class QqBotPhase10Test {
    @Test void tokenRefreshesOnlyInFinalWindow() {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        int[] refreshes = {0};
        var credentials = new QqBotCredentials("app-1", (ignored, ignoredNow) -> {
            refreshes[0]++;
            return new QqBotCredentials.Refreshed("token-" + refreshes[0], 7200);
        });
        assertEquals("token-1", credentials.usableToken(now));
        assertEquals("token-1", credentials.usableToken(now.plusSeconds(3600)));
        assertEquals(1, refreshes[0]);
        Instant insideWindow = now.plusSeconds(7200 - 30);
        assertEquals("token-1", credentials.usableToken(insideWindow.minusSeconds(1)));
        assertEquals("token-1", credentials.usableToken(insideWindow),
            "the old token stays valid through the final window; refresh happens at expiry");
        assertTrue(credentials.oldTokenStillValidInWindow(insideWindow));
        assertEquals("token-2", credentials.usableToken(now.plusSeconds(7200)));
    }

    @Test void op13AnswerIsStableAndCallbackVerifiesWithPlatformKey() throws Exception {
        var verifier = new WebhookVerifier("bot-secret-0123456789abcdef".getBytes(StandardCharsets.UTF_8));
        String answer1 = verifier.answerValidation("plain-token-123");
        String answer2 = verifier.answerValidation("plain-token-123");
        assertEquals(128, answer1.length());
        assertEquals(answer1, answer2);

        KeyPairGenerator generator = KeyPairGenerator.getInstance("Ed25519");
        KeyPair pair = generator.generateKeyPair();
        verifier.setPlatformKey(pair.getPublic().getEncoded());
        String timestamp = "1767225600";
        String body = "{\"op\":0}";
        Signature signer = Signature.getInstance("Ed25519");
        signer.initSign(pair.getPrivate());
        signer.update(timestamp.getBytes(StandardCharsets.UTF_8));
        signer.update(body.getBytes(StandardCharsets.UTF_8));
        String signature = java.util.HexFormat.of().formatHex(signer.sign());
        assertTrue(verifier.verify(signature, timestamp, body));
        assertFalse(verifier.verify(signature, timestamp + "9", body));
        assertFalse(verifier.verify("zz".repeat(64), timestamp, body));
        var noKey = new WebhookVerifier("other-secret-0123456789abcdef".getBytes(StandardCharsets.UTF_8));
        assertFalse(noKey.verify(signature, timestamp, body));
    }
}
