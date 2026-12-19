package com.blockpivot.platform.security;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

public final class BindCodeService {
    private static final Duration TTL = Duration.ofMinutes(5);
    private final byte[] secret;
    private final SecureRandom random;
    private final Map<String, BindCode> codes = new ConcurrentHashMap<>();

    public BindCodeService(byte[] secret) {
        this(secret, new SecureRandom());
    }

    BindCodeService(byte[] secret, SecureRandom random) {
        this.secret = Objects.requireNonNull(secret, "secret").clone();
        if (secret.length < 32) throw new IllegalArgumentException("secret must be at least 32 bytes");
        this.random = Objects.requireNonNull(random, "random");
    }

    public String issue(String openId, String instanceId, Instant now) {
        Objects.requireNonNull(openId, "openId");
        Objects.requireNonNull(instanceId, "instanceId");
        Objects.requireNonNull(now, "now");
        byte[] nonceBytes = new byte[18];
        random.nextBytes(nonceBytes);
        String nonce = Base64.getUrlEncoder().withoutPadding().encodeToString(nonceBytes);
        Instant expires = now.plus(TTL);
        String payload = openId + "\n" + instanceId + "\n" + expires.getEpochSecond() + "\n" + nonce;
        String signature = sign(payload);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(payload.getBytes(StandardCharsets.UTF_8))
            + "." + signature;
        codes.put(token, new BindCode(openId, instanceId, expires));
        return token;
    }

    public BindCode consume(String token, Instant now) {
        Objects.requireNonNull(token, "token");
        Objects.requireNonNull(now, "now");
        BindCode code = codes.remove(token);
        if (code == null || !code.expiresAt().isAfter(now)) return null;
        int separator = token.indexOf('.');
        if (separator < 0) return null;
        String payload;
        try {
            payload = new String(Base64.getUrlDecoder().decode(token.substring(0, separator)), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
        byte[] supplied = token.substring(separator + 1).getBytes(StandardCharsets.US_ASCII);
        byte[] expected = sign(payload).getBytes(StandardCharsets.US_ASCII);
        return MessageDigest.isEqual(supplied, expected) ? code : null;
    }

    private String sign(String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public record BindCode(String openId, String instanceId, Instant expiresAt) {}
}
