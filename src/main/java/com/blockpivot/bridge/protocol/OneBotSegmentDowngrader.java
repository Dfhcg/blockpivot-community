package com.blockpivot.bridge.protocol;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Unmappable segments degrade to text with the original JSON summary; never silently dropped. */
public final class OneBotSegmentDowngrader {
    public record Degraded(List<OneBotMessageSegment> segments, int degradedCount) {
        public Degraded {
            segments = List.copyOf(segments);
        }
    }

    public Degraded downgrade(List<OneBotMessageSegment> segments, int maxNestingDepth) {
        Objects.requireNonNull(segments, "segments");
        if (maxNestingDepth < 0) throw new IllegalArgumentException("depth must not be negative");
        var output = new java.util.ArrayList<OneBotMessageSegment>();
        int[] degraded = new int[1];
        for (OneBotMessageSegment segment : segments) {
            append(segment, 0, maxNestingDepth, output, degraded);
        }
        return new Degraded(List.copyOf(output), degraded[0]);
    }

    private void append(OneBotMessageSegment segment, int depth, int maxDepth,
                        List<OneBotMessageSegment> output, int[] degraded) {
        if (depth > maxDepth) {
            output.add(text("[unsupported nested segment: " + summarize(segment) + "]"));
            degraded[0]++;
            return;
        }
        switch (segment.type()) {
            case "text", "at", "image", "record", "video", "file", "face", "reply", "ark" -> output.add(segment);
            case "markdown" -> output.add(segment); // commercial tier passthrough; transport gates it
            default -> {
                output.add(text("[unsupported segment type " + segment.type() + ": " + summarize(segment) + "]"));
                degraded[0]++;
            }
        }
    }

    private static OneBotMessageSegment text(String value) {
        return new OneBotMessageSegment("text", Map.of("text", value));
    }

    private static String summarize(OneBotMessageSegment segment) {
        String data = segment.data().toString();
        return data.length() <= 120 ? data : data.substring(0, 117) + "...";
    }
}
