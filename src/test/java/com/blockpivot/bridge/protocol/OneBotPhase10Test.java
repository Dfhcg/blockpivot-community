package com.blockpivot.bridge.protocol;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class OneBotPhase10Test {
    @Test void eventMappingCreatesRequiredFieldsAndEquivalentText() {
        var mapper = new OneBotEventMapper();
        var event = mapper.map(OneBotEventMapper.OfficialEvent.GROUP_AT_MESSAGE_CREATE, "app", 42,
            Instant.parse("2026-01-01T00:00:00Z"),
            List.of(new OneBotMessageSegment("text", Map.of("text", "hello"))), Map.of());
        assertEquals("message", event.postType());
        assertEquals("group", event.messageType());
        assertEquals(42, event.selfId());
        assertEquals("hello", event.rawMessage());
    }

    @Test void dedupAndReplyLimitAreBounded() {
        var now = Instant.parse("2026-01-01T00:00:00Z");
        var dedup = new OfficialMessageDeduplicator();
        assertTrue(dedup.firstDelivery("id", now, now));
        assertFalse(dedup.firstDelivery("id", now, now.plusSeconds(1)));
        var limiter = new RollingReplyLimiter();
        for (int i = 0; i < 5; i++) assertTrue(limiter.allow("group:1", true, false, now.plusSeconds(i)));
        assertFalse(limiter.allow("group:1", true, false, now.plusSeconds(10)));
    }

    @Test void cqFormattingEscapesText() {
        assertEquals("a&#91;b&#93;", CqCodeFormatter.format(new OneBotMessageSegment("text", Map.of("text", "a[b]"))));
    }
}
