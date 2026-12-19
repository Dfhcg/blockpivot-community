package com.blockpivot.platform.persistence;

import com.blockpivot.platform.security.PlatformRbac;
import org.junit.jupiter.api.Test;
import javax.sql.DataSource;
import java.lang.reflect.Proxy;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Grant mapping in {@link JdbcBindingResolver}, driven by a fake JDBC driver.
 *
 * <p>This is NOT a PostgreSQL test. The fake returns scripted rows so the resolver's row-to-principal
 * mapping is observable; no SQL is parsed or executed.
 *
 * <p>The defect pinned here: the resolver hardcoded {@code expiresAt} to null on every grant while
 * also filtering expired rows out in SQL. Both halves hid the same thing - a lapsed grant became
 * indistinguishable from a permanent one, so {@code PlatformRbac}'s expired-grant branch was dead
 * code and an expired administrator authorised forever.
 */
class JdbcBindingResolverTest {
    private static final UUID SITE = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID ACCOUNT = UUID.fromString("33333333-3333-4333-8333-333333333333");

    private record Script(String bindingStatus, List<Object[]> grantRows) { }

    private static PlatformRbac.Principal resolve(Script script) {
        var bound = new JdbcBindingResolver(fake(script), key -> new byte[32]).resolve("key_1");
        return bound == null ? null : bound.principal();
    }

    @Test void expiredGrantIsReportedNotSilentlyDropped() {
        Instant past = Instant.now().minusSeconds(3600);
        PlatformRbac.Principal principal = resolve(new Script("active",
            Collections.singletonList(new Object[]{"SITE_ADMIN", SITE, past})));
        assertNotNull(principal, "an expired grant must still resolve so the denial can be explained");
        assertEquals(past, principal.grants().iterator().next().expiresAt(), "expiry must be carried through");
        assertEquals(PlatformRbac.Decision.DENY_EXPIRED,
            PlatformRbac.authorize(principal, SITE, PlatformRbac.Permission.SITE_READ, Instant.now()));
    }

    @Test void permanentAndFutureGrantsAllow() {
        PlatformRbac.Principal permanent = resolve(new Script("active",
            Collections.singletonList(new Object[]{"SITE_ADMIN", SITE, null})));
        assertNotNull(permanent);
        assertNull(permanent.grants().iterator().next().expiresAt());
        assertEquals(PlatformRbac.Decision.ALLOW,
            PlatformRbac.authorize(permanent, SITE, PlatformRbac.Permission.SITE_READ, Instant.now()));

        Instant future = Instant.now().plusSeconds(3600);
        PlatformRbac.Principal expiring = resolve(new Script("active",
            Collections.singletonList(new Object[]{"SITE_ADMIN", SITE, future})));
        assertNotNull(expiring);
        assertEquals(future, expiring.grants().iterator().next().expiresAt());
        assertEquals(PlatformRbac.Decision.ALLOW,
            PlatformRbac.authorize(expiring, SITE, PlatformRbac.Permission.SITE_READ, Instant.now()));
    }

    @Test void nonActiveBindingsAndEmptyGrantsResolveToNull() {
        for (String status : List.of("suspended", "revoked", "pending")) {
            assertNull(resolve(new Script(status, Collections.singletonList(new Object[]{"SITE_ADMIN", SITE, null}))),
                status + " binding must fail closed");
        }
        assertNull(resolve(new Script("active", Collections.<Object[]>emptyList())));
    }

    @Test void unknownRoleCodesAreSkipped() {
        PlatformRbac.Principal principal = resolve(new Script("active", Arrays.<Object[]>asList(
            new Object[]{"NOT_A_ROLE", SITE, null}, new Object[]{"SITE_ADMIN", SITE, null})));
        assertNotNull(principal);
        assertEquals(1, principal.grants().size());
    }

