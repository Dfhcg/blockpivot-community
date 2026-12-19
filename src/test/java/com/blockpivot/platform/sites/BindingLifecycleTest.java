package com.blockpivot.platform.sites;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/**
 * Lifecycle rules of {@link BindingLifecycle} against an in-memory writer that reproduces the database's
 * constraints (unique site id, unique key id, compare-and-switch on status and version).
 *
 * <p>The double is deliberately strict: it refuses a switch whose expected status or version does not
 * match what it holds, so the tests below exercise the same lost-race path the JDBC store produces. If
 * the double accepted unconditional writes, {@code STALE} could never be observed here and the service
 * would look safer than it is.
 */
class BindingLifecycleTest {

    private static final UUID SITE = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID OTHER_SITE = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final UUID ACCOUNT = UUID.fromString("33333333-3333-4333-8333-333333333333");
    private static final String KEY = "key_active";
    private static final Instant T0 = Instant.parse("2026-12-17T06:00:00Z");
    private static final String DIGEST = "ab".repeat(32);

    /** Writer that enforces the same uniqueness and compare-and-switch semantics as PostgreSQL. */
    private static final class Fake implements SiteBindingWriter {
        final Map<String, SiteBinding> rows = new LinkedHashMap<>();
        final List<String> log = new ArrayList<>();
        int switches;

        SiteBinding put(SiteBinding binding) {
            rows.put(rowKey(binding.siteId(), binding.keyId()), binding);
            return binding;
        }

        private static String rowKey(UUID siteId, String keyId) { return siteId + "|" + keyId; }

        /** Unique on site_id AND key_id, like the table. */
        @Override public boolean insert(SiteBinding binding) {
            log.add("insert");
            boolean free = rows.values().stream()
                .noneMatch(existing -> existing.siteId().equals(binding.siteId())
                    || existing.keyId().equals(binding.keyId()));
            if (free) rows.put(rowKey(binding.siteId(), binding.keyId()), binding);
            return free;
        }

        @Override public int switchStatus(UUID siteId, String keyId, String expectedStatus,
                                          long expectedVersion, String newStatus,
                                          byte[] fingerprintDigest, Instant boundAt) {
            log.add("switch");
            switches++;
            SiteBinding current = rows.get(rowKey(siteId, keyId));
            if (current == null || !current.status().equals(expectedStatus)
                || current.version() != expectedVersion) return 0;
            rows.put(rowKey(siteId, keyId), new SiteBinding(siteId, current.accountId(), keyId, newStatus,
                fingerprintDigest == null ? current.fingerprintDigestHex()
                    : java.util.HexFormat.of().formatHex(fingerprintDigest),
                current.lastSeenAt(), current.graceDays(), current.version() + 1,
                boundAt == null ? current.boundAt() : boundAt));
            return 1;
        }

        @Override public SiteBinding find(UUID siteId, String keyId) { return rows.get(rowKey(siteId, keyId)); }
    }

    private static Function<String, byte[]> secrets(byte[] forKnownKey) {
        return keyId -> KEY.equals(keyId) ? forKnownKey.clone() : null;
    }

    private static byte[] secret() {
        byte[] out = new byte[32];
        java.util.Arrays.fill(out, (byte) 7);
        return out;
    }

    private static SiteBinding pending() {
        return new SiteBinding(SITE, ACCOUNT, KEY, "pending", null, null, 3, 1L, null);
    }

    @Test void createMakesAPendingRowAndNeverOverwritesAnExistingBinding() {
        Fake fake = new Fake();
        fake.put(new SiteBinding(OTHER_SITE, ACCOUNT, KEY, "active", DIGEST, null, 3, 9L, T0));
        BindingLifecycle lifecycle = new BindingLifecycle(fake, secrets(secret()));

        BindingLifecycle.Result result = lifecycle.create(SITE, ACCOUNT, "key_new", 14);
        assertEquals(BindingLifecycle.Outcome.CREATED, result.outcome());
        assertEquals("pending", result.binding().status());
        assertEquals(1L, result.binding().version());
        assertNull(result.binding().boundAt(), "an unclaimed binding has no binding moment");
        assertEquals(ACCOUNT, result.binding().accountId(), "account is kept when supplied");

        // The same key id on a different site must not displace the live binding.
        BindingLifecycle.Result clash = lifecycle.create(SITE, ACCOUNT, KEY, 14);
        assertEquals(BindingLifecycle.Outcome.ALREADY_EXISTS, clash.outcome());
        assertEquals(0, fake.switches, "a clash must not touch the row that already holds the key id");
        assertEquals(9L, fake.find(OTHER_SITE, KEY).version(), "the other site's binding is untouched");
        assertEquals("active", fake.find(OTHER_SITE, KEY).status());
    }

