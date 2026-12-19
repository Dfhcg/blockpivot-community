package com.blockpivot.platform.bot;

import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Objects;

/**
 * Official QQ bot webhook crypto: op=13 handshake signs plain_token with the Ed25519 key
 * seeded from the bot secret; event callbacks verify the platform signature with the
 * platform public key configured via {@link #setPlatformKey(byte[])}.
 */
public final class WebhookVerifier {
    private static final byte[] PKCS8_ED25519_PREFIX = hex(
        "302e020100300506032b657004220420");

    private final byte[] seed;
    private volatile PublicKey platformKey;

    public WebhookVerifier(byte[] botSecret) {
        Objects.requireNonNull(botSecret, "botSecret");
        if (botSecret.length == 0) throw new IllegalArgumentException("bot secret is empty");
        this.seed = seed32(botSecret);
    }

    public void setPlatformKey(byte[] spkiDer) {
        try {
            this.platformKey = KeyFactory.getInstance("Ed25519")
                .generatePublic(new X509EncodedKeySpec(Objects.requireNonNull(spkiDer, "spkiDer").clone()));
        } catch (java.security.GeneralSecurityException invalid) {
            throw new IllegalArgumentException("invalid ed25519 public key", invalid);
        }
    }

    /** op=13: sign plain_token with the bot-secret-seeded key; return the hex signature. */
    public String answerValidation(String plainToken) {
        Objects.requireNonNull(plainToken, "plainToken");
        if (plainToken.isBlank() || plainToken.length() > 128) throw new IllegalArgumentException("invalid plain token");
        try {
            byte[] pkcs8 = new byte[PKCS8_ED25519_PREFIX.length + seed.length];
            System.arraycopy(PKCS8_ED25519_PREFIX, 0, pkcs8, 0, PKCS8_ED25519_PREFIX.length);
            System.arraycopy(seed, 0, pkcs8, PKCS8_ED25519_PREFIX.length, seed.length);
            PrivateKey key = KeyFactory.getInstance("Ed25519").generatePrivate(new PKCS8EncodedKeySpec(pkcs8));
            Signature signer = Signature.getInstance("Ed25519");
            signer.initSign(key);
            signer.update(plainToken.getBytes(StandardCharsets.UTF_8));
            return hex(signer.sign());
        } catch (java.security.GeneralSecurityException failed) {
            throw new IllegalStateException(failed);
        }
    }

    /** Event callback: Ed25519 over timestamp + body, hex signature, platform key required. */
    public boolean verify(String signatureHex, String timestamp, String body) {
        Objects.requireNonNull(signatureHex, "signatureHex");
        Objects.requireNonNull(timestamp, "timestamp");
        Objects.requireNonNull(body, "body");
        PublicKey key = platformKey;
        if (key == null || signatureHex.length() != 128) return false;
        byte[] sig;
        try {
            sig = hex(signatureHex);
        } catch (NumberFormatException bad) {
            return false;
        }
        try {
            Signature verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(key);
            verifier.update(timestamp.getBytes(StandardCharsets.UTF_8));
            verifier.update(body.getBytes(StandardCharsets.UTF_8));
            return verifier.verify(sig);
        } catch (java.security.GeneralSecurityException failed) {
            return false;
        }
    }

    private static byte[] seed32(byte[] secret) {
        if (secret.length == 32) return secret.clone();
        try {
            return MessageDigest.getInstance("SHA-256").digest(secret);
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static byte[] hex(String value) {
        byte[] out = new byte[value.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int high = Character.digit(value.charAt(2 * i), 16);
            int low = Character.digit(value.charAt(2 * i + 1), 16);
            if (high < 0 || low < 0) throw new NumberFormatException("bad hex");
            out[i] = (byte) ((high << 4) | low);
        }
        return out;
    }

    private static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) out.append(Character.forDigit((b >> 4) & 0xf, 16)).append(Character.forDigit(b & 0xf, 16));
        return out.toString();
    }
}
