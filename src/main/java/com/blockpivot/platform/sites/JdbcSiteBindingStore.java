package com.blockpivot.platform.sites;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * PostgreSQL access to {@code site_bindings}, reads and writes.
 *
 * <p>Every query takes the site scope as a bound parameter inside the {@code WHERE} clause. Filtering
 * in Java after the fact would let {@code LIMIT} count rows belonging to other sites - producing short
 * pages - and would pull foreign rows into memory where a later bug could render them. The post-query
 * re-check on {@code siteId} is defence against a driver or view that ignores the predicate.
 *
 * <p>No method here reads or writes key material: the contract keeps the HMAC secret in a KMS-isolated
 * store and the table holds only {@code key_id}.
 *
 * <p>Writes follow {@link SiteBindingWriter}: inserts never overwrite, and status changes are
 * compare-and-switch on the status and version the caller read, so a stale operator request cannot
 * silently win a race against a revocation.
 */
public final class JdbcSiteBindingStore implements SiteBindingWriter {
    /** Hard cap mirroring the other list endpoints so one query cannot produce an unbounded body. */
    public static final int MAX_LIST_LIMIT = 200;

    /** {@code fingerprint_digest} is a fixed-width hash; the schema enforces 32 bytes. */
    public static final int FINGERPRINT_BYTES = 32;

    private static final String LIST_BY_SITE_SQL =
        "SELECT site_id, account_id, key_id, status, fingerprint_digest, last_seen_at, grace_days, version, bound_at "
        + "FROM site_bindings WHERE site_id = ? ORDER BY bound_at DESC, key_id ASC LIMIT ? OFFSET ?";

    private static final String LIST_ALL_SQL =
        "SELECT site_id, account_id, key_id, status, fingerprint_digest, last_seen_at, grace_days, version, bound_at "
        + "FROM site_bindings ORDER BY bound_at DESC, key_id ASC LIMIT ? OFFSET ?";

    private static final String FIND_ONE_SQL =
        "SELECT site_id, account_id, key_id, status, fingerprint_digest, last_seen_at, grace_days, version, bound_at "
        + "FROM site_bindings WHERE site_id = ? AND key_id = ?";

    /**
     * Creates a binding. Both {@code created_at} and {@code updated_at} are left to the schema defaults
     * so the database clock - not the application host - stamps them, matching the contract's stance
     * that platform time is authoritative. {@code ON CONFLICT DO NOTHING} covers both unique constraints
     * ({@code site_id} and {@code key_id}) with one statement; the zero row count is the answer.
     */
    private static final String INSERT_SQL =
        "INSERT INTO site_bindings (id, site_id, account_id, key_id, fingerprint_digest, status, "
        + "last_seen_at, grace_days, version, bound_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) "
        + "ON CONFLICT DO NOTHING";

    /**
     * Builds the compare-and-switch update. Optional columns are built in or left out rather than bound
     * as untyped NULLs: PostgreSQL rejects {@code SET x = ?} with a null binary parameter as an
     * unresolvable type, and a {@code COALESCE(?, col)} form hides that failure behind a driver-specific
     * cast. Omitting the assignment keeps the stored value and the statement plainly typed.
     */
    static String switchSql(boolean setFingerprint, boolean setBoundAt) {
        StringBuilder assignments = new StringBuilder("status = ?");
        if (setFingerprint) assignments.append(", fingerprint_digest = ?");
        if (setBoundAt) assignments.append(", bound_at = ?");
        // last_seen_at is deliberately absent: it belongs to the heartbeat, and an administrative status
        // change must not look like evidence that the site is still talking to us.
        assignments.append(", version = version + 1, updated_at = now()");
        return "UPDATE site_bindings SET " + assignments;
    }

    /** Where clause for {@link #switchSql}: the row must still be the one the caller read. */
    private static final String SWITCH_WHERE = " WHERE site_id = ? AND key_id = ? AND status = ? AND version = ?";

    private final DataSource dataSource;

    public JdbcSiteBindingStore(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
    }

    /** Lists bindings for one site; {@code siteId} is mandatory because site callers are always scoped. */
    public List<SiteBinding> listBySite(UUID siteId, int limit, int offset) {
        Objects.requireNonNull(siteId, "siteId");
        return query(LIST_BY_SITE_SQL, siteId, clamp(limit), Math.max(0, offset));
    }

    /**
     * Lists bindings across all sites. Only reachable for platform administrators, and the caller is
     * responsible for that check - this method has no way to know who is asking.
     */
    public List<SiteBinding> listAll(int limit, int offset) {
        return query(LIST_ALL_SQL, null, clamp(limit), Math.max(0, offset));
    }

