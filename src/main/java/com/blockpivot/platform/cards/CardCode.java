package com.blockpivot.platform.cards;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Card code generation, normalization and hashing per phase 1 section 4. */
public final class CardCode {
    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final int ALPHABET_SIZE = ALPHABET.length();
    private static final int TOTAL = 24;
    private static final SecureRandom RNG = new SecureRandom();
    private CardCode() { }

    /** Generates 24 uniform characters using rejection sampling to avoid modulo bias. */
    public static String generate() {
        char[] out = new char[TOTAL];
        int i = 0, limit = 256 - (256 % ALPHABET_SIZE);
        byte[] buf = new byte[64];
        try {
            while (i < TOTAL) {
                RNG.nextBytes(buf);
                for (byte b : buf) {
                    int v = b & 0xff;
                    if (v < limit) out[i++] = ALPHABET.charAt(v % ALPHABET_SIZE);
                    if (i == TOTAL) break;
                }
            }
        } finally { java.util.Arrays.fill(buf, (byte) 0); }
        String raw = new String(out);
        java.util.Arrays.fill(out, '\0');
        return raw.substring(0, 6) + "-" + raw.substring(6, 12) + "-" + raw.substring(12, 18) + "-" + raw.substring(18, 24);
    }

    /** Accept only canonical grouping or the documented unhyphenated form. */
    public static String normalize(String input) {
        if (input == null || input.length() > 64) throw new IllegalArgumentException("Invalid card code");
        String normalized;
        if (input.length() == 27) {
            if (input.charAt(6) != '-' || input.charAt(13) != '-' || input.charAt(20) != '-') throw new IllegalArgumentException("Invalid card grouping");
            normalized = input.substring(0, 6) + input.substring(7, 13) + input.substring(14, 20) + input.substring(21);
        } else if (input.length() == TOTAL) normalized = input;
        else throw new IllegalArgumentException("Invalid card code length");
        normalized = normalized.toUpperCase(java.util.Locale.ROOT);
        for (int i = 0; i < normalized.length(); i++) if (ALPHABET.indexOf(normalized.charAt(i)) < 0) throw new IllegalArgumentException("Invalid card code character");
        return normalized;
    }

    public static String prefix(String code) { return normalize(code).substring(0, 4); }
    public static byte[] secretHash(String code, byte[] salt) {
        String normalized = normalize(code);
        if (salt == null || salt.length != 16) throw new IllegalArgumentException("Salt must be exactly 16 bytes");
        try { MessageDigest md = MessageDigest.getInstance("SHA-256"); md.update(salt); return md.digest(normalized.getBytes(StandardCharsets.US_ASCII)); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    public static byte[] lookupDigest(String code, byte[] indexKey) {
        String normalized = normalize(code);
        if (indexKey == null || indexKey.length < 32) throw new IllegalArgumentException("Card index key must be at least 256 bits");
        try { Mac mac = Mac.getInstance("HmacSHA256"); mac.init(new SecretKeySpec(indexKey, "HmacSHA256")); return mac.doFinal(normalized.getBytes(StandardCharsets.US_ASCII)); }
        catch (java.security.GeneralSecurityException e) { throw new IllegalStateException(e); }
    }
    public static boolean constantTimeEquals(byte[] a, byte[] b) { return a != null && b != null && MessageDigest.isEqual(a, b); }
    public static String cardLookupHex(String code, byte[] indexKey) { return java.util.HexFormat.of().formatHex(lookupDigest(code, indexKey)); }
}