    @Test void invalidCreationInputIsReportedInsteadOfThrowing() {
        Fake fake = new Fake();
        BindingLifecycle lifecycle = new BindingLifecycle(fake, secrets(secret()));
        assertEquals(BindingLifecycle.Outcome.INVALID, lifecycle.create(SITE, ACCOUNT, "bad key!", 3).outcome());
        assertEquals(BindingLifecycle.Outcome.INVALID, lifecycle.create(SITE, ACCOUNT, KEY, 400).outcome());
        assertTrue(fake.log.isEmpty(), "nothing may reach the store: " + fake.log);
    }

    @Test void activationRequiresProvisionedSecretMaterial() {
        Fake fake = new Fake();
        fake.put(pending());
        BindingLifecycle noSecret = new BindingLifecycle(fake, keyId -> null);
        BindingLifecycle.Result refused = noSecret.activate(SITE, KEY, DIGEST, 1L, T0);
        assertEquals(BindingLifecycle.Outcome.SECRET_MISSING, refused.outcome());
        assertEquals("pending", fake.find(SITE, KEY).status(), "refusal must not write");
        assertTrue(noSecret.revoke(SITE, KEY, 1L, T0).outcome().applied(),
            "positive control: the same row is writable, so the refusal above came from the secret gate");

        Fake again = new Fake();
        again.put(pending());
        BindingLifecycle shortSecret = new BindingLifecycle(again, keyId -> new byte[31]);
        assertEquals(BindingLifecycle.Outcome.SECRET_MISSING,
            shortSecret.activate(SITE, KEY, null, 1L, T0).outcome(), "a 31-byte secret cannot sign");
        assertEquals("pending", again.find(SITE, KEY).status());

        Fake throwing = new Fake();
        throwing.put(pending());
        BindingLifecycle providerDown = new BindingLifecycle(throwing, keyId -> {
            throw new IllegalStateException("kms unreachable");
        });
        assertEquals(BindingLifecycle.Outcome.SECRET_MISSING,
            providerDown.activate(SITE, KEY, null, 1L, T0).outcome(),
            "an unconfirmable provider must refuse, not assume the secret exists");
        assertEquals(0, throwing.switches);
    }

    @Test void activationBumpsVersionStampsBoundAtAndPinsFingerprintOnlyWhenGiven() {
        Fake fake = new Fake();
        fake.put(pending());
        BindingLifecycle lifecycle = new BindingLifecycle(fake, secrets(secret()));

        BindingLifecycle.Result activated = lifecycle.activate(SITE, KEY, DIGEST, 1L, T0);
        assertEquals(BindingLifecycle.Outcome.ACTIVATED, activated.outcome());
        SiteBinding stored = fake.find(SITE, KEY);
        assertEquals("active", stored.status());
        assertEquals(2L, stored.version());
        assertEquals(T0, stored.boundAt());
        assertEquals(DIGEST, stored.fingerprintDigestHex());
        assertTrue(activated.binding().authorising());
        assertFalse(lifecycle.activate(SITE, KEY, DIGEST, 1L, T0).outcome().applied(),
            "the same screen cannot activate twice");
        assertEquals(BindingLifecycle.Outcome.STALE, lifecycle.activate(SITE, KEY, DIGEST, 1L, T0).outcome());

        Fake unpinned = new Fake();
        unpinned.put(pending());
        assertEquals(BindingLifecycle.Outcome.ACTIVATED,
            new BindingLifecycle(unpinned, secrets(secret())).activate(SITE, KEY, null, 1L, T0).outcome());
        assertNull(unpinned.find(SITE, KEY).fingerprintDigestHex(),
            "no digest means the binding is not hardware-pinned");
    }

    @Test void malformedFingerprintIsRefusedBeforeAnyWrite() {
        Fake fake = new Fake();
        fake.put(pending());
        BindingLifecycle lifecycle = new BindingLifecycle(fake, secrets(secret()));
        for (String bad : new String[]{"abcd", "zz".repeat(32), DIGEST.toUpperCase(), " " + DIGEST}) {
            assertEquals(BindingLifecycle.Outcome.FINGERPRINT_INVALID,
                lifecycle.activate(SITE, KEY, bad, 1L, T0).outcome(), "must refuse: " + bad);
        }
        assertEquals(0, fake.switches, "no write may follow a rejected digest");
        assertEquals("pending", fake.find(SITE, KEY).status());
    }

