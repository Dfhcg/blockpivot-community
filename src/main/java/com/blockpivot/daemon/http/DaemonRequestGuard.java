package com.blockpivot.daemon.http;

import com.blockpivot.daemon.security.AddressRateLimiter;
import com.blockpivot.daemon.security.ApiKeyAuthenticator;
import com.sun.net.httpserver.HttpExchange;

/** Enforces transport policy, bounded rate limit and daemon API-key authentication. */
final class DaemonRequestGuard {
    enum Decision { ALLOW, TLS_REQUIRED, RATE_LIMITED, AUTH_DENIED }
    private final ApiKeyAuthenticator auth;
    private final AddressRateLimiter limiter;
    private final boolean tlsListener;
    DaemonRequestGuard(ApiKeyAuthenticator auth,AddressRateLimiter limiter,boolean tlsListener){this.auth=auth;this.limiter=limiter;this.tlsListener=tlsListener;}
    Decision check(HttpExchange ex,boolean tlsEnabled){
        if(tlsListener!=tlsEnabled)return Decision.TLS_REQUIRED;
        if(!tlsEnabled&&!(ex.getRemoteAddress().getAddress().isLoopbackAddress()&&ex.getLocalAddress().getAddress().isLoopbackAddress()))return Decision.TLS_REQUIRED;
        if(!limiter.allow(ex.getRemoteAddress().getAddress()))return Decision.RATE_LIMITED;
        if(!auth.authenticate(ex.getRequestHeaders().getFirst("X-BP-Daemon-Key")))return Decision.AUTH_DENIED;
        return Decision.ALLOW;
    }
}
