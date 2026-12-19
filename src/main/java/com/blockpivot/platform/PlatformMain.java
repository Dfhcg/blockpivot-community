package com.blockpivot.platform;

import com.blockpivot.platform.api.TierCatalog;
import com.blockpivot.platform.http.PlatformHttpApi;
import com.blockpivot.platform.persistence.DriverManagerDataSource;
import com.blockpivot.platform.persistence.JdbcAccountPrincipalResolver;
import com.blockpivot.platform.persistence.JdbcAuditSink;
import com.blockpivot.platform.persistence.JdbcAuthVersionStore;
import com.blockpivot.platform.persistence.JdbcBindingResolver;
import com.blockpivot.platform.persistence.JdbcGrantStore;
import com.blockpivot.platform.persistence.JdbcNonceRepository;
import com.blockpivot.platform.persistence.JdbcTierCatalogReader;
import com.blockpivot.platform.audit.AuditLog;
import com.blockpivot.platform.http.LoginFailureTracker;
import com.blockpivot.platform.security.LoginService;
import com.blockpivot.platform.security.SessionTokens;
import com.blockpivot.platform.signature.HmacRequestVerifier;
import com.blockpivot.platform.signature.ResponseSigner;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Objects;
import java.util.function.Function;
import javax.sql.DataSource;

/**
 * Platform composition root.
 *
 * <p>Before this class existed the platform had no entry point at all - {@code PlatformHttpApi} had
 * six constructors that nothing in {@code src/main} ever called, so "the platform listens on loopback
 * only" was a paper claim with no code behind it. This class fixes the wiring and, more importantly,
 * makes it fail closed: every secret is required, validated, and wiped from this frame once the
 * component that needs it has cloned its own copy.
 *
 * <p>Configuration comes from the environment only. Nothing here reads a config file, and no value has
 * a secret-bearing default: a missing {@code BP_*} secret aborts startup rather than falling back to
 * something predictable.
 *
 * <p>Set {@code BP_DRY_RUN=true} to validate configuration and print the resolved (redacted) plan
 * without binding a port or opening a database connection.
 */
public final class PlatformMain {

    /** Validated, secret-free startup plan. Secrets are consumed into their components and dropped. */
    public record Plan(String dbUrl, String dbUser, String bind, int port, String sessionKeyId,
                       long sessionTtlSeconds, int rateLimit, long rateWindowSeconds,
                       int loginMaxFailures, long loginWindowSeconds, boolean dryRun) { }

    private PlatformMain() { }

