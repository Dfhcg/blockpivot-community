package com.blockpivot.platform.persistence;

import com.blockpivot.platform.security.PlatformRbac;
import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Insert-only grant persistence over account_role_grants. Revocation is modeled by setting
 * expires_at (rows are never deleted). Callers must pass PlatformRbac.mayManageGrant first.
 */
public final class JdbcGrantStore {
    private static final String INSERT_SQL = "INSERT INTO account_role_grants (id, account_id, role_code, site_id, expires_at, granted_by) VALUES (?, ?, ?, ?, ?, ?)";
    private static final String SCOPED_REVOKE_SQL = "UPDATE account_role_grants SET expires_at = now() WHERE id = ? AND site_id = ? AND (expires_at IS NULL OR expires_at > now()) RETURNING id";
    private final DataSource dataSource;
    public JdbcGrantStore(DataSource dataSource){this.dataSource=Objects.requireNonNull(dataSource);}
    /** Grants a site-scoped role. PLATFORM_ADMIN (global) grants are rejected here; only schema/UI flows may manage them. */
    public boolean grant(UUID grantId,UUID accountId,PlatformRbac.Role role,UUID siteId,Instant expiresAt,UUID grantedBy) throws SQLException {
        if(grantId==null||accountId==null||role==null)throw new IllegalArgumentException("Invalid grant");
        if(role==PlatformRbac.Role.PLATFORM_ADMIN||siteId==null)throw new IllegalArgumentException("Only site-scoped grants are managed by this API");
        try(Connection connection=dataSource.getConnection();PreparedStatement statement=connection.prepareStatement(INSERT_SQL)){
            statement.setObject(1,grantId);statement.setObject(2,accountId);statement.setString(3,role.name());statement.setObject(4,siteId);
            statement.setTimestamp(5,expiresAt==null?null:Timestamp.from(expiresAt));statement.setObject(6,grantedBy);
            return statement.executeUpdate()==1;
        }
    }
    /** Global revoke is forbidden; site admins must use site-scoped revoke. */
    public boolean revoke(UUID grantId) throws SQLException {
        throw new SQLException("Use revokeInSite(grantId, siteId)");
    }
    /** Site-scoped revoke; callers must authorize the site before calling. */
    public boolean revokeInSite(UUID grantId,UUID siteId) throws SQLException {
        if(grantId==null||siteId==null)throw new IllegalArgumentException("Invalid grant id");
        try(Connection connection=dataSource.getConnection();PreparedStatement statement=connection.prepareStatement(SCOPED_REVOKE_SQL)){
            statement.setObject(1,grantId);statement.setObject(2,siteId);
            try(ResultSet rows=statement.executeQuery()){return rows.next();}
        }
    }
    /** Checks whether the grant row exists and belongs to siteId. */
    public boolean siteMatches(UUID grantId,UUID siteId) throws SQLException {
        if(grantId==null||siteId==null)return false;
        try(Connection connection=dataSource.getConnection();PreparedStatement statement=connection.prepareStatement("SELECT 1 FROM account_role_grants WHERE id = ? AND site_id = ?")){
            statement.setObject(1,grantId);statement.setObject(2,siteId);
            try(ResultSet rows=statement.executeQuery()){return rows.next();}
        }
    }
}
