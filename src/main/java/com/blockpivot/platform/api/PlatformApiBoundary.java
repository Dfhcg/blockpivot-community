package com.blockpivot.platform.api;

import com.blockpivot.platform.security.PlatformRbac;
import com.blockpivot.platform.signature.HmacRequestVerifier;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Framework-neutral ordering boundary for signed platform calls and permission checks. */
public final class PlatformApiBoundary {
    public record SignedRequest(String method, String path, String rawQuery, long timestamp, String nonce,
                                byte[] body, String keyId, String signature) {
        public SignedRequest { body = body == null ? new byte[0] : body.clone(); }
        @Override public byte[] body() { return body.clone(); }
    }
    public record Authenticated(PlatformRbac.Principal principal, UUID siteId, UUID traceId) { }
    public enum Denial { AUTHENTICATION, REPLAY, AUTHORIZATION }
    public static final class BoundaryException extends SecurityException {
        private static final long serialVersionUID = 1L;
        private final Denial denial;
        public BoundaryException(Denial denial) { super("Request denied"); this.denial=denial; }
        public Denial denial() { return denial; }
    }
    private final HmacRequestVerifier signatures;
    public PlatformApiBoundary(HmacRequestVerifier signatures) { this.signatures=Objects.requireNonNull(signatures); }

    /** Enforces signature and nonce before identity binding, then checks operation permission. */
    public Authenticated authenticateAndAuthorize(SignedRequest request, String authenticatedAccountId,
                                                   PlatformRbac.Principal principal, UUID siteId,
                                                   PlatformRbac.Permission permission, Instant now) throws Exception {
        Objects.requireNonNull(request); Objects.requireNonNull(now);
        HmacRequestVerifier.Result result=signatures.verifyAndConsume(request.method(),request.path(),request.rawQuery(),request.timestamp(),request.nonce(),request.body(),request.keyId(),request.signature(),now);
        if(result==HmacRequestVerifier.Result.INVALID)throw new BoundaryException(Denial.AUTHENTICATION);
        if(result==HmacRequestVerifier.Result.REPLAY)throw new BoundaryException(Denial.REPLAY);
        if(principal==null||authenticatedAccountId==null||!principal.accountId().toString().equals(authenticatedAccountId))throw new BoundaryException(Denial.AUTHENTICATION);
        PlatformRbac.Decision decision=PlatformRbac.authorize(principal,siteId,permission,now);
        if(decision!=PlatformRbac.Decision.ALLOW)throw new BoundaryException(Denial.AUTHORIZATION);
        return new Authenticated(principal,siteId,UUID.randomUUID());
    }
}
