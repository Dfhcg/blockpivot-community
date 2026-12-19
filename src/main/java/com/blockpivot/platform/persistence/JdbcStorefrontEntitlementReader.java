package com.blockpivot.platform.persistence;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import javax.sql.DataSource;

/**
 * Reads the tier an account bought on the PHP storefront and maps it to the
 * platform capability set (docs/phase-10-tiers-permissions.md).
 *
 * <p>The storefront publishes (tier_code, expires_at) into
 * {@code storefront_entitlements}; this reader is the only consumer. Expired rows
 * degrade to FREE instead of being hidden: an account that paid last month still
 * has a row, and treating absence as "never paid" would misreport a lapsed
 * business tier as an error. Unknown tier codes throw rather than guessing, so a
 * storefront writing codes this deployment does not know about is visible.
 */
public final class JdbcStorefrontEntitlementReader {

    private static final String SQL =
        "SELECT tier_code, expires_at FROM storefront_entitlements WHERE account_email = ?";

    private final DataSource dataSource;

    public JdbcStorefrontEntitlementReader(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
    }

    /** Capability names as used by the platform tier catalog. */
    public Set<String> capabilitiesFor(String accountEmail, Instant now) {
        Objects.requireNonNull(accountEmail, "accountEmail");
        Objects.requireNonNull(now, "now");
        return capabilitiesFor(read(accountEmail), now);
    }

    static Set<String> capabilitiesFor(Row row, Instant now) {
        TierCode tier = (row == null || !row.expiresAt().isAfter(now)) ? TierCode.FREE : TierCode.of(row.tierCode());
        return tier.capabilities();
    }

    public Instant expiresAt(String accountEmail) {
        Row row = read(accountEmail);
        return row == null ? null : row.expiresAt();
    }

    private Row read(String accountEmail) {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(SQL)) {
            statement.setString(1, accountEmail.trim().toLowerCase(Locale.ROOT));
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return null;
                Timestamp expiresAt = rows.getTimestamp("expires_at");
                String tierCode = rows.getString("tier_code");
                if (expiresAt == null || tierCode == null || tierCode.isBlank()) {
                    throw new IllegalStateException("Storefront entitlement row is not representable");
                }
                return new Row(tierCode, expiresAt.toInstant());
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("Storefront entitlement lookup failed", failure);
        }
    }

    record Row(String tierCode, Instant expiresAt) {}

    public enum TierCode {
        FREE, PRO, BUSINESS;

        static TierCode of(String code) {
            try {
                return TierCode.valueOf(code.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException unknown) {
                throw new IllegalStateException("Unknown storefront tier code: " + code);
            }
        }

        Set<String> capabilities() {
            return switch (this) {
                case FREE -> Set.of("files.read", "files.write", "qq.binding", "login.plugin");
                case PRO -> Set.of("files.read", "files.write", "qq.binding", "login.plugin",
                    "mods.toggle", "memory.update", "frp.tunnels", "backup.custom",
                    "users.roles", "onebot.adapter");
                case BUSINESS -> Set.of("files.read", "files.write", "qq.binding", "login.plugin",
                    "mods.toggle", "memory.update", "frp.tunnels", "backup.custom",
                    "users.roles", "onebot.adapter", "onebot.reverse_ws", "onebot.markdown",
                    "mods.delete", "ai.operations", "map.3d", "users.fine_grained");
            };
        }
    }
}
