package com.blockpivot.bridge.protocol;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public final class OneBotEventMapper {
    public enum OfficialEvent { GROUP_AT_MESSAGE_CREATE, C2C_MESSAGE_CREATE, GROUP_MEMBER_CHANGE, LIFECYCLE, HEARTBEAT }

    public record Event(String postType, String messageType, long time, long selfId,
                       List<OneBotMessageSegment> message, String rawMessage,
                       Map<String, Object> extra) {
        public Event {
            Objects.requireNonNull(postType, "postType");
            message = List.copyOf(message);
            extra = Map.copyOf(extra);
        }
    }

    public Event map(OfficialEvent type, String appId, long selfId, Instant timestamp,
                     List<OneBotMessageSegment> segments, Map<String, Object> extra) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(appId, "appId");
        Objects.requireNonNull(timestamp, "timestamp");
        Objects.requireNonNull(segments, "segments");
        String postType;
        String messageType = null;
        switch (type) {
            case GROUP_AT_MESSAGE_CREATE -> { postType = "message"; messageType = "group"; }
            case C2C_MESSAGE_CREATE -> { postType = "message"; messageType = "private"; }
            case GROUP_MEMBER_CHANGE -> postType = "notice";
            case LIFECYCLE, HEARTBEAT -> postType = "meta_event";
            default -> throw new IllegalStateException("unsupported event");
        }
        return new Event(postType, messageType, timestamp.getEpochSecond(), selfId, segments,
            rawMessage(segments), extra == null ? Map.of() : extra);
    }

    private static String rawMessage(List<OneBotMessageSegment> segments) {
        StringBuilder raw = new StringBuilder();
        for (OneBotMessageSegment segment : segments) {
            Object text = segment.data().get("text");
            if (segment.type().equals("text") && text != null) raw.append(text);
            else raw.append("[CQ:").append(segment.type()).append(",data=")
                .append(segment.data()).append(']');
        }
        return raw.toString();
    }
}