    @Test void staleScreensLoseAndReportTheStoredRow() {
        Fake fake = new Fake();
        fake.put(pending());
        BindingLifecycle lifecycle = new BindingLifecycle(fake, secrets(secret()));
        BindingLifecycle.Result stale = lifecycle.activate(SITE, KEY, DIGEST, 0L, T0);
        assertEquals(BindingLifecycle.Outcome.STALE, stale.outcome());
        assertNotNull(stale.binding(), "the caller needs the current row to refresh its screen");
        assertEquals(1L, stale.binding().version());
        assertEquals(0, fake.switches);

        // Row absent entirely.
        assertEquals(BindingLifecycle.Outcome.NOT_FOUND,
            lifecycle.revoke(OTHER_SITE, "key_missing", 1L, T0).outcome());
    }

    /** The race the compare-and-switch exists for: two operators, one row, no silent last-write-wins. */
    @Test void concurrentOperatorsCannotBothWin() {
        Fake fake = new Fake();
        fake.put(pending());
        BindingLifecycle first = new BindingLifecycle(fake, secrets(secret()));
        BindingLifecycle second = new BindingLifecycle(fake, secrets(secret()));
        assertEquals(BindingLifecycle.Outcome.ACTIVATED, first.activate(SITE, KEY, null, 1L, T0).outcome());
        BindingLifecycle.Result loser = second.revoke(SITE, KEY, 1L, T0.plusSeconds(1));
        assertEquals(BindingLifecycle.Outcome.STALE, loser.outcome());
        assertEquals("active", fake.find(SITE, KEY).status(), "the loser must not have revoked anything");
    }

    @Test void revocationIsTerminalAndSuspensionKeepsTheFingerprint() {
        Fake fake = new Fake();
        fake.put(new SiteBinding(SITE, ACCOUNT, KEY, "active", DIGEST, T0.minusSeconds(60), 3, 5L,
            T0.minusSeconds(3600)));
        BindingLifecycle lifecycle = new BindingLifecycle(fake, secrets(secret()));

        assertEquals(BindingLifecycle.Outcome.SUSPENDED, lifecycle.suspend(SITE, KEY, 5L, T0).outcome());
        SiteBinding suspended = fake.find(SITE, KEY);
        assertEquals(DIGEST, suspended.fingerprintDigestHex(), "suspension must not erase the pin");
        assertEquals(T0.minusSeconds(3600), suspended.boundAt(), "suspension must not restamp bound_at");
        assertEquals(6L, suspended.version());
        assertFalse(suspended.authorising());

        assertEquals(BindingLifecycle.Outcome.REVOKED, lifecycle.revoke(SITE, KEY, 6L, T0).outcome());
        assertEquals("revoked", fake.find(SITE, KEY).status());
        assertEquals(BindingLifecycle.Outcome.TRANSITION_DENIED,
            lifecycle.activate(SITE, KEY, null, 7L, T0).outcome(),
            "a revoked binding cannot be brought back by an admin route");
        assertEquals(BindingLifecycle.Outcome.TRANSITION_DENIED,
            lifecycle.revoke(SITE, KEY, 7L, T0).outcome());
        assertEquals(7L, fake.find(SITE, KEY).version(), "denied transitions must not bump versions");
    }

    /** A suspended binding may be reactivated, which is why the secret gate runs again. */
    @Test void suspendedBindingReactivatesOnlyWhileTheSecretStillExists() {
        Fake fake = new Fake();
        fake.put(new SiteBinding(SITE, ACCOUNT, KEY, "suspended", DIGEST, null, 3, 4L, T0));
        BindingLifecycle lifecycle = new BindingLifecycle(fake, secrets(secret()));
        assertEquals(BindingLifecycle.Outcome.ACTIVATED, lifecycle.activate(SITE, KEY, null, 4L, T0).outcome());
        assertEquals(5L, fake.find(SITE, KEY).version());

        Fake withdrawn = new Fake();
        withdrawn.put(new SiteBinding(SITE, ACCOUNT, KEY, "suspended", DIGEST, null, 3, 4L, T0));
        BindingLifecycle noMaterial = new BindingLifecycle(withdrawn, keyId -> null);
        assertEquals(BindingLifecycle.Outcome.SECRET_MISSING,
            noMaterial.activate(SITE, KEY, null, 4L, T0).outcome(),
            "a deleted secret must block reactivation, not merely the first activation");
        assertEquals("suspended", withdrawn.find(SITE, KEY).status());
    }
}