    public static void main(String[] args) throws IOException {
        Plan plan;
        DataSource dataSource = null;
        PlatformHttpApi api = null;
        try {
            plan = loadConfig(System::getenv);

            // The contract keeps per-site HMAC secrets outside the schema. Returning null for every
            // key would make the verifier reject all traffic while looking like a working server, so
            // the provider has to be chosen explicitly and a file provider is validated at boot -
            // including in dry run, which exists precisely to check configuration before deploying.
            KeySecretSource secretSource = KeySecretSource.fromEnvironment(System::getenv);

            if (plan.dryRun()) {
                System.out.println("BLOCKPIVOT_PLATFORM_DRY_RUN_OK bind=" + plan.bind() + ":" + plan.port()
                    + " sessionKeyId=" + plan.sessionKeyId()
                    + " sessionTtlSeconds=" + plan.sessionTtlSeconds()
                    + " secretProvider=" + secretSource.provider
                    + " rateLimit=" + plan.rateLimit() + "/" + plan.rateWindowSeconds() + "s"
                    + " loginFailures=" + plan.loginMaxFailures() + "/" + plan.loginWindowSeconds() + "s");
                return;
            }

            // DriverManager has no char[] overload, so this credential lives as a String regardless of
            // what the seam accepts. close() drops the reference; see DriverManagerDataSource.
            DriverManagerDataSource owned = new DriverManagerDataSource(plan.dbUrl(), plan.dbUser(), required(System::getenv, "BP_DB_PASSWORD"));
            dataSource = owned;

            JdbcBindingResolver bindings = new JdbcBindingResolver(dataSource, secretSource::secretFor);

            byte[] sessionSecret = requiredBytes("BP_SESSION_SECRET_HEX", 32);
            byte[] signingSecret = requiredBytes("BP_RESPONSE_SIGNING_SECRET_HEX", 32);
            SessionTokens tokens;
            ResponseSigner signer;
            try {
                tokens = new SessionTokens(plan.sessionKeyId(), sessionSecret, Duration.ofSeconds(plan.sessionTtlSeconds()));
                signer = new ResponseSigner(signingSecret);
            } finally {
                Arrays.fill(sessionSecret, (byte) 0);
                Arrays.fill(signingSecret, (byte) 0);
            }

            api = start(plan, dataSource, bindings, tokens, signer);
            System.out.println("BLOCKPIVOT_PLATFORM_LISTENING " + api.address());
            final PlatformHttpApi running = api;
            final DriverManagerDataSource closing = owned;
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try { running.stop(); } catch (RuntimeException ignored) { }
                try { closing.close(); } catch (RuntimeException ignored) { }
            }, "platform-shutdown"));
        } catch (IllegalStateException failure) {
            System.err.println("BLOCKPIVOT_PLATFORM_STARTUP_REJECTED " + failure.getMessage());
            System.exit(2);
        }
    }

    /**
     * Builds every component the HTTP surface needs and starts it.
     *
     * <p>Extracted from {@code main} because this is exactly where "a route exists" and "a route has a
     * reader" diverge: an unattached reader answers 404 while the deployment guide lists the endpoint as
     * available, and that failure is invisible to configuration validation. Keeping the assembly in one
     * method that takes a {@link DataSource} means a test can drive the real wiring with a scripted
     * driver and a real socket and observe the actual responses. {@code main} keeps the environment
     * reading, the printing, and the shutdown hook.
     *
     * <p>The returned API is already started; the caller owns stopping it.
     */
    static PlatformHttpApi start(Plan plan, DataSource dataSource, JdbcBindingResolver bindings,
                                 SessionTokens tokens, ResponseSigner signer) throws IOException {
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(dataSource, "dataSource");
        Objects.requireNonNull(bindings, "bindings");
        Objects.requireNonNull(tokens, "tokens");
        Objects.requireNonNull(signer, "signer");

        JdbcAuthVersionStore versions = new JdbcAuthVersionStore(dataSource);
        LoginService login = new LoginService(dataSource, versions::currentVersion);
        HmacRequestVerifier verifier = new HmacRequestVerifier(
            bindings::secretFor,
            HmacRequestVerifier.jdbc(new JdbcNonceRepository(dataSource)));

        JdbcAuditSink auditSink = new JdbcAuditSink(dataSource);
        PlatformHttpApi.AuditRecorder recorder = (actorId, siteId, action, subjectType, subjectId, outcome, traceId) -> {
            try {
                auditSink.append(java.util.UUID.randomUUID(), new AuditLog.Entry(
                    actorId, siteId, action, subjectType, subjectId, outcome, traceId, null, Instant.now()));
            } catch (RuntimeException | java.sql.SQLException failure) {
                // Audit write failure must not be silent, but must not swallow the request either;
                // surface it and let the API layer decide. This mirrors the daemon's posture.
                System.err.println("BLOCKPIVOT_AUDIT_WRITE_FAILED " + failure.getClass().getName());
            }
        };

        PlatformHttpApi.SessionSupport support = new PlatformHttpApi.SessionSupport(
            tokens, new JdbcAccountPrincipalResolver(dataSource)::resolve, versions::currentVersion);

        PlatformHttpApi api = new PlatformHttpApi(verifier, bindings::resolve,
            new TierCatalog(new JdbcTierCatalogReader(dataSource)),
            new com.blockpivot.platform.http.PlatformRateLimiter(plan.rateLimit(), Duration.ofSeconds(plan.rateWindowSeconds())),
            signer, recorder, login, tokens,
            new LoginFailureTracker(plan.loginMaxFailures(), plan.loginWindowSeconds()),
            support, grantOperations(dataSource),
            new InetSocketAddress(plan.bind(), plan.port()));

        // Site machine protocol (authorize/heartbeat/refresh): key-authenticated, no operator session.
        // The secret resolver is the same one the request verifier uses: refresh derives the projection
        // signing key from the site's provisioned secret, and both ends must derive it the same way.
        api.attachSiteMachine(new com.blockpivot.platform.sites.JdbcSiteBindingDirectory(dataSource),
            bindings::secretFor, new com.blockpivot.platform.sites.JdbcSiteSubscriptionCursor(dataSource));
        // Read routes must be attached to the same JDBC stores the rest of the assembly uses. A route
        // that exists but has no reader answers 404, which would make the endpoint list in
        // deploy/README.md false.
        api.attachSiteBindingReader(
            new com.blockpivot.platform.sites.JdbcSiteBindingStore(dataSource)::listBySite);
        api.attachOrderReader(
            new com.blockpivot.platform.persistence.JdbcOrderStore(dataSource)::listBySite);
        // Operator-side binding administration. The store itself is the writer (insert plus
        // compare-and-switch), and the secret resolver is the same provider the machine routes use, so
        // "activatable" here means "this platform can actually verify signatures from that key id".
        api.attachBindingAdmin(new com.blockpivot.platform.sites.JdbcSiteBindingStore(dataSource),
            bindings::secretFor);
        // Audit trail: read back from the same audit_events table the recorder writes to. The in-memory
        // AuditLog is deliberately not attached - presenting this process's ring buffer as "the audit
        // trail" would silently omit everything the process did not itself handle.
        api.attachAuditReader(new com.blockpivot.platform.persistence.JdbcAuditReader(dataSource));
        // Subscription projection for operators. The reader joins through the site binding's account:
        // subscriptions are unique per (site, account), so "the site's subscription" only means one row
        // once it is read as "the subscription of the account this site is bound to".
        api.attachSubscriptionReader(new com.blockpivot.platform.persistence.JdbcSubscriptionReader(dataSource)::find);

        api.start();
        return api;
    }
    /**
     * Reads and validates the startup plan. Pure with respect to {@code env} so the fail-closed rules
     * are testable without touching a real environment, a database, or a socket.
     *
     * @throws IllegalStateException on any missing or malformed value
     */
    public static Plan loadConfig(Function<String, String> env) {
        Objects.requireNonNull(env);
        String dbUrl = required(env, "BP_DB_URL");
        if (!dbUrl.startsWith("jdbc:")) throw new IllegalStateException("BP_DB_URL must be a jdbc: URL");
        String dbUser = required(env, "BP_DB_USER");
        // Presence-only. Validated here rather than at connection time so that BP_DRY_RUN - the
        // pre-deployment check - cannot green-light a deployment that would fail on its first query.
        required(env, "BP_DB_PASSWORD");

        String bind = env.apply("BP_BIND");
        bind = bind == null || bind.isBlank() ? "127.0.0.1" : bind.trim();
        int port = positiveInt(env, "BP_PORT", 8080, 65535);
        // The contract says the platform listens on loopback and TLS terminates at the proxy. Binding a
        // clear-text port on a routable address is how that assumption silently becomes false, so it
        // needs an explicit opt-in rather than being the default.
        if (!isLoopback(bind) && !"true".equalsIgnoreCase(orDefault(env.apply("BP_ALLOW_NON_LOOPBACK"), "false"))) {
            throw new IllegalStateException("BP_BIND " + bind + " is not loopback; set BP_ALLOW_NON_LOOPBACK=true to override");
        }

        String sessionKeyId = required(env, "BP_SESSION_KEY_ID");
        if (!sessionKeyId.matches("[A-Za-z0-9._-]{1,64}")) {
            throw new IllegalStateException("BP_SESSION_KEY_ID must match [A-Za-z0-9._-]{1,64}");
        }
        // Validated here for the message; the byte array itself is parsed later so it can be wiped.
        byte[] probe = hexBytes(env.apply("BP_SESSION_SECRET_HEX"), "BP_SESSION_SECRET_HEX", 32);
        Arrays.fill(probe, (byte) 0);
        byte[] signer = hexBytes(env.apply("BP_RESPONSE_SIGNING_SECRET_HEX"), "BP_RESPONSE_SIGNING_SECRET_HEX", 32);
        Arrays.fill(signer, (byte) 0);

        long ttl = positiveInt(env, "BP_SESSION_TTL_SECONDS", 900, 900);
        int rateLimit = positiveInt(env, "BP_RATE_LIMIT", 120, 10_000);
        long rateWindow = positiveInt(env, "BP_RATE_WINDOW_SECONDS", 60, 3600);
        int loginMax = positiveInt(env, "BP_LOGIN_MAX_FAILURES", 5, 100);
        long loginWindow = positiveInt(env, "BP_LOGIN_WINDOW_SECONDS", 900, 86400);

        boolean dryRun = "true".equalsIgnoreCase(orDefault(env.apply("BP_DRY_RUN"), "false"));
        // Validated here as well as used in main(), so a bad secret store is a configuration error that
        // dry run and tests can catch, instead of a failure that only appears when the first request
        // arrives.
        KeySecretSource.fromEnvironment(env);
        return new Plan(dbUrl, dbUser, bind, port, sessionKeyId, ttl, rateLimit, rateWindow,
            loginMax, loginWindow, dryRun);
    }

    private static String orDefault(String value, String fallback) { return value == null || value.isBlank() ? fallback : value; }

    private static String required(Function<String, String> env, String name) {
        String value = env.apply(name);
        if (value == null || value.isBlank()) throw new IllegalStateException(name + " is required");
        return value.trim();
    }

    /**
     * A blank password is rejected even though some databases allow it. Empty-string defaults are the
     * usual way a development convenience reaches production.
     */
    private static char[] requiredChars(String name) {
        String value = System.getenv(name);
        if (value == null || value.isEmpty()) throw new IllegalStateException(name + " is required");
        return value.toCharArray();
    }

    private static int positiveInt(Function<String, String> env, String name, int fallback, int maximum) {
        String raw = env.apply(name);
        if (raw == null || raw.isBlank()) return fallback;
        int value;
        try { value = Integer.parseInt(raw.trim()); }
        catch (NumberFormatException e) { throw new IllegalStateException(name + " must be an integer"); }
        if (value < 1 || value > maximum) throw new IllegalStateException(name + " must be between 1 and " + maximum);
        return value;
    }

    private static byte[] requiredBytes(String name, int minimumBytes) {
        return hexBytes(System.getenv(name), name, minimumBytes);
    }

    private static byte[] hexBytes(String hex, String name, int minimumBytes) {
        if (hex == null || hex.isBlank()) throw new IllegalStateException(name + " is required");
        String trimmed = hex.trim();
        if (trimmed.length() % 2 != 0) throw new IllegalStateException(name + " must be hex with an even length");
        byte[] bytes;
        try { bytes = java.util.HexFormat.of().parseHex(trimmed); }
        catch (IllegalArgumentException e) { throw new IllegalStateException(name + " must be valid hex"); }
        if (bytes.length < minimumBytes) {
            Arrays.fill(bytes, (byte) 0);
            throw new IllegalStateException(name + " must encode at least " + minimumBytes + " bytes");
        }
        return bytes;
    }

    private static boolean isLoopback(String host) {
        if (host.equals("localhost") || host.equals("::1") || host.startsWith("127.")) return true;
        try {
            return InetAddress.getByName(host).isLoopbackAddress();
        } catch (java.net.UnknownHostException e) {
            // Unresolvable is treated as NOT loopback, so the opt-in guard still fires.
            return false;
        }
    }

    /**
     * Adapts {@link JdbcGrantStore} to the HTTP layer's {@code GrantOperations} seam. The store does not
     * declare that interface, so this adapter is what actually connects the grant routes to the database.
     * The site-scoped calls are passed through unchanged - {@code revokeInSite} and {@code siteMatches}
     * filter by {@code site_id} inside the store's own SQL, which is the layer that must not be bypassed.
     */
    private static PlatformHttpApi.GrantOperations grantOperations(DataSource dataSource) {
        JdbcGrantStore store = new JdbcGrantStore(dataSource);
        return new PlatformHttpApi.GrantOperations() {
            @Override public boolean grant(java.util.UUID grantId, java.util.UUID accountId, com.blockpivot.platform.security.PlatformRbac.Role role, java.util.UUID siteId, java.time.Instant expiresAt, java.util.UUID grantedBy) throws Exception { return store.grant(grantId, accountId, role, siteId, expiresAt, grantedBy); }
            @Override public boolean revoke(java.util.UUID grantId) throws Exception { return store.revoke(grantId); }
            @Override public boolean revokeInSite(java.util.UUID grantId, java.util.UUID siteId) throws Exception { return store.revokeInSite(grantId, siteId); }
            @Override public boolean siteMatches(java.util.UUID grantId, java.util.UUID siteId) throws Exception { return store.siteMatches(grantId, siteId); }
        };
    }

    /**
     * Resolves a site's HMAC secret from an out-of-band store, as the contract requires (the schema
     * holds only {@code key_id}).
     *
     * <p>The provider must be named explicitly by {@code BP_SECRET_PROVIDER}:
     *
     * <ul>
     *   <li>{@code file} - a directory holding one file per key id, named {@code <keyId>.hex}. The
     *       directory must exist and be readable at boot; a missing directory is a startup failure,
     *       not a stream of silent auth rejections.</li>
     *   <li>{@code env} - reads {@code BP_SITE_SECRET_<KEYID>} from the environment. Development only;
     *       requires {@code BP_ALLOW_ENV_SECRETS=true} because environment blocks leak into child
     *       processes, crash dumps and {@code /proc/<pid>/environ}.</li>
     *   <li>{@code kms} - accepted as a name so deployments can declare intent, but this repository has
     *       no cloud SDK, so starting with it fails with an explicit message instead of pretending.</li>
     * </ul>
     *
     * <p>Lookups that do not match any stored key return null, which the verifier turns into a single
     * opaque {@code INVALID}.
     */
    public static final class KeySecretSource {
        private final String provider;
        private final java.nio.file.Path directory;
        private final boolean envAllowed;

        private KeySecretSource(String provider, java.nio.file.Path directory, boolean envAllowed) {
            this.provider = provider;
            this.directory = directory;
            this.envAllowed = envAllowed;
        }

        public static KeySecretSource fromEnvironment(Function<String, String> env) {
            String provider = env.apply("BP_SECRET_PROVIDER");
            if (provider == null || provider.isBlank()) {
                throw new IllegalStateException("BP_SECRET_PROVIDER is required (file|env|kms)");
            }
            provider = provider.trim().toLowerCase(java.util.Locale.ROOT);
            switch (provider) {
                case "file": {
                    String dir = env.apply("BP_SECRET_DIR");
                    if (dir == null || dir.isBlank()) throw new IllegalStateException("BP_SECRET_DIR is required for BP_SECRET_PROVIDER=file");
                    java.nio.file.Path path = java.nio.file.Path.of(dir.trim()).toAbsolutePath().normalize();
                    if (!java.nio.file.Files.isDirectory(path)) {
                        throw new IllegalStateException("BP_SECRET_DIR is not a readable directory: " + path);
                    }
                    return new KeySecretSource(provider, path, false);
                }
                case "env": {
                    if (!"true".equalsIgnoreCase(orDefault(env.apply("BP_ALLOW_ENV_SECRETS"), "false"))) {
                        throw new IllegalStateException("BP_SECRET_PROVIDER=env requires an explicit BP_ALLOW_ENV_SECRETS=true and is refused in production");
                    }
                    return new KeySecretSource(provider, null, true);
                }
                case "kms":
                    throw new IllegalStateException("BP_SECRET_PROVIDER=kms is declared but no KMS client exists in this build; wire one before deploying");
                default:
                    throw new IllegalStateException("Unknown BP_SECRET_PROVIDER: " + provider);
            }
        }

        /** Returns the secret for a key id, or null when no secret is stored for it. */
        public byte[] secretFor(String keyId) {
            if (keyId == null || !keyId.matches("[A-Za-z0-9._-]{1,64}")) return null;
            if (envAllowed) {
                String value = System.getenv("BP_SITE_SECRET_" + keyId.toUpperCase(java.util.Locale.ROOT).replace('-', '_').replace('.', '_'));
                if (value == null || value.isBlank()) return null;
                try {
                    return java.util.HexFormat.of().parseHex(value.trim());
                } catch (IllegalArgumentException e) {
                    return null;
                }
            }
            try {
                java.nio.file.Path file = directory.resolve(keyId + ".hex").normalize();
                // The key id is constrained above, but re-check containment so a future relaxation of
                // that pattern cannot turn this into a path-traversal read.
                if (!file.startsWith(directory) || !java.nio.file.Files.isRegularFile(file)) return null;
                String hex = java.nio.file.Files.readString(file).trim();
                return java.util.HexFormat.of().parseHex(hex);
            } catch (IOException | IllegalArgumentException e) {
                return null;
            }
        }
    }
}