    /** Finds one binding by site and key id; null when absent. */
    public SiteBinding find(UUID siteId, String keyId) {
        if (siteId == null || keyId == null) return null;
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(FIND_ONE_SQL)) {
            statement.setObject(1, siteId);
            statement.setString(2, keyId);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return null;
                SiteBinding binding = read(rows);
                // Defence in depth: never return a row whose site differs from the one requested.
                return binding != null && siteId.equals(binding.siteId()) ? binding : null;
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("Site binding lookup failed", failure);
        }
    }

    private List<SiteBinding> query(String sql, UUID siteId, int limit, int offset) {
        List<SiteBinding> bindings = new ArrayList<>();
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            int index = 1;
            if (siteId != null) statement.setObject(index++, siteId);
            statement.setInt(index++, limit);
            statement.setInt(index, offset);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    SiteBinding binding = read(rows);
                    if (binding == null) continue;
                    if (siteId != null && !siteId.equals(binding.siteId())) continue;
                    bindings.add(binding);
                }
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("Site binding query failed", failure);
        }
        return bindings;
    }

    private static SiteBinding read(ResultSet rows) throws SQLException {
        UUID siteId = rows.getObject("site_id", UUID.class);
        if (siteId == null) return null;
        // Nullable by schema and by meaning: account_id is unset until the binding is claimed, and
        // bound_at is unset until it is activated. Dropping such a row hid the one record an operator
        // needs in order to complete the binding.
        UUID accountId = rows.getObject("account_id", UUID.class);
        byte[] digest = rows.getBytes("fingerprint_digest");
        Timestamp lastSeen = rows.getTimestamp("last_seen_at");
        Timestamp boundAt = rows.getTimestamp("bound_at");
        String keyId = rows.getString("key_id");
        String status = rows.getString("status");
        // Unknown statuses and malformed key ids throw in the record; treat them as absent rows rather
        // than failing the whole listing, so one corrupt row cannot hide the rest.
        try {
            return new SiteBinding(siteId, accountId, keyId, status,
                digest == null ? null : java.util.HexFormat.of().formatHex(digest),
                lastSeen == null ? null : lastSeen.toInstant(),
                rows.getInt("grace_days"), rows.getLong("version"),
                boundAt == null ? null : boundAt.toInstant());
        } catch (IllegalArgumentException malformed) {
            return null;
        }
    }

    /**
     * Inserts {@code binding} and reports whether a row appeared. A conflict on either unique key
     * returns false instead of throwing, because "that key id already belongs to a site" is an expected
     * administrative answer, not an infrastructure failure.
     */
    @Override public boolean insert(SiteBinding binding) {
        Objects.requireNonNull(binding, "binding");
        byte[] digest = binding.fingerprintDigestHex() == null ? null
            : java.util.HexFormat.of().parseHex(binding.fingerprintDigestHex());
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(INSERT_SQL)) {
            statement.setObject(1, UUID.randomUUID());
            statement.setObject(2, binding.siteId());
            statement.setObject(3, binding.accountId());
            statement.setString(4, binding.keyId());
            statement.setBytes(5, digest);
            statement.setString(6, binding.status());
            statement.setTimestamp(7, binding.lastSeenAt() == null ? null
                : Timestamp.from(binding.lastSeenAt()));
            statement.setInt(8, binding.graceDays());
            statement.setLong(9, binding.version());
            statement.setTimestamp(10, binding.boundAt() == null ? null
                : Timestamp.from(binding.boundAt()));
            return statement.executeUpdate() == 1;
        } catch (SQLException failure) {
            throw new IllegalStateException("Site binding insert failed", failure);
        }
    }

    /** Compare-and-switch; see {@link SiteBindingWriter}. Returns rows updated (0 or 1). */
    @Override public int switchStatus(UUID siteId, String keyId, String expectedStatus, long expectedVersion,
                                      String newStatus, byte[] fingerprintDigest, Instant boundAt) {
        Objects.requireNonNull(siteId, "siteId");
        Objects.requireNonNull(newStatus, "newStatus");
        if (expectedStatus == null || !SiteBinding.STATUSES.contains(expectedStatus)) {
            // The caller must say which status it read: an unqualified switch would let a stale request
            // move a revoked binding back to active.
            throw new IllegalArgumentException("Unknown expected status");
        }
        if (!SiteBinding.STATUSES.contains(newStatus)) throw new IllegalArgumentException("Unknown status");
        if (keyId == null || !keyId.matches("[A-Za-z0-9._-]{1,64}")) {
            throw new IllegalArgumentException("Invalid key id");
        }
        if (fingerprintDigest != null && fingerprintDigest.length != FINGERPRINT_BYTES) {
            throw new IllegalArgumentException("Fingerprint digest must be 32 bytes");
        }
        boolean setFingerprint = fingerprintDigest != null;
        boolean setBound = boundAt != null;
        String sql = switchSql(setFingerprint, setBound) + SWITCH_WHERE;
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            int index = 1;
            statement.setString(index++, newStatus);
            if (setFingerprint) statement.setBytes(index++, fingerprintDigest);
            if (setBound) statement.setTimestamp(index++, Timestamp.from(boundAt));
            statement.setObject(index++, siteId);
            statement.setString(index++, keyId);
            statement.setString(index++, expectedStatus);
            statement.setLong(index, expectedVersion);
            return statement.executeUpdate();
        } catch (SQLException failure) {
            throw new IllegalStateException("Site binding status switch failed", failure);
        }
    }

    private static int clamp(int limit) {
        return limit < 1 ? 1 : Math.min(limit, MAX_LIST_LIMIT);
    }
}