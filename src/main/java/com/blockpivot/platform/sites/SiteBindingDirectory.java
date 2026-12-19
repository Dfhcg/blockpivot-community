package com.blockpivot.platform.sites;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Key-authenticated view of {@code site_bindings}, used by the site machine protocol
 * ({@code POST /v1/site/authorize}, {@code POST /v1/site/heartbeat}).
 *
 * <p>Why a separate, smaller record instead of {@link SiteBinding}: that record requires a non-null
 * {@code accountId} because the management UI always has an operator account attached, while the
 * schema allows {@code account_id NULL} and a site machine authenticates with a key, not an account.
 * Reusing the UI record would silently drop bindings that have no account.
 *
 * <p>Nothing here carries key material. The HMAC secret is resolved elsewhere
 * ({@code KeySecretSource}); this type only says whether an authenticated key is allowed to act.
 */
public interface SiteBindingDirectory {

    /** The projection the machine protocol actually needs. */
    record KeyBinding(UUID siteId, String keyId, String status, String fingerprintDigestHex,
                      int graceDays, long version, Instant lastSeenAt) {
        public KeyBinding {
            Objects.requireNonNull(siteId, "siteId");
            if (keyId == null || !keyId.matches("[A-Za-z0-9._-]{1,64}")) {
                throw new IllegalArgumentException("Invalid key id");
            }
            if (status == null || !List.of("pending", "active", "suspended", "revoked").contains(status)) {
                throw new IllegalArgumentException("Unknown binding status");
            }
            if (fingerprintDigestHex != null && !fingerprintDigestHex.matches("([0-9a-f]{2}){16,64}")) {
                throw new IllegalArgumentException("Fingerprint must be a lowercase hex digest");
            }
            if (graceDays < 0 || graceDays > 365) throw new IllegalArgumentException("Invalid grace days");
            if (version < 1) throw new IllegalArgumentException("Invalid binding version");
        }

        /** Only an active binding authorises; suspended/pending/revoked all fail closed. */
        public boolean authorising() { return "active".equals(status); }
    }

    /** Finds the binding owning {@code keyId}; null when absent. */
    KeyBinding findByKeyId(String keyId);

    /**
     * Records a successful heartbeat.
     *
     * <p>Implementations must scope the update to {@code site_id} + {@code key_id} and only to an
     * {@code active} row: a suspended or revoked key must not move {@code last_seen_at}, otherwise
     * "seen" becomes indistinguishable from "allowed".
     *
     * @return true when an active row was updated
     */
    boolean touchLastSeen(UUID siteId, String keyId, Instant at);
}
