package com.blockpivot.platform.persistence;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;
import java.util.UUID;

/**
 * PostgreSQL-backed session-token support: auth-version lookup and global revocation via auth_version bump.
 * Fail-closed: unknown or non-active accounts resolve to version 0, which never matches a token version.
 */
public final class JdbcAuthVersionStore {
    private static final String SQL = "SELECT auth_version FROM accounts WHERE id = ? AND status = 'active'";
    private final DataSource dataSource;
    public JdbcAuthVersionStore(DataSource dataSource){this.dataSource=Objects.requireNonNull(dataSource);}
    /** Used by SessionTokens.verify as the AuthVersionLookup; returns 0 for unknown/locked/closed accounts. */
    public long currentVersion(UUID accountId) throws SQLException {
        if(accountId==null)return 0;
        try(Connection connection=dataSource.getConnection();PreparedStatement statement=connection.prepareStatement(SQL)){
            statement.setObject(1,accountId);
            try(ResultSet rows=statement.executeQuery()){
                return rows.next()?Math.max(0,rows.getLong("auth_version")):0;
            }
        }
    }
    /** Forces revocation of all tokens for the account by bumping auth_version; returns the new version. */
    public long revokeAll(UUID accountId) throws SQLException {
        if(accountId==null)throw new IllegalArgumentException("Invalid account");
        try(Connection connection=dataSource.getConnection();PreparedStatement statement=connection.prepareStatement("UPDATE accounts SET auth_version = auth_version + 1, updated_at = now() WHERE id = ? AND status = 'active' RETURNING auth_version")){
            statement.setObject(1,accountId);
            try(ResultSet rows=statement.executeQuery()){
                if(!rows.next())throw new SQLException("Account not active for revocation");
                return rows.getLong("auth_version");
            }
        }
    }
}
