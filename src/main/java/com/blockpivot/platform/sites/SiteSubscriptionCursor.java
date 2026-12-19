package com.blockpivot.platform.sites;

import java.time.Instant;
import java.util.UUID;

/**
 * Reads the subscription row that belongs to the account a site key is bound to.
 *
 * <p>The row carries the five stored columns the refresh projection is allowed to show: status,
 * expires_at, grace_until, read_only_until and version. {@code read_only_until} arrived with migration
 * 002 and contract amendment §13; it is read from the row and never manufactured here, because a
 * horizon that no operator decided would turn into an entitlement boundary the platform never granted.
 *
 * <p>Unlike {@code SubscriptionStateMachine.Subscription} this record does not require
 * {@code readOnlyUntil} for every status; only {@code read_only} needs one, and a row that claims
 * {@code read_only} without it is rejected as malformed (the caller then treats the row as absent,
 * which is the cursor's documented failure direction). The state machine stays the place where
 * transitions are reasoned about; this type only proves the stored row can be shown truthful.
 *
 * <p>The lookup deliberately takes the key id as well as the site id: the binding names the account,
 * and a site may have several accounts. Selecting "any subscription for this site" would let one
 * account's subscription be served to another account's site binding.
 */
@FunctionalInterface
public interface SiteSubscriptionCursor {

    /** A stored row, validated. Never carries account or tier identifiers - they are not needed here. */
    record Row(String status, Instant expiresAt, Instant graceUntil, Instant readOnlyUntil, long version) {
        public Row {
            if (status == null || !(status.equals("active") || status.equals("grace")
                    || status.equals("read_only") || status.equals("locked") || status.equals("cancelled"))) {
                throw new IllegalArgumentException("Invalid subscription status");
            }
            if (expiresAt == null) throw new IllegalArgumentException("Invalid subscription expiry");
            if (version < 1) throw new IllegalArgumentException("Invalid subscription version");
            if ("grace".equals(status) && graceUntil == null) {
                throw new IllegalArgumentException("Grace state requires graceUntil");
            }
            if ("read_only".equals(status) && readOnlyUntil == null) {
                throw new IllegalArgumentException("Read-only state requires readOnlyUntil");
            }
            if (readOnlyUntil != null && readOnlyUntil.isBefore(expiresAt)) {
                // The same rule as the subscriptions_read_only_after_expiry check in migration 002,
                // repeated here so a row written before that constraint existed cannot define a
                // horizon that ends before the subscription it belongs to.
                throw new IllegalArgumentException("Read-only horizon cannot precede expiry");
            }
        }
    }

    /**
     * Returns the row for the binding's account, or {@code null} when the binding has no account or
     * the account has no subscription for this site. Null is a legitimate answer ("this site has no
     * paid entitlement yet"), not an error.
     */
    Row findByKeyBinding(UUID siteId, String keyId) throws Exception;
}
