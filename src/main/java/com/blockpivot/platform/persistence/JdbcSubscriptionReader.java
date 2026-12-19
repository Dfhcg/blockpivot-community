package com.blockpivot.platform.persistence;

import com.blockpivot.platform.subscriptions.SubscriptionStateMachine;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import javax.sql.DataSource;

/**
 * Operator-facing subscription lookup: {@code GET /v1/site/subscription}.
 *
 * <p><b>Which row.</b> {@code subscriptions} is unique on (site_id, account_id), so a site can hold one
 * subscription per account. The projection this route shows is the one belonging to the account the
 * site is bound to, hence the join on {@code b.account_id = s.account_id}. {@code site_bindings.site_id}
 * is unique, so the join produces at most one row and no ORDER BY is needed. A binding with
 * {@code account_id IS NULL} (a pending row) matches nothing - SQL equality with NULL is unknown - which
 * is the right answer: a site that has not been claimed has no account whose subscription to show.
 *
 * <p><b>Why the binding's status is not filtered here.</b> The refresh cursor
 * ({@link com.blockpivot.platform.sites.JdbcSiteSubscriptionCursor}) requires {@code b.status = 'active'}
 * because it feeds an authorisation decision for a machine; an operator looking at a suspended site still
 * needs to see its subscription state. The RBAC check on the route is what authorises this read.
 *
 * <p><b>Malformed rows throw, unlike the cursor.</b> The cursor turns an unrepresentable row into "no
 * subscription" because refusing to issue a projection degrades the site safely. On this route the reader
 * is the only thing between an operator and the truth: answering 404 for a row that exists but says
 * {@code read_only} without a horizon would tell them "no subscription" when the stored data is broken.
 * The row's problem is written to stderr and the route answers 500.
 */
public final class JdbcSubscriptionReader {

    private static final String SQL =
        "SELECT s.id, s.status, s.expires_at, s.grace_until, s.read_only_until, s.version "
        + "FROM subscriptions s JOIN site_bindings b "
        + "ON b.site_id = s.site_id AND b.account_id = s.account_id "
        + "WHERE s.site_id = ?";

    private final DataSource dataSource;

    public JdbcSubscriptionReader(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
    }

    /** Returns the subscription of the account this site is bound to, or null when there is none. */
    public SubscriptionStateMachine.Subscription find(UUID siteId) {
        Objects.requireNonNull(siteId, "siteId");
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(SQL)) {
            statement.setObject(1, siteId);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return null;
                return map(rows, siteId);
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("Subscription lookup failed", failure);
        }
    }

    private static SubscriptionStateMachine.Subscription map(ResultSet rows, UUID siteId) throws SQLException {
        UUID id = uuid(rows.getObject("id"));
        String status = rows.getString("status");
        SubscriptionStateMachine.State state;
        try {
            // The column is lower-case by CHECK constraint; the enum is upper-case. Accepting only the
            // exact written form here keeps a typo from silently reading as some other state.
            state = status == null ? null : SubscriptionStateMachine.State.valueOf(status.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unknown) {
            state = null;
        }
        Timestamp expiresAt = rows.getTimestamp("expires_at");
        Timestamp graceUntil = rows.getTimestamp("grace_until");
        Timestamp readOnlyUntil = rows.getTimestamp("read_only_until");
        long version = rows.getLong("version");
        boolean versionMissing = rows.wasNull();
        if (id == null || state == null || expiresAt == null || versionMissing) {
            throw malformed(siteId, "required column missing or not representable");
        }
        try {
            return new SubscriptionStateMachine.Subscription(id, state, expiresAt.toInstant(),
                graceUntil == null ? null : graceUntil.toInstant(),
                readOnlyUntil == null ? null : readOnlyUntil.toInstant(), version);
        } catch (IllegalArgumentException inconsistent) {
            // e.g. status=read_only without read_only_until, or status=grace without grace_until.
            throw malformed(siteId, inconsistent.getMessage());
        }
    }

    private static UUID uuid(Object value) {
        if (value instanceof UUID uuid) return uuid;
        if (value instanceof String text && !text.isBlank()) {
            try {
                return UUID.fromString(text.trim());
            } catch (IllegalArgumentException malformed) {
                return null;
            }
        }
        return null;
    }

    private static IllegalStateException malformed(UUID siteId, String reason) {
        // The site id is safe to log (it is the scope the operator asked for); the reason is a fixed
        // string from the model, never row content, so no subscription data ends up in the log.
        System.err.println("BLOCKPIVOT_SUBSCRIPTION_ROW_INVALID site=" + siteId + " reason=" + reason);
        return new IllegalStateException("Subscription row is not representable: " + reason);
    }
}
