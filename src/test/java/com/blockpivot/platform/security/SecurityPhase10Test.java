package com.blockpivot.platform.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import static org.junit.jupiter.api.Assertions.*;

class SecurityPhase10Test {
    @TempDir Path temp;

    @Test void virtualIdsAreStableAndInstanceScoped() {
        var one = new VirtualIdRegistry("one");
        var two = new VirtualIdRegistry("two");
        long id = one.idFor("openid-1");
        assertEquals(id, one.idFor("openid-1"));
        assertEquals("openid-1", one.openIdFor(id));
        assertNotEquals(id, two.idFor("openid-1"));
    }

    @Test void bindCodeIsSignedExpiringAndOneTime() {
        var service = new BindCodeService(new byte[32]);
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        String token = service.issue("openid", "instance", now);
        assertEquals("openid", service.consume(token, now.plusSeconds(30)).openId());
        assertNull(service.consume(token, now.plusSeconds(30)));
        String expired = service.issue("openid", "instance", now);
        assertNull(service.consume(expired, now.plusSeconds(301)));
    }

    @Test void safePathRejectsTraversalAndSymlinks() throws Exception {
        var resolver = new SafePathResolver(temp.resolve("root"));
        assertEquals(resolver.root().resolve("world.dat"), resolver.resolve("world.dat"));
        assertThrows(IllegalArgumentException.class, () -> resolver.resolve("../outside"));
        Path outside = temp.resolve("outside");
        Files.createDirectories(outside);
        try {
            Files.createSymbolicLink(resolver.root().resolve("link"), outside);
            assertThrows(IllegalArgumentException.class, () -> resolver.resolve("link"));
        } catch (UnsupportedOperationException | java.io.IOException ignored) {
            // Symlink creation may be unavailable on the host; traversal checks above still apply.
        }
    }
}
