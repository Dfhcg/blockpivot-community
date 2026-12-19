package com.blockpivot.daemon.security;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OutputRedactorTest {
    @Test void redactsCommonCredentialPatterns() {
        assertEquals("token=[redacted] ok", OutputRedactor.redact("token=abc123 ok"));
        assertEquals("password=[redacted]", OutputRedactor.redact("password=Sup3rSecret"));
        assertEquals("X-BP-Daemon-Key: [redacted]", OutputRedactor.redact("X-BP-Daemon-Key: abcdef"));
        assertEquals("Authorization: Bearer [redacted]", OutputRedactor.redact("Authorization: Bearer abcdef"));
        assertEquals("no secrets", OutputRedactor.redact("no secrets"));
    }
}
