package com.blockpivot.platform.sites;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;

/**
 * The binding lifecycle the contract describes: an operator creates a {@code pending} record, the site
 * is provisioned out-of-band, then the record is activated (optionally pinned to a hardware fingerprint
 * digest), and later suspended or revoked.
 *
 * <p>Three rules this class exists to enforce, none of which the table can express on its own:
 *
 * <ul>
 *   <li><b>Transitions come from the row that is stored now.</b> The status the caller saw is part of the
 *       compare-and-switch, so an operator working from a stale screen cannot resurrect a revoked
 *       binding. A lost race is reported as {@link Outcome#STALE}, not applied.</li>
 *   <li><b>Activation requires key material.</b> The HMAC secret lives outside the database, so nothing
 *       in the row proves the site can actually sign with {@code key_id}. Activating a binding whose
 *       secret was never provisioned produces an {@code active} row that answers 401 forever, with no
 *       signal to anyone; the resolver is consulted first and a missing or short secret is a refusal.</li>
 *   <li><b>Creation never overwrites.</b> {@code site_id} and {@code key_id} are both unique, so a
 *       duplicate is reported as {@link Outcome#ALREADY_EXISTS} rather than replacing the row of whoever
 *       holds it.</li>
 * </ul>
 *
 * <p>{@code last_seen_at} is not touched here. It is evidence that the site is talking, written only by
 * the heartbeat for active bindings; an administrative click must not manufacture that evidence.
 */
public final class BindingLifecycle {

    /** What happened, in terms an operator-facing UI can render without re-deriving the rules. */
    public enum Outcome {
        CREATED, ALREADY_EXISTS, INVALID,
        ACTIVATED, SUSPENDED, REVOKED,
        NOT_FOUND, STALE, TRANSITION_DENIED, SECRET_MISSING, FINGERPRINT_INVALID;

        public boolean applied() {
            return this == CREATED || this == ACTIVATED || this == SUSPENDED || this == REVOKED;
        }
    }

    /** The outcome plus the binding as it now stands in the store (null when there is nothing to show). */
    public record Result(Outcome outcome, SiteBinding binding, String detail) {
        @Override public String toString() {
            return outcome + (detail == null ? "" : " " + detail)
                + (binding == null ? "" : " v" + binding.version() + "/" + binding.status());
        }
    }

    /** Minimum secret length the HMAC paths accept, mirrored so activation and signing agree. */
    public static final int MIN_SECRET_BYTES = 32;

    private final SiteBindingWriter store;
    private final Function<String, byte[]> secretResolver;

    /**
     * @param secretResolver resolves a key id to its provisioned secret, or null when none exists. May
     *                       throw; a failing provider is treated as "cannot confirm material", which
     *                       refuses the activation rather than assuming it is present.
     */
    public BindingLifecycle(SiteBindingWriter store, Function<String, byte[]> secretResolver) {
        this.store = Objects.requireNonNull(store, "store");
        this.secretResolver = Objects.requireNonNull(secretResolver, "secretResolver");
    }

    /** Creates a pending binding for an account. Never modifies an existing row. */
    public Result create(UUID siteId, UUID accountId, String keyId, int graceDays) {
        Objects.requireNonNull(siteId, "siteId");
        SiteBinding pending;
        try {
            pending = new SiteBinding(siteId, accountId, keyId, "pending", null, null, graceDays, 1L, null);
        } catch (IllegalArgumentException invalid) {
            return new Result(Outcome.INVALID, null, invalid.getMessage());
        }
        if (store.insert(pending)) return new Result(Outcome.CREATED, pending, null);
        return new Result(Outcome.ALREADY_EXISTS, find(siteId, keyId),
            "a binding already exists for this site id or key id");
    }

    /**
     * Moves a pending or suspended binding to active.
     *
     * @param fingerprintDigestHex optional 32-byte digest as hex; when present the machine routes pin the
     *                             binding to it, when absent any fingerprint is accepted
     */
    public Result activate(UUID siteId, String keyId, String fingerprintDigestHex, long expectedVersion,
                           Instant now) {
        return switchTo(siteId, keyId, "active", fingerprintDigestHex, expectedVersion, now, true);
    }

    /** Temporarily stops authorisation without destroying the binding or its fingerprint. */
    public Result suspend(UUID siteId, String keyId, long expectedVersion, Instant now) {
        return switchTo(siteId, keyId, "suspended", null, expectedVersion, now, false);
    }

    /** Terminal: the site must be re-bound with a new key id afterwards. */
    public Result revoke(UUID siteId, String keyId, long expectedVersion, Instant now) {
        return switchTo(siteId, keyId, "revoked", null, expectedVersion, now, false);
    }

    private Result switchTo(UUID siteId, String keyId, String target, String fingerprintDigestHex,
                            long expectedVersion, Instant now, boolean setBoundAt) {
        Objects.requireNonNull(siteId, "siteId");
        Objects.requireNonNull(now, "now");
        SiteBinding current = store.find(siteId, keyId);
        if (current == null) return new Result(Outcome.NOT_FOUND, null, "no binding for this site and key");
        if (current.version() != expectedVersion) {
            return new Result(Outcome.STALE, current,
                "screen holds version " + expectedVersion + ", stored version is " + current.version());
        }
        if (!current.allowedTransitions().contains(target)) {
            return new Result(Outcome.TRANSITION_DENIED, current,
                "a " + current.status() + " binding cannot become " + target);
        }
        byte[] digest = null;
        if (fingerprintDigestHex != null) {
            if (!fingerprintDigestHex.matches("([0-9a-f]{2}){32}")) {
                return new Result(Outcome.FINGERPRINT_INVALID, current,
                    "fingerprint must be 32 bytes as lowercase hex");
            }
            digest = java.util.HexFormat.of().parseHex(fingerprintDigestHex);
        }
        if ("active".equals(target)) {
            byte[] secret;
            try {
                secret = secretResolver.apply(keyId);
            } catch (RuntimeException providerFailure) {
                return new Result(Outcome.SECRET_MISSING, current,
                    "secret provider unavailable: " + providerFailure.getClass().getSimpleName());
            }
            if (secret == null) {
                return new Result(Outcome.SECRET_MISSING, current,
                    "no provisioned secret for this key id; activating it would only produce 401s");
            }
            if (secret.length < MIN_SECRET_BYTES) {
                java.util.Arrays.fill(secret, (byte) 0);
                return new Result(Outcome.SECRET_MISSING, current,
                    "provisioned secret is shorter than " + MIN_SECRET_BYTES + " bytes");
            }
            java.util.Arrays.fill(secret, (byte) 0);
        }
        int updated = store.switchStatus(siteId, keyId, current.status(), expectedVersion, target,
            digest, setBoundAt ? now : null);
        if (updated != 1) {
            return new Result(Outcome.STALE, find(siteId, keyId),
                "the binding changed underneath this request; nothing was written");
        }
        Outcome outcome = switch (target) {
            case "active" -> Outcome.ACTIVATED;
            case "suspended" -> Outcome.SUSPENDED;
            default -> Outcome.REVOKED;
        };
        return new Result(outcome, find(siteId, keyId), null);
    }

    private SiteBinding find(UUID siteId, String keyId) {
        try {
            return store.find(siteId, keyId);
        } catch (RuntimeException lookupFailure) {
            // The write already happened (or already failed); a read problem must not rewrite the outcome.
            return null;
        }
    }
}
