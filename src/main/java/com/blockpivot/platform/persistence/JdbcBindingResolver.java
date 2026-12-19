package com.blockpivot.platform.persistence;

import com.blockpivot.platform.http.PlatformHttpApi;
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

/**
 * PostgreSQL-backed site binding resolution: keyId to active binding plus scoped grants.
 * The HMAC secret is provisioned out-of-band (schema stores no key material); callers must wipe returned bytes.
 * Fail-closed: unknown keys, non-active bindings, or accounts without grants resolve to null.
 */
public final class JdbcBindingResolver {
    @FunctionalInterface public interface SecretSource { byte[] secretFor(String keyId); }
    private static final String BINDING_SQL = "SELECT id, site_id, account_id, status FROM site_bindings WHERE key_id = ?";
    // Expired grants are deliberately NOT filtered out here. PlatformRbac.authorize distinguishes
    // DENY_EXPIRED from DENY_PERMISSION, which is what tells an operator "your grant lapsed" instead
    // of "you never had this permission". Filtering in SQL collapsed both into the latter.
    private static final String GRANTS_SQL = "SELECT role_code, site_id, expires_at FROM account_role_grants WHERE account_id = ?";
    private final DataSource dataSource;private final SecretSource secrets;
    public JdbcBindingResolver(DataSource dataSource,SecretSource secrets){this.dataSource=Objects.requireNonNull(dataSource);this.secrets=Objects.requireNonNull(secrets);}
    /** Resolves the binding for PlatformHttpApi; any lookup failure resolves to null (fail-closed). */
    public PlatformHttpApi.BoundSite resolve(String keyId){
        if(keyId==null||!keyId.matches("[A-Za-z0-9._-]{1,64}"))return null;
        try(Connection connection=dataSource.getConnection()){
            UUIDIds ids;
            try(PreparedStatement statement=connection.prepareStatement(BINDING_SQL)){
                statement.setString(1,keyId);
                try(ResultSet rows=statement.executeQuery()){
                    if(!rows.next())return null;
                    ids=new UUIDIds(rows.getObject("site_id",java.util.UUID.class),rows.getObject("account_id",java.util.UUID.class));
                    if(!"active".equals(rows.getString("status")))return null;
                }
            }
            if(ids.accountId()==null||ids.siteId()==null)return null;
            // Sorted so the principal's grant order - and therefore any response or audit text that
            // echoes it - is identical across JVM runs. Set.copyOf would discard the ordering, so the
            // sorted set is wrapped unmodifiable instead.
            Set<PlatformRbac.Grant> grants=new java.util.TreeSet<>(java.util.Comparator
                .comparing((PlatformRbac.Grant g)->g.role().name())
                .thenComparing(g->g.siteId()==null?"":g.siteId().toString()));
            try(PreparedStatement statement=connection.prepareStatement(GRANTS_SQL)){
                statement.setObject(1,ids.accountId());
                try(ResultSet rows=statement.executeQuery()){
                    while(rows.next()){
                        PlatformRbac.Role role=PlatformRbac.Role.fromCode(rows.getString("role_code"));
                        java.util.UUID grantSite=rows.getObject("site_id",java.util.UUID.class);
                        // Carry the real expiry through. Hardcoding null here made
                        // PlatformRbac's expired-grant branch unreachable: a lapsed grant was
                        // indistinguishable from a permanent one and authorised indefinitely.
                        Timestamp expiresAt=rows.getTimestamp("expires_at");
                        if(role!=null)grants.add(new PlatformRbac.Grant(role,grantSite,expiresAt==null?null:expiresAt.toInstant()));
                    }
                }
            }
            if(grants.isEmpty())return null;
            PlatformRbac.Principal principal=new PlatformRbac.Principal(ids.accountId(),true,java.util.Collections.unmodifiableSet(grants));
            return new PlatformHttpApi.BoundSite(principal,ids.siteId());
        }catch(SQLException|RuntimeException failure){return null;}
    }
    /**
     * Secret lookup for HmacRequestVerifier wiring; wipe after use. Unknown keys return null.
     *
     * <p>Status is deliberately NOT filtered here. The machine protocol's {@code POST /v1/site/authorize}
     * and {@code .../heartbeat} must be able to verify a signature from a suspended or revoked site so
     * they can return the authoritative authorization state instead of a bare 401; authorisation itself
     * is still decided after verification (this class's {@link #resolve} requires active, and the
     * machine handler checks its own directory). Returning the secret for a non-active key grants
     * nothing: verification alone never authorises.
     */
    public byte[] secretFor(String keyId){
        if(keyId==null||!keyId.matches("[A-Za-z0-9._-]{1,64}"))return null;
        try(Connection connection=dataSource.getConnection()){
            try(PreparedStatement statement=connection.prepareStatement("SELECT status FROM site_bindings WHERE key_id = ?")){
                statement.setString(1,keyId);
                try(ResultSet rows=statement.executeQuery()){
                    if(!rows.next())return null;
                }
            }
            return secrets.secretFor(keyId);
        }catch(SQLException|RuntimeException failure){return null;}
    }
    private record UUIDIds(java.util.UUID siteId,java.util.UUID accountId) { }
}
