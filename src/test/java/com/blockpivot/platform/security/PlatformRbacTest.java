package com.blockpivot.platform.security;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class PlatformRbacTest {
    private static final Instant NOW = Instant.parse("2026-12-16T00:00:00Z");
    @Test void enforcesRoleAndSiteBoundaries() {
        UUID a=UUID.randomUUID(), b=UUID.randomUUID();
        var viewer=new PlatformRbac.Principal(UUID.randomUUID(),true,Set.of(new PlatformRbac.Grant(PlatformRbac.Role.SITE_VIEWER,a,null)));
        assertEquals(PlatformRbac.Decision.ALLOW,PlatformRbac.authorize(viewer,a,PlatformRbac.Permission.AUDIT_READ,NOW));
        assertEquals(PlatformRbac.Decision.DENY_SCOPE,PlatformRbac.authorize(viewer,b,PlatformRbac.Permission.AUDIT_READ,NOW));
        assertEquals(PlatformRbac.Decision.DENY_PERMISSION,PlatformRbac.authorize(viewer,a,PlatformRbac.Permission.CARD_ISSUE,NOW));
        assertThrows(PlatformRbac.AuthorizationDeniedException.class,()->PlatformRbac.require(viewer,a,PlatformRbac.Permission.CARD_ISSUE,NOW));
    }
    @Test void rejectsInactiveAndExpiredGrantsAndLimitsGrantManagement() {
        UUID site=UUID.randomUUID();
        var inactive=new PlatformRbac.Principal(UUID.randomUUID(),false,Set.of(new PlatformRbac.Grant(PlatformRbac.Role.SITE_ADMIN,site,null)));
        assertEquals(PlatformRbac.Decision.DENY_INACTIVE,PlatformRbac.authorize(inactive,site,PlatformRbac.Permission.CARD_ISSUE,NOW));
        var expired=new PlatformRbac.Principal(UUID.randomUUID(),true,Set.of(new PlatformRbac.Grant(PlatformRbac.Role.SITE_ADMIN,site,NOW)));
        assertEquals(PlatformRbac.Decision.DENY_EXPIRED,PlatformRbac.authorize(expired,site,PlatformRbac.Permission.CARD_ISSUE,NOW));
        assertFalse(PlatformRbac.mayManageGrant(expired,site,PlatformRbac.Role.SITE_ADMIN,NOW));
        assertThrows(IllegalArgumentException.class,()->new PlatformRbac.Grant(PlatformRbac.Role.SITE_ADMIN,null,null));
        assertThrows(IllegalArgumentException.class,()->new PlatformRbac.Grant(PlatformRbac.Role.PLATFORM_ADMIN,site,null));
    }
    @Test void platformAdminIsGlobalButSiteRolesCannotGrantGlobalAdmin() {
        UUID site=UUID.randomUUID();
        var admin=new PlatformRbac.Principal(UUID.randomUUID(),true,Set.of(new PlatformRbac.Grant(PlatformRbac.Role.PLATFORM_ADMIN,null,null)));
        assertEquals(PlatformRbac.Decision.ALLOW,PlatformRbac.authorize(admin,site,PlatformRbac.Permission.ORDER_MARK_PAID,NOW));
        assertTrue(PlatformRbac.mayManageGrant(admin,site,PlatformRbac.Role.PLATFORM_ADMIN,NOW));
        var siteAdmin=new PlatformRbac.Principal(UUID.randomUUID(),true,Set.of(new PlatformRbac.Grant(PlatformRbac.Role.SITE_ADMIN,site,null)));
        assertFalse(PlatformRbac.mayManageGrant(siteAdmin,site,PlatformRbac.Role.PLATFORM_ADMIN,NOW));
        assertFalse(PlatformRbac.mayManageGrant(siteAdmin,UUID.randomUUID(),PlatformRbac.Role.SITE_VIEWER,NOW));
    }
}