    @Test void principalSortsGrantsRegardlessOfInputOrder() {
        // PlatformRbac.Principal used to call Set.copyOf, which randomises iteration order per JVM
        // run. A same-process repeat test cannot see that, so assert the ordering property directly
        // on several input permutations instead of relying on repeated construction.
        List<PlatformRbac.Grant> pool = List.of(
            new PlatformRbac.Grant(PlatformRbac.Role.SITE_VIEWER, SITE, null),
            new PlatformRbac.Grant(PlatformRbac.Role.SITE_ADMIN, SITE, null),
            new PlatformRbac.Grant(PlatformRbac.Role.PLATFORM_ADMIN, null, null));
        List<List<PlatformRbac.Grant>> permutations = List.of(
            List.of(pool.get(0), pool.get(1), pool.get(2)),
            List.of(pool.get(2), pool.get(1), pool.get(0)),
            List.of(pool.get(1), pool.get(2), pool.get(0)),
            List.of(pool.get(2), pool.get(0), pool.get(1)));
        for (List<PlatformRbac.Grant> permutation : permutations) {
            var principal = new PlatformRbac.Principal(ACCOUNT, true, new java.util.LinkedHashSet<>(permutation));
            StringBuilder order = new StringBuilder();
            for (PlatformRbac.Grant grant : principal.grants()) order.append(grant.role().name()).append('|');
            assertEquals("PLATFORM_ADMIN|SITE_ADMIN|SITE_VIEWER|", order.toString(),
                "grant order must be canonical for input order " + permutation);
        }
    }

    @Test void grantOrderIsDeterministic() {
        List<Object[]> rows = new ArrayList<>();
        rows.add(new Object[]{"SITE_VIEWER", SITE, null});
        rows.add(new Object[]{"SITE_ADMIN", SITE, null});
        rows.add(new Object[]{"PLATFORM_ADMIN", null, null});
        Set<String> orders = new HashSet<>();
        for (int run = 0; run < 5; run++) {
            StringBuilder order = new StringBuilder();
            for (PlatformRbac.Grant grant : resolve(new Script("active", rows)).grants()) {
                order.append(grant.role().name()).append('|');
            }
            orders.add(order.toString());
        }
        assertEquals(1, orders.size(), "grant order must not vary between resolutions");
        assertEquals("PLATFORM_ADMIN|SITE_ADMIN|SITE_VIEWER|", orders.iterator().next());
    }

    @Test void malformedKeyIdsNeverReachTheDatabase() {
        var resolver = new JdbcBindingResolver(fake(new Script("active",
            Collections.singletonList(new Object[]{"SITE_ADMIN", SITE, null}))), key -> new byte[32]);
        assertNull(resolver.resolve(null));
        assertNull(resolver.resolve("bad key!"));
        assertNull(resolver.resolve("a".repeat(65)));
    }

    // --- fake JDBC driver: scripted rows only, no SQL understanding ---

    private static DataSource fake(Script script) {
        return (DataSource) Proxy.newProxyInstance(JdbcBindingResolverTest.class.getClassLoader(),
            new Class<?>[]{DataSource.class}, (proxy, method, args) -> {
                if (method.getName().equals("getConnection")) return connection(script);
                if (method.getName().equals("toString")) return "FakeDataSource";
                return null;
            });
    }

    private static Connection connection(Script script) {
        return (Connection) Proxy.newProxyInstance(JdbcBindingResolverTest.class.getClassLoader(),
            new Class<?>[]{Connection.class}, (proxy, method, args) -> {
                if (method.getName().equals("prepareStatement")) return statement(script, (String) args[0]);
                return null;
            });
    }

    private static PreparedStatement statement(Script script, String sql) {
        var sqlRef = new AtomicReference<>(sql);
        return (PreparedStatement) Proxy.newProxyInstance(JdbcBindingResolverTest.class.getClassLoader(),
            new Class<?>[]{PreparedStatement.class}, (proxy, method, args) -> {
                if (method.getName().equals("executeQuery")) return resultset(script, sqlRef.get());
                return null;
            });
    }

    private static ResultSet resultset(Script script, String sql) {
        boolean binding = sql.contains("site_bindings");
        List<Object[]> rows = new ArrayList<>();
        if (binding) rows.add(new Object[]{UUID.randomUUID(), SITE, ACCOUNT, script.bindingStatus()});
        else rows.addAll(script.grantRows());
        var cursor = new int[]{-1};
        return (ResultSet) Proxy.newProxyInstance(JdbcBindingResolverTest.class.getClassLoader(),
            new Class<?>[]{ResultSet.class}, (proxy, method, args) -> {
                switch (method.getName()) {
                    case "next": return ++cursor[0] < rows.size();
                    case "getString":
                        if (binding && "status".equals(args[0])) return rows.get(cursor[0])[3];
                        if (!binding && "role_code".equals(args[0])) return rows.get(cursor[0])[0];
                        return null;
                    case "getObject":
                        if ("site_id".equals(args[0])) return rows.get(cursor[0])[1];
                        if (binding && "account_id".equals(args[0])) return rows.get(cursor[0])[2];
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