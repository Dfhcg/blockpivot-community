package com.blockpivot.bridge.protocol;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class OneBotPhase10SecondTest {
    @Test void fileInfoExpiresEarlyBySixtySeconds() {
        var cache = new OneBotRichMediaCache();
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        cache.store("img-1", "file-info-1", now.plusSeconds(3600));
        assertEquals("file-info-1", cache.lookup("img-1", now.plusSeconds(3539)));
        assertNull(cache.lookup("img-1", now.plusSeconds(3541)));
        assertNull(cache.lookup("img-1", now));
    }

    @Test void unknownSegmentsDegradeToTextWithSummary() {
        var downgrader = new OneBotSegmentDowngrader();
        var result = downgrader.downgrade(List.of(
            new OneBotMessageSegment("text", Map.of("text", "hi")),
            new OneBotMessageSegment("json_bubble", Map.of("payload", "x".repeat(200)))), 2);
        assertEquals(2, result.segments().size());
        assertEquals(1, result.degradedCount());
        assertEquals("text", result.segments().get(1).type());
        assertTrue(result.segments().get(1).data().get("text").toString().contains("json_bubble"));
        assertTrue(result.segments().get(1).data().get("text").toString().endsWith("...]"));
        var nested = downgrader.downgrade(List.of(new OneBotMessageSegment("deep", Map.of("d", "1"))), 0);
        assertEquals(1, nested.degradedCount());
    }
}
