package com.blockpivot.platform.persistence;

import com.blockpivot.platform.security.PlatformRbac;
import org.junit.jupiter.api.Test;
import javax.sql.DataSource;
import java.lang.reflect.Proxy;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Grant mapping in {@link JdbcAccountPrincipalResolver}, driven by a fake JDBC driver.
 *
 * <p>This is NOT a PostgreSQL test. The fake returns scripted rows so the resolver's row-to-principal
 * mapping is observable; no SQL is parsed or executed.
 *
 * <p>This resolver sits on the session-authentication path - every Bearer request resolves through
 * it - so it carried the same hardcoded-null expiry defect as {@code JdbcBindingResolver}, with a
 * wider blast radius.
 */
class JdbcAccountPrincipalResolverTest {
    private static final UUID SITE = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID ACCOUNT = UUID.fromString("33333333-3333-4333-8333-333333333333");

    private record Script(String accountStatus, List<Object[]> grantRows) { }

    private static PlatformRbac.Principal resolve(Script script) {
        return new JdbcAccountPrincipalResolver(fake(script)).resolve(ACCOUNT);
    }

    @Test void expiredGrantYieldsDenyExpired() {
        Instant past = Instant.now().minusSeconds(3600);
        PlatformRbac.Principal principal = resolve(new Script("active",
            Collections.singletonList(new Object[]{"SITE_ADMIN", SITE, past})));
        assertNotNull(principal);
        assertEquals(past, principal.grants().iterator().next().expiresAt());
        assertEquals(PlatformRbac.Decision.DENY_EXPIRED,
            PlatformRbac.authorize(principal, SITE, PlatformRbac.Permission.SITE_READ, Instant.now()));
    }

    @Test void permanentGrantAllows() {
        PlatformRbac.Principal principal = resolve(new Script("active",
            Collections.singletonList(new Object[]{"SITE_ADMIN", SITE, null})));
        assertNotNull(principal);
        assertNull(principal.grants().iterator().next().expiresAt());
        assertEquals(PlatformRbac.Decision.ALLOW,
            PlatformRbac.authorize(principal, SITE, PlatformRbac.Permission.SITE_READ, Instant.now()));
    }

    @Test void inactiveAccountResolvesToNull() {
        for (String status : List.of("suspended", "disabled", "pending")) {
            assertNull(resolve(new Script(status,
                Collections.singletonList(new Object[]{"SITE_ADMIN", SITE, null}))), status + " account must fail closed");
        }
    }

    @Test void noGrantsResolvesToNull() {
        assertNull(resolve(new Script("active", Collections.<Object[]>emptyList())));
    }

    @Test void unknownRoleIsSkipped() {
        PlatformRbac.Principal principal = resolve(new Script("active", Arrays.<Object[]>asList(
            new Object[]{"BOGUS", SITE, null}, new Object[]{"SITE_VIEWER", SITE, null})));
        assertNotNull(principal);
        assertEquals(1, principal.grants().size());
        assertEquals(PlatformRbac.Role.SITE_VIEWER, principal.grants().iterator().next().role());
    }

    // --- fake JDBC driver: scripted rows only, no SQL understanding ---

    private static DataSource fake(Script script) {
        return (DataSource) Proxy.newProxyInstance(JdbcAccountPrincipalResolverTest.class.getClassLoader(),
            new Class<?>[]{DataSource.class}, (proxy, method, args) -> {
                if (method.getName().equals("getConnection")) return connection(script);
                if (method.getName().equals("toString")) return "FakeDataSource";
                return null;
            });
    }

    private static Connection connection(Script script) {
        return (Connection) Proxy.newProxyInstance(JdbcAccountPrincipalResolverTest.class.getClassLoader(),
            new Class<?>[]{Connection.class}, (proxy, method, args) -> {
                if (method.getName().equals("prepareStatement")) return statement(script, (String) args[0]);
                return null;
            });
    }

    private static PreparedStatement statement(Script script, String sql) {
        return (PreparedStatement) Proxy.newProxyInstance(JdbcAccountPrincipalResolverTest.class.getClassLoader(),
            new Class<?>[]{PreparedStatement.class}, (proxy, method, args) -> {
                if (method.getName().equals("executeQuery")) return resultset(script, sql);
                return null;
            });
    }

    private static ResultSet resultset(Script script, String sql) {
        boolean account = sql.contains("accounts");
        List<Object[]> rows = new ArrayList<>();
        if (account) rows.add(new Object[]{script.accountStatus()});
        else rows.addAll(script.grantRows());
        var cursor = new int[]{-1};
        return (ResultSet) Proxy.newProxyInstance(JdbcAccountPrincipalResolverTest.class.getClassLoader(),
            new Class<?>[]{ResultSet.class}, (proxy, method, args) -> {
                switch (method.getName()) {
                    case "next": return ++cursor[0] < rows.size();
                    case "getString":
                        if (account && "status".equals(args[0])) return rows.get(cursor[0])[0];
                        if (!account && "role_code".equals(args[0])) return rows.get(cursor[0])[0];
                        return null;
                    case "getObject":
                        if ("site_id".equals(args[0])) return rows.get(cursor[0])[1];
                        return null;
                    case "getTimestamp":
                        if ("expires_at".equals(args[0])) {
                            Object value = rows.get(cursor[0])[2];
                            return value == null ? null : Timestamp.from((Instant) value);
                        }
                        return null;
                    default: return null;
                }
            });
    }
}