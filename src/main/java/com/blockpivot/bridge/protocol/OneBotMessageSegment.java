package com.blockpivot.bridge.protocol;

import java.util.Map;
import java.util.Objects;

public record OneBotMessageSegment(String type, Map<String, Object> data) {
    public OneBotMessageSegment {
        Objects.requireNonNull(type, "type");
        data = Map.copyOf(Objects.requireNonNull(data, "data"));
        if (type.isBlank()) throw new IllegalArgumentException("segment type is blank");
    }
}
