package com.blockpivot.bridge.protocol;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * HTTP POST 上报的请求构造与快速操作解析（专业版+）。
 *
 * <p>本类只产出"该发什么"（URL、头、正文）与"该怎么读响应"（快速操作），
 * 不做真实网络 IO——传输由部署侧的 HTTP 客户端承担，便于测试与替换。
 * 请求头 X-Self-ID 必须与正文 self_id 一致；配了 secret 时带 X-Signature。
 */
public final class OneBotHttpPostReporter {

    private final byte[] secret; // 可为 null：未配置时不签名

    public OneBotHttpPostReporter(byte[] secret) {
        this.secret = secret == null ? null : secret.clone();
    }

    public boolean signatureEnabled() {
        return secret != null;
    }

    /** 构造一次上报：返回头集合与 JSON 正文（由调用方用 Jackson 序列化事件对象）。 */
    public Report prepare(long selfId, String eventJson) {
        Objects.requireNonNull(eventJson, "eventJson");
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/json");
        headers.put("X-Self-ID", Long.toString(selfId));
        headers.put("X-BotPivot-Signature-Enabled", Boolean.toString(signatureEnabled()));
        if (secret != null) {
            headers.put("X-Signature", "sha1=" + hmacSha1(eventJson));
        }
        return new Report(headers, eventJson);
    }

    /** 校验快速操作响应：正文形如 {"async":true} 或 {"reply":"...","auto_escape":false}。 */
    public static QuickAction parseQuickAction(String responseBody) {
        if (responseBody == null || responseBody.isBlank()) {
            return QuickAction.none();
        }
        String trimmed = responseBody.trim();
        if (trimmed.contains("\"async\"") && trimmed.contains("true")) {
            return new QuickAction(true, null, null);
        }
        if (trimmed.contains("\"reply\"")) {
            String reply = extractJsonStringField(trimmed, "reply");
            Boolean autoEscape = extractJsonBoolField(trimmed, "auto_escape");
            return new QuickAction(false, reply, autoEscape);
        }
        return QuickAction.none();
    }

    static String extractJsonStringField(String json, String field) {
        String needle = "\"" + field + "\"";
        int at = json.indexOf(needle);
        if (at < 0) return null;
        int colon = json.indexOf(':', at + needle.length());
        if (colon < 0) return null;
        int open = json.indexOf('"', colon + 1);
        if (open < 0) return null;
        StringBuilder value = new StringBuilder();
        for (int i = open + 1; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '\\') {
                if (i + 1 >= json.length()) return null;
                char next = json.charAt(++i);
                value.append(switch (next) {
                    case 'n' -> '\n';
                    case 't' -> '\t';
                    case 'r' -> '\r';
                    case '"' -> '"';
                    case '\\' -> '\\';
                    default -> next;
                });
                continue;
            }
            if (c == '"') return value.toString();
            value.append(c);
        }
        return null;
    }

    static Boolean extractJsonBoolField(String json, String field) {
        String needle = "\"" + field + "\"";
        int at = json.indexOf(needle);
        if (at < 0) return null;
        int colon = json.indexOf(':', at + needle.length());
        if (colon < 0) return null;
        String rest = json.substring(colon + 1).trim();
        if (rest.startsWith("true")) return Boolean.TRUE;
        if (rest.startsWith("false")) return Boolean.FALSE;
        return null;
    }

    private String hmacSha1(String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(secret, "HmacSHA1"));
            return Base64.getEncoder().encodeToString(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public record Report(Map<String, String> headers, String bodyJson) {}

    public record QuickAction(boolean async, String reply, Boolean autoEscape) {
        static QuickAction none() {
            return new QuickAction(false, null, null);
        }
    }
}
