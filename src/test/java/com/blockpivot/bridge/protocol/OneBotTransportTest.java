package com.blockpivot.bridge.protocol;

import org.junit.jupiter.api.Test;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import static org.junit.jupiter.api.Assertions.*;

class OneBotTransportTest {
    @Test void postReportCarriesSelfIdAndSignatureOnlyWithSecret() {
        var signed = new OneBotHttpPostReporter("s3cret".getBytes());
        var unsigned = new OneBotHttpPostReporter(null);
        var report = signed.prepare(12345L, "{\"post_type\":\"message\"}");
        assertEquals("12345", report.headers().get("X-Self-ID"));
        assertTrue(report.headers().get("X-Signature").startsWith("sha1="));
        assertTrue(signed.signatureEnabled());
        var bare = unsigned.prepare(12345L, "{}");
        assertFalse(bare.headers().containsKey("X-Signature"));
        assertEquals("false", bare.headers().get("X-BotPivot-Signature-Enabled"));
    }

    @Test void quickActionParsingCoversAsyncReplyAndNone() {
        assertTrue(OneBotHttpPostReporter.parseQuickAction("{\"async\":true}").async());
        var reply = OneBotHttpPostReporter.parseQuickAction("{\"reply\":\"ok\",\"auto_escape\":false}");
        assertEquals("ok", reply.reply());
        assertEquals(Boolean.FALSE, reply.autoEscape());
        assertFalse(OneBotHttpPostReporter.parseQuickAction("").async());
        assertNull(OneBotHttpPostReporter.parseQuickAction("{}").reply());
        // 转义字符串字段
        assertEquals("a\"b", OneBotHttpPostReporter.extractJsonStringField("{\"reply\":\"a\\\"b\"}", "reply"));
    }

    @Test void echoPairsRequestWithResponseAndTimesOut() throws Exception {
        var router = new OneBotActionRouter(50);
        var future = router.register("echo-1");
        assertThrows(IllegalStateException.class, () -> router.register("echo-1"),
            "the same echo cannot be in flight twice");
        assertFalse(router.complete(OneBotActionResponse.ok("other-echo", null)), "unmatched response is dropped");
        assertTrue(router.complete(OneBotActionResponse.ok("echo-1", "data")));
        assertEquals("data", future.get().data());
        var again = router.register("echo-1");
        assertTrue(router.complete(OneBotActionResponse.ok("echo-1", "second")));
        assertEquals("second", again.get().data(), "a completed echo may be reused");
    }

    @Test void awaitTimesOutAndReleasesTheEcho() {
        var router = new OneBotActionRouter(30);
        router.register("slow");
        assertThrows(TimeoutException.class, () -> router.await("slow"));
        assertEquals(0, router.inFlightCount(), "timed-out echo is released for reuse");
    }

    @Test void closeFailsAllInFlightRequests() throws Exception {
        var router = new OneBotActionRouter(1000);
        var future = router.register("pending");
        router.close();
        assertEquals(12001, future.get().retcode());
    }

    @Test void actionRecordValidatesRequiredFields() {
        assertThrows(NullPointerException.class, () -> new OneBotAction(null, Map.of(), "e"));
        assertThrows(IllegalArgumentException.class, () -> new OneBotAction("send_group_msg", Map.of(), " "));
        var action = new OneBotAction("send_group_msg", Map.of("group_id", 1), "echo-x");
        assertEquals("send_group_msg", action.action());
    }
}
