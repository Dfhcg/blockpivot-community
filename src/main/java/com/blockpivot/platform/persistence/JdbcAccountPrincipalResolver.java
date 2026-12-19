package com.blockpivot.platform.persistence;

import com.blockpivot.platform.security.PlatformRbac;
import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Resolves an authenticated account (e.g. from a session token) to its RBAC principal.
 * Fail-closed: unknown/non-active accounts or accounts without unexpired grants resolve to null.
 */
public final class JdbcAccountPrincipalResolver {
    private static final String ACCOUNT_SQL = "SELECT status FROM accounts WHERE id = ?";
    private static final String GRANTS_SQL = "SELECT role_code, site_id, expires_at FROM account_role_grants WHERE account_id = ?";
    private final DataSource dataSource;
    public JdbcAccountPrincipalResolver(DataSource dataSource){this.dataSource=Objects.requireNonNull(dataSource);}
    /** @return principal with unexpired grants, or null when the account is unknown/inactive/grant-less or lookup fails. */
    public PlatformRbac.Principal resolve(UUID accountId){
        if(accountId==null)return null;
        try(Connection connection=dataSource.getConnection()){
            try(PreparedStatement statement=connection.prepareStatement(ACCOUNT_SQL)){
                statement.setObject(1,accountId);
                try(ResultSet rows=statement.executeQuery()){
                    if(!rows.next()||!"active".equals(rows.getString("status")))return null;
                }
            }
            Set<PlatformRbac.Grant> grants=new LinkedHashSet<>();
            try(PreparedStatement statement=connection.prepareStatement(GRANTS_SQL)){
                statement.setObject(1,accountId);
                try(ResultSet rows=statement.executeQuery()){
                    while(rows.next()){
                        PlatformRbac.Role role=PlatformRbac.Role.fromCode(rows.getString("role_code"));
                        java.util.UUID grantSite=rows.getObject("site_id",java.util.UUID.class);
                        // Carry the real expiry through, exactly as JdbcBindingResolver now does. The
                        // SQL no longer filters lapsed rows, so this field is what lets PlatformRbac
                        // report DENY_EXPIRED instead of pretending the grant never existed.
                        Timestamp expiresAt=rows.getTimestamp("expires_at");
                        if(role!=null)grants.add(new PlatformRbac.Grant(role,grantSite,expiresAt==null?null:expiresAt.toInstant()));
                    }
                }
            }
            if(grants.isEmpty())return null;
            return new PlatformRbac.Principal(accountId,true,grants);
        }catch(SQLException|RuntimeException failure){return null;}
    }
}
