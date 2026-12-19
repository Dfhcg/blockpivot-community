package com.blockpivot.bridge.protocol;

import java.util.Map;
import java.util.Objects;

public record OneBotAction(String action, Map<String, Object> params, String echo) {
    public OneBotAction {
        Objects.requireNonNull(action, "action");
        params = Map.copyOf(Objects.requireNonNull(params, "params"));
        Objects.requireNonNull(echo, "echo");
        if (action.isBlank() || echo.isBlank()) throw new IllegalArgumentException("action and echo are required");
    }
}
