package com.blockpivot.platform.security;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Pure decision layer for grant management requests; HTTP layer supplies the actor principal.
 * Site admins may only manage grants within their own site and only non-platform roles.
 */
public final class GrantPolicy {
    private GrantPolicy() { }
    public static Result authorize(PlatformRbac.Principal actor,UUID targetSite,PlatformRbac.Role roleToGrant,Instant now){
        if(actor==null||!actor.active())return Result.DENY_INACTIVE;
        if(roleToGrant==null)return Result.DENY_PERMISSION;
        if(roleToGrant==PlatformRbac.Role.PLATFORM_ADMIN)return Result.DENY_SCOPE;
        if(targetSite==null)return Result.DENY_SCOPE;
        return PlatformRbac.mayManageGrant(actor,targetSite,roleToGrant,now)?Result.ALLOW:Result.DENY_SCOPE;
    }
    public enum Result { ALLOW, DENY_INACTIVE, DENY_SCOPE, DENY_PERMISSION }
}
