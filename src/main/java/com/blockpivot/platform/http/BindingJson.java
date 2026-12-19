package com.blockpivot.platform.http;

import com.blockpivot.platform.json.FlatJson;
import com.blockpivot.platform.sites.SiteBinding;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Parsers for the administrative binding bodies.
 *
 * <p>Every request carries the {@code version} the operator's screen read (except create, which has no
 * prior row). That is not decoration: without it two operators looking at the same page would both be
 * able to change a binding's status, last write wins, and a stale "activate" could land after a revoke.
 * The service turns a mismatch into {@code STALE} and the route into a 409.
 *
 * <p>{@code keyId} shape is checked here as well as in {@link SiteBinding}: the same expression appears in
 * the machine routes, and rejecting early keeps an over-long identifier from being echoed back in an
 * error body.
 */
public final class BindingJson {

    /** Allowed characters for a key id, mirroring the table's check and {@code SiteBinding}'s constructor. */
    private static final String KEY_ID_PATTERN = "[A-Za-z0-9._-]{1,64}";

    private static final Set<String> CREATE_KEYS =
        Set.of("siteId", "accountId", "keyId", "graceDays");
    private static final Set<String> ACTIVATE_KEYS =
        Set.of("siteId", "keyId", "version", "fingerprintDigestHex");
    private static final Set<String> SWITCH_KEYS =
        Set.of("siteId", "keyId", "version");

    private BindingJson() { }

    public record Create(UUID siteId, UUID accountId, String keyId, int graceDays) { }

    public record Activate(UUID siteId, String keyId, long version, String fingerprintDigestHex) { }

    public record Switch(UUID siteId, String keyId, long version) { }

    /** Returns null for any deviation from the documented shape; never throws. */
    public static Create parseCreate(byte[] body) {
        Map<String, Object> members = FlatJson.parse(body, CREATE_KEYS);
        if (members == null) return null;
        UUID siteId = uuid(members.get("siteId"));
        UUID accountId = uuid(members.get("accountId"));
        String keyId = string(members.get("keyId"));
        if (siteId == null || accountId == null || keyId == null) return null;
        if (!keyId.matches(KEY_ID_PATTERN)) return null;
        int graceDays = 3;
        if (members.containsKey("graceDays")) {
            Long raw = number(members.get("graceDays"));
            if (raw == null || raw > 365) return null;
            graceDays = raw.intValue();
        }
        return new Create(siteId, accountId, keyId, graceDays);
    }

    public static Activate parseActivate(byte[] body) {
        Map<String, Object> members = FlatJson.parse(body, ACTIVATE_KEYS);
        if (members == null) return null;
        UUID siteId = uuid(members.get("siteId"));
        String keyId = string(members.get("keyId"));
        Long version = number(members.get("version"));
        if (siteId == null || keyId == null || version == null || version < 1) return null;
        if (!keyId.matches(KEY_ID_PATTERN)) return null;
        String fingerprint = null;
        if (members.containsKey("fingerprintDigestHex")) {
            fingerprint = string(members.get("fingerprintDigestHex"));
            if (fingerprint == null || !fingerprint.matches("([0-9a-f]{2}){32}")) return null;
        }
        return new Activate(siteId, keyId, version, fingerprint);
    }

    public static Switch parseSwitch(byte[] body) {
        Map<String, Object> members = FlatJson.parse(body, SWITCH_KEYS);
        if (members == null) return null;
        UUID siteId = uuid(members.get("siteId"));
        String keyId = string(members.get("keyId"));
        Long version = number(members.get("version"));
        if (siteId == null || keyId == null || version == null || version < 1) return null;
        if (!keyId.matches(KEY_ID_PATTERN)) return null;
        return new Switch(siteId, keyId, version);
    }

    private static UUID uuid(Object value) {
        if (!(value instanceof String text)) return null;
        try {
            return UUID.fromString(text);
        } catch (IllegalArgumentException malformed) {
            return null;
        }
    }

    private static String string(Object value) {
        return value instanceof String text ? text : null;
    }

    private static Long number(Object value) {
        return value instanceof Long number ? number : null;
    }
}
