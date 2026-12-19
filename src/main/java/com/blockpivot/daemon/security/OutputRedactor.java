package com.blockpivot.daemon.security;

import java.util.regex.Pattern;

/** Best-effort redaction of common secret-bearing tokens in console output before storage. */
public final class OutputRedactor {
    /**
     * Value pattern shared by all rules: a JSON quoted string, or a bare run of non-delimiter
     * characters. The quoted alternative is listed first so JSON-style output is redacted too;
     * without it {@code {"password":"hunter2"}} kept its value because the bare run stopped at the
     * opening quote and matched nothing.
     */
    private static final String VALUE="(\"(?:[^\"\\\\]|\\\\.)*\"|'[^']*'|[^\\s,;\"']+)";
    /**
     * Header-style keys are matched anywhere they appear, since they are unambiguous secret names.
     * Bracket context ({@code {"key":}) is allowed between the key and its separator.
     */
    private static final Pattern[] PATTERNS = {
        // The optional leading quote is captured into $1 so a redacted JSON value keeps valid
        // quoting: {"key":"secret"} must become {"key":"[redacted]"}, not {"key":[redacted]}.
        Pattern.compile("(?i)(X-BP-Daemon-Key[\"']?\\s*[:=]\\s*\\\"?)"+VALUE),
        Pattern.compile("(?i)(X-BP-Approval-Proof[\"']?\\s*[:=]\\s*\\\"?)"+VALUE),
        Pattern.compile("(?i)(Authorization[\"']?\\s*[:=]\\s*\\\"?(?:Bearer\\s+)?)"+VALUE),
        // Short generic words must not match inside a longer identifier, otherwise ordinary log
        // text ("postcard=hello", "discard=3") is destroyed. Long unambiguous names keep the
        // permissive form so they still match JSON keys.
        Pattern.compile("(?i)((?<![A-Za-z0-9])(?:password|passwd|pwd)[\"']?\\s*[:=]\\s*\\\"?)"+VALUE),
        Pattern.compile("(?i)((?<![A-Za-z0-9])(?:token|secret|api[_-]?key|card|cardcode|card_code)[\"']?\\s*[:=]\\s*\\\"?)"+VALUE)
    };
    private OutputRedactor() { }

    public static String redact(String line) {
        if (line == null || line.isEmpty()) return line == null ? "" : line;
        String out = line;
        for (Pattern pattern : PATTERNS) {
            out = pattern.matcher(out).replaceAll("$1[redacted]");
        }
        return out;
    }
}
