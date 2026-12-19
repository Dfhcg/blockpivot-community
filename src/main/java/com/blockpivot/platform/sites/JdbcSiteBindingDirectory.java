package com.blockpivot.platform.sites;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import javax.sql.DataSource;

/**
 * PostgreSQL access for the site machine protocol.
 *
 * <p>Two statements only: resolve a key id to its binding, and move {@code last_seen_at} for an
 * active binding. Both scope by the key id in SQL - filtering after the fact would turn a wrong-site
 * lookup into a silent success.
 *
 * <p>Reads only the columns the protocol needs; no key material exists in this table. A row whose
 * status/version/grace values fail validation is treated as absent rather than throwing, so one
 * corrupt row cannot make every heartbeat 500.
 */
public final class JdbcSiteBindingDirectory implements SiteBindingDirectory {

    private static final String FIND_BY_KEY_SQL =
        "SELECT site_id, key_id, status, fingerprint_digest, last_seen_at, grace_days, version "
        + "FROM site_bindings WHERE key_id = ?";

    // status = 'active' is in the WHERE clause, not checked afterwards: a suspended key must not
    // move last_seen_at even if a later check forgot to look.
    private static final String TOUCH_SQL =
        "UPDATE site_bindings SET last_seen_at = ?, updated_at = now() "
        + "WHERE site_id = ? AND key_id = ? AND status = 'active'";

    private final DataSource dataSource;

    public JdbcSiteBindingDirectory(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
    }

    @Override public KeyBinding findByKeyId(String keyId) {
        if (keyId == null || !keyId.matches("[A-Za-z0-9._-]{1,64}")) return null;
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(FIND_BY_KEY_SQL)) {
            statement.setString(1, keyId);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return null;
                UUID siteId = rows.getObject("site_id", UUID.class);
                byte[] digest = rows.getBytes("fingerprint_digest");
                Timestamp lastSeen = rows.getTimestamp("last_seen_at");
                String status = rows.getString("status");
                String returnedKey = rows.getString("key_id");
                if (siteId == null || returnedKey == null) return null;
                // Defence in depth: the row must be the key we asked for.
                if (!keyId.equals(returnedKey)) return null;
                try {
                    return new KeyBinding(siteId, returnedKey, status,
                        digest == null ? null : java.util.HexFormat.of().formatHex(digest),
                        rows.getInt("grace_days"), rows.getLong("version"),
                        lastSeen == null ? null : lastSeen.toInstant());
                } catch (IllegalArgumentException malformed) {
                    return null;
                }
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("Site binding lookup failed", failure);
        }
    }

    @Override public boolean touchLastSeen(UUID siteId, String keyId, Instant at) {
        Objects.requireNonNull(siteId, "siteId");
        Objects.requireNonNull(keyId, "keyId");
        Objects.requireNonNull(at, "at");
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(TOUCH_SQL)) {
            statement.setTimestamp(1, Timestamp.from(at));
            statement.setObject(2, siteId);
            statement.setString(3, keyId);
            return statement.executeUpdate() == 1;
        } catch (SQLException failure) {
            throw new IllegalStateException("Site heartbeat update failed", failure);
        }
    }
}
