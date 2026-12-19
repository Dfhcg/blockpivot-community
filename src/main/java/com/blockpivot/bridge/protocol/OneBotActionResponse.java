package com.blockpivot.bridge.protocol;

import java.util.Map;
import java.util.Objects;

public record OneBotActionResponse(String status, int retcode, String data, String echo) {
    public OneBotActionResponse {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(echo, "echo");
    }

    public static OneBotActionResponse ok(String echo, String data) {
        return new OneBotActionResponse("ok", 0, data, echo);
    }

    public static OneBotActionResponse failed(String echo, int retcode) {
        return new OneBotActionResponse("failed", retcode, null, echo);
    }
}
