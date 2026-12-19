package com.blockpivot.platform.sites;

import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Read model for one platform-issued site binding.
 *
 * <p>The contract stores the HMAC secret out-of-band in a KMS-isolated store; the table itself keeps
 * only {@code key_id} and the algorithm version. This record deliberately has no field that could
 * carry key material, so a serialisation bug cannot leak a secret through the management UI.
 *
 * <p>{@code fingerprintDigestHex} is a digest of a hardware fingerprint, never the raw identifier. It
 * is rendered as hex for operator comparison and is not reversible.
 *
 * <p>{@code accountId} and {@code boundAt} are nullable because the schema says so
 * ({@code account_id uuid NULL}, {@code bound_at timestamptz NULL}) and because that is what a binding
 * awaiting activation looks like: created by an operator, not yet claimed by a site. They were
 * previously required here, and {@code JdbcSiteBindingStore} dropped any row missing them as corrupt -
 * which meant the exact record an operator needs to see in order to activate it was invisible in every
 * listing and in {@code find()}. Representing an unbound binding is the whole point of the pending
 * status, so a missing value is data, not corruption. Only {@code siteId} stays mandatory: a binding
 * with no site cannot be scoped, and silently dropping it would hide it from one tenant while showing
 * it to none.
 */
public record SiteBinding(UUID siteId, UUID accountId, String keyId, String status,
                          String fingerprintDigestHex, Instant lastSeenAt, int graceDays,
                          long version, Instant boundAt) {

    /** Mirrors the contract's {@code site_bindings.status} enum. */
    public static final java.util.List<String> STATUSES =
        java.util.List.of("pending", "active", "suspended", "revoked");

    public SiteBinding {
        Objects.requireNonNull(siteId, "siteId");
        if (keyId == null || !keyId.matches("[A-Za-z0-9._-]{1,64}")) {
            throw new IllegalArgumentException("Invalid key id");
        }
        if (status == null || !STATUSES.contains(status)) {
            throw new IllegalArgumentException("Unknown binding status");
        }
        // A digest is hex of a fixed-width hash; anything else means the caller passed raw material.
        if (fingerprintDigestHex != null && !fingerprintDigestHex.matches("([0-9a-f]{2}){16,64}")) {
            throw new IllegalArgumentException("Fingerprint must be a hex digest");
        }
        if (graceDays < 0 || graceDays > 365) throw new IllegalArgumentException("Invalid grace days");
        if (version < 1) throw new IllegalArgumentException("Invalid version");
        // A row with status='active' and bound_at NULL is a data-quality problem, but it is not this
        // record's to enforce: rejecting it here would make the store drop an *authorising* binding from
        // every listing, so an operator would see no binding while the site authenticates fine. Showing
        // the inconsistency is safer than hiding it; the activation write path always sets bound_at.
    }

    /** Only an active binding authorises a site; every other status fails closed. */
    public boolean authorising() {
        return "active".equals(status);
    }

    /** Statuses an operator may move to from this one; used by the UI to disable impossible actions. */
    public Set<String> allowedTransitions() {
        return switch (status) {
            case "pending" -> Set.of("active", "revoked");
            case "active" -> Set.of("suspended", "revoked");
            case "suspended" -> Set.of("active", "revoked");
            default -> Set.of();
        };
    }
}