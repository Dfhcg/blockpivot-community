package com.blockpivot.site;

import com.blockpivot.platform.session.OfflineDegradation;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The slice of a cached projection the site is allowed to act on while it cannot reach the platform.
 *
 * <p>The projection body arrives as opaque bytes, and the site has no business interpreting the tier
 * catalog it carries. What it does need, per contract §6 ("断连期间按最后已知订阅剩余有效期取更严格者"),
 * is the subscription's own horizons: a site whose last known subscription expired must not stay ACTIVE
 * merely because 72 hours of disconnect grace have not elapsed. Before this type existed the site could
 * not read those fields at all, so the read-only horizon had nowhere to be used.
 *
 * <p><b>Only the consumed fields are validated.</b> {@code tiers}, {@code binding.version},
 * {@code graceDays} and {@code fingerprintDigestHex} pass through unchecked because nothing here acts on
 * them; a future reader must validate what it reads, not assume the document is whole. Unknown extra
 * members are ignored deliberately (a platform upgrade may add fields), but a missing or malformed field
 * this type does read makes {@link #parse(byte[])} return null rather than guess.
 *
 * <p><b>Body versions.</b> Version 1 (no {@code subscription.readOnlyUntil}) and version 2 are both
 * accepted, so a cache written just before the upgrade still degrades on its own terms. A v1 body that
 * claims {@code read_only} has no horizon to reason about and is refused: guessing one here would invent
 * an entitlement boundary, and a refused parse fails closed to {@code CONSERVATIVE}.
 *
 * <p>Not a trust anchor. The caller has already verified the projection signature over these exact bytes
 * ({@link com.blockpivot.platform.session.ProjectionSignature}); parsing an unverified body proves
 * nothing about who wrote it.
 */
public record ProjectionSnapshot(int version, UUID siteId, String bindingStatus, Subscription subscription) {

    private static final Set<String> BINDING_STATUSES = Set.of("active", "pending", "suspended", "revoked");
    private static final Set<String> SUBSCRIPTION_STATUSES =
        Set.of("active", "grace", "read_only", "locked", "cancelled");

    public ProjectionSnapshot {
        if (version != 1 && version != 2) throw new IllegalArgumentException("Unsupported projection version");
        if (siteId == null || bindingStatus == null || !BINDING_STATUSES.contains(bindingStatus)) {
            throw new IllegalArgumentException("Invalid projection header");
        }
    }

    /** A stored subscription row from the projection body, with its horizons. */
    public record Subscription(String status, Instant expiresAt, Instant graceUntil, Instant readOnlyUntil) {
        public Subscription {
            if (status == null || !SUBSCRIPTION_STATUSES.contains(status)) {
                throw new IllegalArgumentException("Invalid subscription status");
            }
            if (expiresAt == null) throw new IllegalArgumentException("Subscription requires an expiry");
            if ("grace".equals(status) && graceUntil == null) {
                throw new IllegalArgumentException("Grace state requires graceUntil");
            }
            if ("read_only".equals(status) && readOnlyUntil == null) {
                throw new IllegalArgumentException("Read-only state requires readOnlyUntil");
            }
            if (readOnlyUntil != null && readOnlyUntil.isBefore(expiresAt)) {
                throw new IllegalArgumentException("Read-only horizon cannot precede expiry");
            }
        }
    }

    /**
     * Returns the constraint this projection puts on offline degradation, or null when it says nothing
     * (an active binding with an unexpired-or-absent subscription - the timeline alone decides).
     *
     * <p>Mapping of statuses to a floor: {@code pending}/{@code suspended} binding holds at READ_ONLY,
     * because the platform's last word was "not currently authorised"; {@code revoked} is LOCKED, which
     * no amount of offline grace relieves (contract §6: 平台明确撤销不能因恢复联网而自动解锁). A stored
     * {@code locked} or {@code cancelled} subscription is LOCKED for the same reason. {@code active},
     * {@code grace} and {@code read_only} subscriptions impose no floor - their horizons do the work, and
     * {@code read_only} already carries a {@code readOnlyUntil} by construction.
     */
    public OfflineDegradation.SubscriptionHint hint() {
        OfflineDegradation.Verdict binding = switch (bindingStatus) {
            case "active" -> OfflineDegradation.Verdict.ACTIVE;
            case "pending", "suspended" -> OfflineDegradation.Verdict.READ_ONLY;
            default -> OfflineDegradation.Verdict.LOCKED;
        };
        OfflineDegradation.Verdict stored = OfflineDegradation.Verdict.ACTIVE;
        if (subscription != null
                && ("locked".equals(subscription.status()) || "cancelled".equals(subscription.status()))) {
            stored = OfflineDegradation.Verdict.LOCKED;
        }
        OfflineDegradation.Verdict floor = OfflineDegradation.stricter(binding, stored);
        if (subscription == null && floor == OfflineDegradation.Verdict.ACTIVE) return null;
        return new OfflineDegradation.SubscriptionHint(
            subscription == null ? null : subscription.expiresAt(),
            subscription == null ? null : subscription.graceUntil(),
            subscription == null ? null : subscription.readOnlyUntil(),
            floor);
    }

    /**
     * A hint source for {@link com.blockpivot.platform.session.SiteHeartbeatClient}, pinned to one site id.
     *
     * <p>An uninterpretable body - not JSON, another site, a shape this build cannot read - throws instead
     * of returning null, so the heartbeat client's fail-closed path produces CONSERVATIVE. Returning null
     * here would mean "the projection says nothing restrictive", which is a different statement and the
     * wrong one to make about a body you could not read.
     */
    public static OfflineDegradation.HintSource hintSource(UUID expectedSiteId) {
        if (expectedSiteId == null) throw new IllegalArgumentException("expectedSiteId");
        return cached -> {
            ProjectionSnapshot snapshot = cached == null ? null : parse(cached.plaintext());
            if (snapshot == null) {
                throw new IllegalStateException("Cached projection body is not interpretable");
            }
            if (!expectedSiteId.equals(snapshot.siteId())) {
                throw new IllegalStateException("Cached projection names another site");
            }
            return snapshot.hint();
        };
    }

    /** Null for any deviation from the documented shape; never throws. */
    public static ProjectionSnapshot parse(byte[] body) {        Object document = JsonValues.parse(body);
        if (!(document instanceof Map<?, ?> raw)) return null;
        @SuppressWarnings("unchecked")
        Map<String, Object> root = (Map<String, Object>) raw;
        Long version = JsonValues.number(root, "version");
        if (version == null || (version != 1 && version != 2)) return null;
        UUID site = uuid(JsonValues.string(root, "siteId"));
        if (site == null) return null;
        Map<String, Object> binding = JsonValues.object(root, "binding");
        if (binding == null) return null;
        String bindingStatus = JsonValues.string(binding, "status");
        if (bindingStatus == null || !BINDING_STATUSES.contains(bindingStatus)) return null;
        if (!root.containsKey("subscription")) return null;
        Subscription subscription = null;
        if (root.get("subscription") != null) {
            Map<String, Object> stored = JsonValues.object(root, "subscription");
            if (stored == null) return null;
            if (version == 2 && !stored.containsKey("readOnlyUntil")) return null;
            Object expiresAt = moment(stored, "expiresAt");
            Object graceUntil = moment(stored, "graceUntil");
            Object readOnlyUntil = moment(stored, "readOnlyUntil");
            if (expiresAt == MISSING || graceUntil == MISSING || readOnlyUntil == MISSING) return null;
            try {
                subscription = new Subscription(JsonValues.string(stored, "status"),
                    (Instant) expiresAt, (Instant) graceUntil, (Instant) readOnlyUntil);
            } catch (IllegalArgumentException malformed) {
                return null;
            }
        }
        try {
            return new ProjectionSnapshot(version.intValue(), site, bindingStatus, subscription);
        } catch (IllegalArgumentException malformed) {
            return null;
        }
    }

    /** Sentinel for "the member was there but unreadable", which is not the same as absent. */
    private static final Object MISSING = new Object();

    /** Absent or JSON null gives null; a present value that is not an instant gives {@link #MISSING}. */
    private static Object moment(Map<String, Object> object, String key) {
        if (!object.containsKey(key)) return null;
        Object value = object.get(key);
        if (value == null) return null;
        if (!(value instanceof String text)) return MISSING;
        try {
            return Instant.parse(text);
        } catch (DateTimeParseException malformed) {
            return MISSING;
        }
    }

    private static UUID uuid(String value) {
        if (value == null) return null;
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException malformed) {
            return null;
        }
    }

}
