package com.blockpivot.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Pins the composition root's fail-closed configuration rules. Before {@code PlatformMain} existed the
 * platform had no entry point at all, so none of these guarantees were expressed anywhere in code.
 */
class PlatformMainTest {

    private static final String HEX64 = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    private static Map<String, String> base() {
        Map<String, String> m = new HashMap<>();
        m.put("BP_DB_URL", "jdbc:postgresql://127.0.0.1:5432/blockpivot");
        m.put("BP_DB_USER", "bp_app");
        m.put("BP_DB_PASSWORD", "pw");
        m.put("BP_SESSION_KEY_ID", "session-2026-12");
        m.put("BP_SESSION_SECRET_HEX", HEX64);
        m.put("BP_RESPONSE_SIGNING_SECRET_HEX", HEX64);
        m.put("BP_SECRET_PROVIDER", "env");
        m.put("BP_ALLOW_ENV_SECRETS", "true");
        return m;
    }

    private static PlatformMain.Plan load(Map<String, String> env) {
        return PlatformMain.loadConfig((Function<String, String>) env::get);
    }

    /** Asserts rejection *and* that the message names the offending variable. */
    private static String rejected(Map<String, String> env, String expectFragment) {
        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> load(env));
        String message = failure.getMessage();
        assertTrue(message != null && message.contains(expectFragment),
            "message should mention " + expectFragment + " but was: " + message);
        return message;
    }

    @Test void acceptsAWellFormedEnvironmentAndDefaultsToLoopback() {
        PlatformMain.Plan plan = load(base());
        assertNotNull(plan);
        assertEquals("127.0.0.1", plan.bind());
        assertEquals(8080, plan.port());
        assertEquals(900L, plan.sessionTtlSeconds());
        assertFalse(plan.dryRun());
    }

    @Test void everySecretIsMandatory() {
        for (String key : new String[] {"BP_DB_URL", "BP_DB_USER", "BP_DB_PASSWORD", "BP_SESSION_KEY_ID",
                                        "BP_SESSION_SECRET_HEX", "BP_RESPONSE_SIGNING_SECRET_HEX"}) {
            Map<String, String> env = base();
            env.remove(key);
            rejected(env, key);
        }
    }

    @Test void blankOrNonJdbcDatabaseUrlIsRefused() {
        Map<String, String> blank = base();
        blank.put("BP_DB_URL", "   ");
        rejected(blank, "BP_DB_URL");

        Map<String, String> http = base();
        http.put("BP_DB_URL", "http://example.invalid/db");
        rejected(http, "BP_DB_URL");
    }

    @Test void bindingARoutableAddressRequiresAnExplicitOptIn() {
        // Positive control: without this line the test would pass even if the guard never fired.
        Map<String, String> open = base();
        open.put("BP_BIND", "0.0.0.0");
        rejected(open, "not loopback");

        open.put("BP_ALLOW_NON_LOOPBACK", "true");
        assertEquals("0.0.0.0", load(open).bind());

        Map<String, String> routable = base();
        routable.put("BP_BIND", "10.1.2.3");
        rejected(routable, "not loopback");

        Map<String, String> named = base();
        named.put("BP_BIND", "localhost");
        assertEquals("localhost", load(named).bind());
    }

    @Test void secretsMustBeEvenLengthHexOfAtLeast32Bytes() {
        Map<String, String> shortHex = base();
        shortHex.put("BP_SESSION_SECRET_HEX", "0011223344556677");
        rejected(shortHex, "at least 32 bytes");

        Map<String, String> odd = base();
        odd.put("BP_SESSION_SECRET_HEX", HEX64.substring(0, 63));
        rejected(odd, "even length");

        Map<String, String> nonHex = base();
        nonHex.put("BP_SESSION_SECRET_HEX", "zz" + HEX64.substring(2));
        rejected(nonHex, "valid hex");

        Map<String, String> shortSigning = base();
        shortSigning.put("BP_RESPONSE_SIGNING_SECRET_HEX", "aabbccdd");
        rejected(shortSigning, "BP_RESPONSE_SIGNING_SECRET_HEX");
    }

    @Test void sessionKeyIdIsConstrainedToTheSchemaPattern() {
        Map<String, String> traversal = base();
        traversal.put("BP_SESSION_KEY_ID", "../etc/passwd");
        rejected(traversal, "BP_SESSION_KEY_ID");

        Map<String, String> tooLong = base();
        tooLong.put("BP_SESSION_KEY_ID", "k".repeat(65));
        rejected(tooLong, "BP_SESSION_KEY_ID");
    }

    @Test void numericBoundsMatchTheContract() {
        Map<String, String> longTtl = base();
        longTtl.put("BP_SESSION_TTL_SECONDS", "3600");
        rejected(longTtl, "BP_SESSION_TTL_SECONDS");

        Map<String, String> badPort = base();
        badPort.put("BP_PORT", "70000");
        rejected(badPort, "BP_PORT");

        Map<String, String> textPort = base();
        textPort.put("BP_PORT", "8080a");
        rejected(textPort, "BP_PORT");

        Map<String, String> zeroLimit = base();
        zeroLimit.put("BP_RATE_LIMIT", "0");
        rejected(zeroLimit, "BP_RATE_LIMIT");
    }

    @Test void secretProviderMustBeNamedAndSupported() {
        Map<String, String> none = base();
        none.remove("BP_SECRET_PROVIDER");
        rejected(none, "BP_SECRET_PROVIDER is required");

        Map<String, String> magic = base();
        magic.put("BP_SECRET_PROVIDER", "magic");
        rejected(magic, "Unknown BP_SECRET_PROVIDER");

        // Env secrets must be an explicit opt-in, never a silent fallback.
        Map<String, String> envNoFlag = base();
        envNoFlag.remove("BP_ALLOW_ENV_SECRETS");
        rejected(envNoFlag, "BP_ALLOW_ENV_SECRETS");

        // Declaring kms must fail loudly rather than quietly resolve nothing.
        Map<String, String> kms = base();
        kms.put("BP_SECRET_PROVIDER", "kms");
        rejected(kms, "KMS client exists in this build");
    }

    @Test void fileProviderNeedsAReadableDirectory() {
        Map<String, String> noDir = base();
        noDir.put("BP_SECRET_PROVIDER", "file");
        noDir.remove("BP_SECRET_DIR");
        noDir.remove("BP_ALLOW_ENV_SECRETS");
        rejected(noDir, "BP_SECRET_DIR is required");

        Map<String, String> missing = base();
        missing.put("BP_SECRET_PROVIDER", "file");
        missing.put("BP_SECRET_DIR", "Z:\\definitely-not-here");
        missing.remove("BP_ALLOW_ENV_SECRETS");
        rejected(missing, "not a readable directory");
    }

    @Test void fileProviderResolvesStoredKeysAndFailsClosedOtherwise() throws IOException {
        // The reflective runner used by this repo supports @TempDir on fields only, so the directory is
        // created explicitly here and cleaned up in a finally block.
        Path dir = java.nio.file.Files.createTempDirectory("bp-main-test");
        String hex = "a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f90";
        try {
            java.nio.file.Files.writeString(dir.resolve("site-a.hex"), hex + "\n");
            java.nio.file.Files.writeString(dir.resolve("broken.hex"), "not-hex-at-all");

            Map<String, String> env = base();
            env.put("BP_SECRET_PROVIDER", "file");
            env.put("BP_SECRET_DIR", dir.toString());
            env.remove("BP_ALLOW_ENV_SECRETS");
            assertNotNull(load(env));

            PlatformMain.KeySecretSource source =
                PlatformMain.KeySecretSource.fromEnvironment((Function<String, String>) env::get);
            assertEquals(hex, java.util.HexFormat.of().formatHex(source.secretFor("site-a")));

            // Unknown, malformed, hostile and empty key ids all resolve to nothing. The request verifier
            // turns that into a single opaque INVALID, so the distinction must never leak a secret.
            assertNull(source.secretFor("absent"));
            assertNull(source.secretFor("broken"));
            assertNull(source.secretFor("../../windows/win.ini"));
            assertNull(source.secretFor("..\\..\\windows\\win.ini"));
            assertNull(source.secretFor(""));
            assertNull(source.secretFor(null));
        } finally {
            try (var walk = java.nio.file.Files.walk(dir)) {
                for (Path p : (Iterable<Path>) walk::iterator) {
                    try { java.nio.file.Files.deleteIfExists(p); } catch (IOException ignored) { }
                }
            }
        }
    }
}
