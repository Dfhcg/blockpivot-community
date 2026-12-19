package com.blockpivot.bridge.protocol;

import java.util.Map;
import java.util.StringJoiner;

public final class CqCodeFormatter {
    private CqCodeFormatter() {}

    public static String format(OneBotMessageSegment segment) {
        if (segment.type().equals("text")) return escape(String.valueOf(segment.data().getOrDefault("text", "")));
        StringJoiner fields = new StringJoiner(",");
        segment.data().forEach((key, value) -> fields.add(key + "=" + escape(String.valueOf(value))));
        return "[CQ:" + segment.type() + (segment.data().isEmpty() ? "" : "," + fields) + "]";
    }

    public static String escape(String value) {
        return value.replace("&", "&amp;").replace("[", "&#91;").replace("]", "&#93;").replace(",", "&#44;");
    }
}
