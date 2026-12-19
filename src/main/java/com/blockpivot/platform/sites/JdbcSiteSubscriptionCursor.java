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
 * PostgreSQL access for the refresh projection's subscription cursor.
 *
 * <p>One statement. The join is the whole point: the subscription is selected through the binding's
 * account ({@code s.site_id = b.site_id AND s.account_id = b.account_id}), so a site with several
 * accounts can only ever get the row belonging to the account its key is bound to. {@code
 * subscriptions} is unique on (site_id, account_id) and {@code site_bindings} is unique on key_id, so
 * the join produces at most one row; no ORDER BY is needed and none is used.
 *
 * <p>{@code b.status = 'active'} is in the WHERE clause rather than being checked afterwards, so a
 * suspended or revoked binding cannot return subscription state even if the caller forgets to check.
 *
 * <p>A malformed row is treated as absent (null) instead of throwing: one corrupt subscription must
 * not turn every refresh into a 500. A SQL failure does throw, because that is an infrastructure
 * fault the caller must not mistake for "no subscription". This is deliberately the opposite of the
 * operator route ({@link com.blockpivot.platform.persistence.JdbcSubscriptionReader}), which reports a
 * row it cannot represent: a site degrades safely by losing a projection, while an operator shown
 * "no subscription" for a broken row is being misinformed.
 *
 * <p>{@code s.read_only_until} is selected since migration 002; a {@code read_only} row without a
 * horizon fails {@link Row}'s validation and is treated as absent, never defaulted.
 */
public final class JdbcSiteSubscriptionCursor implements SiteSubscriptionCursor {

    private static final String SQL =
        "SELECT s.status, s.expires_at, s.grace_until, s.read_only_until, s.version "
        + "FROM subscriptions s JOIN site_bindings b "
        + "ON b.site_id = s.site_id AND b.account_id = s.account_id "
        + "WHERE s.site_id = ? AND b.key_id = ? AND b.status = 'active'";

    private final DataSource dataSource;

    public JdbcSiteSubscriptionCursor(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
    }

    @Override public Row findByKeyBinding(UUID siteId, String keyId) {
        Objects.requireNonNull(siteId, "siteId");
        if (keyId == null || !keyId.matches("[A-Za-z0-9._-]{1,64}")) return null;
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(SQL)) {
            statement.setObject(1, siteId);
            statement.setString(2, keyId);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return null;
                Timestamp expiresAt = rows.getTimestamp("expires_at");
                Timestamp graceUntil = rows.getTimestamp("grace_until");
                Timestamp readOnlyUntil = rows.getTimestamp("read_only_until");
                Instant expires = expiresAt == null ? null : expiresAt.toInstant();
                Instant grace = graceUntil == null ? null : graceUntil.toInstant();
                Instant readOnly = readOnlyUntil == null ? null : readOnlyUntil.toInstant();
                try {
                    return new Row(rows.getString("status"), expires, grace, readOnly, rows.getLong("version"));
                } catch (IllegalArgumentException malformed) {
                    return null;
                }
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("Site subscription cursor lookup failed", failure);
        }
    }
}
