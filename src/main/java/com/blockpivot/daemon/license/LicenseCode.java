package com.blockpivot.daemon.license;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Locale;
import java.util.Objects;

/**
 * 激活码的编解码。格式（单行，便于粘贴）：
 *
 *   BP1-&lt;base64url(payload)&gt;.&lt;base64url(ed25519 signature)&gt;
 *
 * payload 是紧凑的 key=value（| 分隔）：
 *   code=批次卡号|plan=pro|seats=8|expires=2027-01-01T00:00:00Z|issued=2026-12-26T00:00:00Z|nonce=xxxx
 *
 * 厂商用私钥对 payload 的 UTF-8 字节做 Ed25519 签名；daemon 用内嵌公钥验证。
 * 全程离线，无需数据库、无需联网。验证只看签名与有效期，不信任 payload 里的任何
 * 未签名数据（签名覆盖了整个 payload）。
 */
public record LicenseCode(String code, String plan, int seats, Instant expiresAt, Instant issuedAt, String nonce, String raw) {

    public LicenseCode {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(expiresAt, "expiresAt");
        Objects.requireNonNull(issuedAt, "issuedAt");
        Objects.requireNonNull(nonce, "nonce");
    }

    public boolean expired(Instant now) {
        return !expiresAt.isAfter(now);
    }

    /** 渲染回可展示的激活码串（校验通过后用于写入本地）。 */
    public String display() {
        return raw;
    }

    static String encodePayload(String code, String plan, int seats, Instant expiresAt, Instant issuedAt, String nonce) {
        return "code=" + code
            + "|plan=" + plan.toLowerCase(Locale.ROOT)
            + "|seats=" + seats
            + "|expires=" + expiresAt
            + "|issued=" + issuedAt
            + "|nonce=" + nonce;
    }

    /** 从已验证的原始串还原：拆 payload 与签名，解析字段。 */
    static LicenseCode parseVerified(String raw, String payloadText) {
        String code = "", plan = "free", nonce = "";
        int seats = 1;
        Instant expires = Instant.EPOCH, issued = Instant.EPOCH;
        for (String pair : payloadText.split("\\|")) {
            int at = pair.indexOf('=');
            if (at < 0) continue;
            String key = pair.substring(0, at);
            String value = pair.substring(at + 1);
            switch (key) {
                case "code" -> code = value;
                case "plan" -> plan = value;
                case "seats" -> seats = Integer.parseInt(value.trim());
                case "expires" -> expires = Instant.parse(value.trim());
                case "issued" -> issued = Instant.parse(value.trim());
                case "nonce" -> nonce = value;
                default -> { /* 未知字段忽略但不影响签名校验 */ }
            }
        }
        return new LicenseCode(code, plan, seats, expires, issued, nonce, raw);
    }

    static String b64(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static byte[] unb64(String value) {
        return Base64.getUrlDecoder().decode(value);
    }

    static byte[] utf8(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
