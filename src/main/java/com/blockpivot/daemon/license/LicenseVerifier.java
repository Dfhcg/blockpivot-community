package com.blockpivot.daemon.license;

import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.time.Clock;
import java.time.Instant;
import java.util.Objects;

/**
 * 用内嵌的 Ed25519 公钥离线验证激活码。失败一律返回 Result 而非抛异常，
 * 便于 HTTP 层把原因透传给用户。
 */
public final class LicenseVerifier {

    private final PublicKey publicKey;
    private final Clock clock;

    public LicenseVerifier(byte[] spkiDer) {
        this(spkiDer, Clock.systemUTC());
    }

    public LicenseVerifier(byte[] spkiDer, Clock clock) {
        Objects.requireNonNull(spkiDer, "spkiDer");
        this.clock = Objects.requireNonNull(clock, "clock");
        try {
            this.publicKey = KeyFactory.getInstance("Ed25519")
                .generatePublic(new X509EncodedKeySpec(spkiDer.clone()));
        } catch (java.security.GeneralSecurityException invalid) {
            throw new IllegalArgumentException("invalid Ed25519 public key", invalid);
        }
    }

    public Result verify(String rawCode) {
        Instant now = clock.instant();
        if (rawCode == null || rawCode.isBlank()) return Result.fail("激活码为空");
        String trimmed = rawCode.trim();
        if (!trimmed.startsWith("BP1-")) return Result.fail("激活码格式不正确（应以 BP1- 开头）");
        String body = trimmed.substring("BP1-".length());
        int dot = body.indexOf('.');
        if (dot <= 0 || dot >= body.length() - 1) return Result.fail("激活码格式不正确（缺少签名段）");

        String payloadText;
        byte[] signature;
        try {
            payloadText = new String(LicenseCode.unb64(body.substring(0, dot)), StandardCharsets.UTF_8);
            signature = LicenseCode.unb64(body.substring(dot + 1));
        } catch (IllegalArgumentException bad) {
            return Result.fail("激活码格式不正确（base64 解码失败）");
        }

        try {
            Signature verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(publicKey);
            verifier.update(payloadText.getBytes(StandardCharsets.UTF_8));
            if (!verifier.verify(signature)) {
                return Result.fail("激活码签名无效（可能被篡改或非本产品签发）");
            }
        } catch (java.security.GeneralSecurityException failed) {
            return Result.fail("激活码校验异常");
        }

        LicenseCode parsed;
        try {
            parsed = LicenseCode.parseVerified(trimmed, payloadText);
        } catch (RuntimeException malformed) {
            return Result.fail("激活码内容不完整");
        }
        if (parsed.expired(now)) {
            return Result.fail("激活码已过期（有效期至 " + parsed.expiresAt() + "）");
        }
        return Result.ok(parsed);
    }

    public record Result(boolean valid, String reason, LicenseCode license) {
        static Result ok(LicenseCode license) { return new Result(true, "", license); }
        static Result fail(String reason) { return new Result(false, reason, null); }
    }
}
