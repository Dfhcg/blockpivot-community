package com.blockpivot.platform.http;

import com.blockpivot.platform.api.PlatformError;
import com.blockpivot.platform.api.TierCatalog;
import com.blockpivot.platform.security.PlatformRbac;
import com.blockpivot.platform.signature.HmacRequestVerifier;
import com.blockpivot.platform.signature.ResponseSigner;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Minimal JDK-HttpServer platform boundary. TLS termination and reverse-proxy deployment are phase 8;
 * this listener must not be exposed publicly without TLS.
 */
public final class PlatformHttpApi {
    /** Resolves the authenticated site binding; returns null for unknown or revoked keys. */
    @FunctionalInterface public interface PrincipalResolver { BoundSite resolve(String keyId) throws Exception; }
    public record BoundSite(PlatformRbac.Principal principal, UUID siteId) { }
    public static final int MAX_BODY=0,MAX_HEADER_VALUE=256;
    /**
     * Validity window stamped on each issued projection. Fifteen minutes matches the offline
     * degradation default; it is a constant rather than configuration because a deployment that wants
     * a different window also has to change the site's policy, and a mismatch between the two is how
     * a healthy site ends up read-only.
     */
    private static final java.time.Duration PROJECTION_VALIDITY=java.time.Duration.ofMinutes(15);
    private final HttpServer server;private final HmacRequestVerifier verifier;private final PrincipalResolver principals;
    private final TierCatalog catalog;private final PlatformRateLimiter limiter;private final ResponseSigner responder;private volatile com.blockpivot.platform.audit.AuditLog auditLog;private volatile OrderReader orderReader;private volatile SubscriptionReader subscriptionReader;private volatile SiteBindingReader siteBindingReader;private final AuditRecorder recorder;private volatile com.blockpivot.platform.audit.AuditReader auditReader;private final com.blockpivot.platform.security.LoginService loginService;private final com.blockpivot.platform.security.SessionTokens sessions;private final LoginFailureTracker loginFailures;private final SessionSupport sessionSupport;private final GrantOperations grants;private volatile com.blockpivot.platform.sites.SiteBindingDirectory siteMachine;private volatile java.util.function.Function<String,byte[]> machineSecrets;private volatile com.blockpivot.platform.sites.SiteSubscriptionCursor subscriptionCursor;private volatile com.blockpivot.platform.sites.BindingLifecycle bindingAdmin;private final ExecutorService executor;private final AtomicBoolean started=new AtomicBoolean();
    public PlatformHttpApi(HmacRequestVerifier verifier,PrincipalResolver principals,TierCatalog catalog,PlatformRateLimiter limiter,int port)throws IOException{
        this(verifier,principals,catalog,limiter,new InetSocketAddress("127.0.0.1",port));
    }
    /** Binds loopback by default; public exposure requires the phase 8 TLS deployment. */
    public PlatformHttpApi(HmacRequestVerifier verifier,PrincipalResolver principals,TierCatalog catalog,PlatformRateLimiter limiter,InetSocketAddress bindAddress)throws IOException{
        this(verifier,principals,catalog,limiter,null,bindAddress);
    }
    /** @param responder optional; when present every response carries X-BP-Response-Signature and X-BP-Server-Time. */
    public PlatformHttpApi(HmacRequestVerifier verifier,PrincipalResolver principals,TierCatalog catalog,PlatformRateLimiter limiter,ResponseSigner responder,InetSocketAddress bindAddress)throws IOException{
        this(verifier,principals,catalog,limiter,responder,null,bindAddress);
    }
    /** @param recorder optional audit hook; invoked synchronously, failures are swallowed to keep the request path resilient (documented limitation). */
    public PlatformHttpApi(HmacRequestVerifier verifier,PrincipalResolver principals,TierCatalog catalog,PlatformRateLimiter limiter,ResponseSigner responder,AuditRecorder recorder,InetSocketAddress bindAddress)throws IOException{
        this(verifier,principals,catalog,limiter,responder,recorder,null,null,bindAddress);
    }
    /** @param loginService optional; when present (with sessions) enables POST /v1/auth/login. */
    public PlatformHttpApi(HmacRequestVerifier verifier,PrincipalResolver principals,TierCatalog catalog,PlatformRateLimiter limiter,ResponseSigner responder,AuditRecorder recorder,com.blockpivot.platform.security.LoginService loginService,com.blockpivot.platform.security.SessionTokens sessions,InetSocketAddress bindAddress)throws IOException{
        this(verifier,principals,catalog,limiter,responder,recorder,loginService,sessions,new LoginFailureTracker(5,900),bindAddress);
    }
    public PlatformHttpApi(HmacRequestVerifier verifier,PrincipalResolver principals,TierCatalog catalog,PlatformRateLimiter limiter,ResponseSigner responder,AuditRecorder recorder,com.blockpivot.platform.security.LoginService loginService,com.blockpivot.platform.security.SessionTokens sessions,LoginFailureTracker loginFailures,InetSocketAddress bindAddress)throws IOException{
        this(verifier,principals,catalog,limiter,responder,recorder,loginService,sessions,loginFailures,null,bindAddress);
    }
    /** @param sessionSupport optional; when present enables Bearer session-token authentication for GET routes. */
    public PlatformHttpApi(HmacRequestVerifier verifier,PrincipalResolver principals,TierCatalog catalog,PlatformRateLimiter limiter,ResponseSigner responder,AuditRecorder recorder,com.blockpivot.platform.security.LoginService loginService,com.blockpivot.platform.security.SessionTokens sessions,LoginFailureTracker loginFailures,SessionSupport sessionSupport,InetSocketAddress bindAddress)throws IOException{
        this(verifier,principals,catalog,limiter,responder,recorder,loginService,sessions,loginFailures,sessionSupport,null,bindAddress);
    }
    /** @param grants optional grant persistence; when present (with sessionSupport) enables POST /v1/site/grants and :revoke. */
    public PlatformHttpApi(HmacRequestVerifier verifier,PrincipalResolver principals,TierCatalog catalog,PlatformRateLimiter limiter,ResponseSigner responder,AuditRecorder recorder,com.blockpivot.platform.security.LoginService loginService,com.blockpivot.platform.security.SessionTokens sessions,LoginFailureTracker loginFailures,SessionSupport sessionSupport,GrantOperations grants,InetSocketAddress bindAddress)throws IOException{
        this.verifier=Objects.requireNonNull(verifier);this.principals=Objects.requireNonNull(principals);this.catalog=Objects.requireNonNull(catalog);this.limiter=Objects.requireNonNull(limiter);
        if(bindAddress==null||bindAddress.getAddress()==null)throw new IllegalArgumentException("Invalid bind address");
        this.server=HttpServer.create(bindAddress,128);this.executor=Executors.newFixedThreadPool(16);this.responder=responder;this.recorder=recorder;
        this.loginService=loginService;this.sessions=sessions;this.loginFailures=loginFailures==null?new LoginFailureTracker(5,900):loginFailures;this.sessionSupport=sessionSupport;this.grants=grants;
        server.setExecutor(executor);server.createContext("/v1/",this::dispatch);
    }
    /** Grant persistence adapter; implemented by JdbcGrantStore. */
    public interface GrantOperations {
        boolean grant(java.util.UUID grantId,java.util.UUID accountId,PlatformRbac.Role role,java.util.UUID siteId,java.time.Instant expiresAt,java.util.UUID grantedBy) throws Exception;
        boolean revoke(java.util.UUID grantId) throws Exception;
        /** Site-scoped revoke; implementations must filter by site_id in SQL. */
        boolean revokeInSite(java.util.UUID grantId,java.util.UUID siteId) throws Exception;
        /** True when this grant belongs to the given site; used to authorize revoke by id. */
        boolean siteMatches(java.util.UUID grantId,java.util.UUID siteId) throws Exception;
    }
    /** Resolves an authenticated account to its RBAC principal; null means unknown/inactive/grant-less. */
    @FunctionalInterface public interface AccountPrincipalResolver { PlatformRbac.Principal resolve(UUID accountId); }
    public record SessionSupport(com.blockpivot.platform.security.SessionTokens tokens,AccountPrincipalResolver accountPrincipals,com.blockpivot.platform.security.SessionTokens.AuthVersionLookup versions) { }
    /** Read-only order listing adapter; implemented by JdbcOrderStore. */
    @FunctionalInterface public interface OrderReader { java.util.List<com.blockpivot.platform.orders.OrderService.Order> listBySite(java.util.UUID siteId,int limit,int offset) throws Exception; }
    /** Read-only site binding lookup; the site argument is mandatory so callers cannot widen scope. */
    @FunctionalInterface public interface SiteBindingReader { java.util.List<com.blockpivot.platform.sites.SiteBinding> list(UUID siteId,int limit,int offset) throws Exception; }
    /** Read-only subscription lookup adapter; returns null when the site has no subscription. */
    @FunctionalInterface public interface SubscriptionReader { com.blockpivot.platform.subscriptions.SubscriptionStateMachine.Subscription find(UUID siteId) throws Exception; }
    /** Records security-relevant request outcomes; implementations persist via JdbcAuditSink. */
    @FunctionalInterface public interface AuditRecorder { void record(String actorId,String siteId,String action,String subjectType,String subjectId,String outcome,String traceId); }
    /** Attaches the audit log backing {@code GET /v1/site/audit}; without it the route returns 404. */
    public void attachAuditLog(com.blockpivot.platform.audit.AuditLog log){this.auditLog=log;}
    /**
     * Attaches the persisted audit reader backing {@code GET /v1/site/audit}. When both a reader and the
     * in-memory log are present the reader wins: the ring buffer only holds this process's recent events,
     * and serving it as "the audit trail" on a deployment that has a durable table would be a lie.
     *
     * <p>Without either source the route answers 404 rather than an empty page - "no audit trail
     * configured" and "this site has no events" must not look the same to an operator.
     */
    public void attachAuditReader(com.blockpivot.platform.audit.AuditReader reader){this.auditReader=reader;}
    /** Attaches the order reader backing {@code GET /v1/site/orders}; without it the route returns 404. */
    public void attachOrderReader(OrderReader reader){this.orderReader=reader;}
    /** Attaches the subscription reader backing {@code GET /v1/site/subscription}; without it the route returns 404. */
    public void attachSubscriptionReader(SubscriptionReader reader){this.subscriptionReader=reader;}
    /** Attaches the site binding reader backing {@code GET /v1/site/bindings}; without it the route returns 404. */
    public void attachSiteBindingReader(SiteBindingReader reader){this.siteBindingReader=reader;}
    /**
     * Attaches the key-authenticated binding directory backing {@code POST /v1/site/authorize} and
     * {@code POST /v1/site/heartbeat}; without it both routes return 404.
     */
    public void attachSiteMachine(com.blockpivot.platform.sites.SiteBindingDirectory directory){this.siteMachine=directory;}
    /**
     * Attaches the pieces {@code POST /v1/site/refresh} needs beyond the directory: the resolver that
     * yields the site's provisioned secret (to derive the projection signing key) and the subscription
     * cursor. Both are required for a projection; without either, refresh answers 503 rather than
     * issuing a projection whose subscription version would be invented.
     */
    public void attachSiteMachine(com.blockpivot.platform.sites.SiteBindingDirectory directory,
                                  java.util.function.Function<String,byte[]> secretResolver,
                                  com.blockpivot.platform.sites.SiteSubscriptionCursor cursor){
        this.siteMachine=directory;this.machineSecrets=secretResolver;this.subscriptionCursor=cursor;
    }
    /**
     * Attaches the operator-side binding lifecycle used by {@code POST /v1/site/bindings:*}.
     *
     * <p>The secret resolver is required here for a reason unrelated to request verification: activating
     * a binding whose HMAC secret was never provisioned produces an {@code active} row that can only ever
     * answer 401, and nothing downstream can distinguish that from a client bug. Refusing activation when
     * the material is absent turns a silent operational dead end into one explicit operator error.
     */
    public void attachBindingAdmin(com.blockpivot.platform.sites.SiteBindingWriter writer,
                                   java.util.function.Function<String,byte[]> secretResolver){
        this.bindingAdmin=new com.blockpivot.platform.sites.BindingLifecycle(writer,secretResolver);
    }
    public void start(){if(started.compareAndSet(false,true))server.start();}
    public void stop(){if(started.compareAndSet(true,false)){server.stop(0);executor.shutdown();}}
    public InetSocketAddress address(){return server.getAddress();}
    private void dispatch(HttpExchange exchange)throws IOException{
        UUID traceId=UUID.randomUUID();
        String nonce=null;
        try{
            String method=exchange.getRequestMethod();String path=exchange.getRequestURI().getRawPath();String query=exchange.getRequestURI().getRawQuery();
            if(path.equals("/v1/auth/login")){handleLogin(exchange,method,traceId);return;}
            if(path.equals("/v1/site/grants")||path.equals("/v1/site/grants:revoke")){handleGrants(exchange,method,path,traceId);return;}
            // Operator-side binding administration, colon-suffixed actions like the grant routes. These
            // mutate authorisation, so they are session-authenticated and role-checked - never key-
            // authenticated: a leaked site key must not be able to activate or revoke its own binding.
            if(path.startsWith("/v1/site/bindings:")){handleBindingAdmin(exchange,method,path,traceId);return;}
            // Site machine endpoints authenticate with a site key over a signed body, not with an
            // operator session; they are POST-only and must be routed before the GET-only gate below.
            if(path.equals("/v1/site/authorize")||path.equals("/v1/site/heartbeat")||path.equals("/v1/site/refresh")){handleSiteMachine(exchange,method,path,query,traceId);return;}
            if(!"GET".equals(method)){sendError(exchange,405,PlatformError.Code.VALIDATION_FAILED,traceId,null);return;}
            if(exchange.getRequestBody().read()>=0){sendError(exchange,413,PlatformError.Code.VALIDATION_FAILED,traceId,null);return;}
            if(!limiter.allow(exchange.getRemoteAddress().getAddress(),Instant.now().getEpochSecond())){sendError(exchange,429,PlatformError.Code.AUTH_DENIED,traceId,null);return;}
            if(path.equals("/v1/site/audit")){handleAuditRead(exchange,query,traceId);return;}
            if(path.equals("/v1/site/orders")){handleOrderRead(exchange,query,traceId);return;}
            if(path.equals("/v1/site/subscription")){handleSubscriptionRead(exchange,traceId);return;}
            if(path.equals("/v1/site/bindings")){handleSiteBindingRead(exchange,query,traceId);return;}
            if(!path.equals("/v1/site/catalog/tiers")){sendError(exchange,404,PlatformError.Code.NOT_FOUND,traceId,null);return;}
            String authorization=exchange.getRequestHeaders().getFirst("Authorization");
            if(sessionSupport!=null&&authorization!=null&&authorization.startsWith("Bearer ")){
                String token=authorization.substring(7);
                if(token.isEmpty()||token.length()>1024){audit(null,null,"auth.bearer","session",null,"malformed",traceId);sendError(exchange,401,PlatformError.Code.AUTH_REQUIRED,traceId,null);return;}
                com.blockpivot.platform.security.SessionTokens.Session session=sessionSupport.tokens().verify(token,Instant.now(),sessionSupport.versions());
                if(session==null){audit(null,null,"auth.bearer","session",null,"invalid",traceId);sendError(exchange,401,PlatformError.Code.AUTH_REQUIRED,traceId,null);return;}
                PlatformRbac.Principal principal=sessionSupport.accountPrincipals().resolve(session.accountId());
                if(principal==null){audit(session.accountId().toString(),null,"auth.bearer","session",null,"no_grants",traceId);sendError(exchange,401,PlatformError.Code.AUTH_REQUIRED,traceId,null);return;}
                try{
                    // Bearer sessions are user-facing; target site is supplied as a query parameter (siteId).
                    String siteParam=exchange.getRequestHeaders().getFirst("X-BP-Site-Id");
                    UUID siteId=siteParam==null?null:tryParseUuid(siteParam);
                    if(siteId==null){audit(principal.accountId().toString(),null,"authz.denied","site",null,"missing_site",traceId);sendError(exchange,403,PlatformError.Code.FORBIDDEN,traceId,null);return;}
                    TierCatalog.Snapshot snapshot=catalog.read(principal,siteId,Instant.now());
                    byte[] body=jsonSnapshot(snapshot,traceId).getBytes(StandardCharsets.UTF_8);
                    audit(principal.accountId().toString(),siteId.toString(),"catalog.read","site",siteId.toString(),"ok",traceId);
                    sendResponse(exchange,200,body,null,traceId,null);return;
                }catch(PlatformRbac.AuthorizationDeniedException denied){audit(principal.accountId().toString(),null,"authz.denied","site",null,denied.decision().name(),traceId);sendError(exchange,403,PlatformError.Code.FORBIDDEN,traceId,null);return;}
            }
            long timestamp;String keyId,signature;
            try{timestamp=Long.parseLong(header(exchange,"X-BP-Timestamp"));nonce=header(exchange,"X-BP-Nonce");keyId=header(exchange,"X-BP-Key-Id");signature=header(exchange,"X-BP-Signature");}
            catch(RuntimeException e){sendError(exchange,401,PlatformError.Code.AUTH_REQUIRED,traceId,nonce);return;}
            PlatformHttpApi.BoundSite bound=principals.resolve(keyId);
            HmacRequestVerifier.Result result=verifier.verifyAndConsume(method,path,query,timestamp,nonce,new byte[0],keyId,signature,Instant.now());
            if(result==HmacRequestVerifier.Result.INVALID){audit(null,keyId,"auth.failed","key",keyId,"invalid",traceId);sendError(exchange,401,PlatformError.Code.SIGNATURE_INVALID,traceId,nonce);return;}
            if(result==HmacRequestVerifier.Result.REPLAY){audit(null,keyId,"auth.replay","key",keyId,"rejected",traceId);sendError(exchange,409,PlatformError.Code.REPLAY_DETECTED,traceId,nonce);return;}
            if(bound==null){audit(null,keyId,"auth.failed","key",keyId,"unknown_binding",traceId);sendError(exchange,401,PlatformError.Code.AUTH_REQUIRED,traceId,nonce);return;}
            String siteText=bound.siteId().toString();
            try{TierCatalog.Snapshot snapshot=catalog.read(bound.principal(),bound.siteId(),Instant.now());
            byte[] body=jsonSnapshot(snapshot,traceId).getBytes(StandardCharsets.UTF_8);
            audit(bound.principal().accountId().toString(),siteText,"catalog.read","site",siteText,"ok",traceId);
            sendResponse(exchange,200,body,nonce,traceId,null);return;}
            catch(PlatformRbac.AuthorizationDeniedException denied){audit(bound.principal().accountId().toString(),siteText,"authz.denied","site",siteText,denied.decision().name(),traceId);sendError(exchange,403,PlatformError.Code.FORBIDDEN,traceId,nonce);return;}
        }catch(Exception failure){try{sendError(exchange,500,PlatformError.Code.INTERNAL_ERROR,traceId,nonce);}catch(IOException alreadySent){exchange.close();}}
        finally{exchange.close();}
    }
    private void sendResponse(HttpExchange exchange,int status,byte[] body,String requestNonce,UUID traceId,PlatformError.Code code)throws IOException{
        if(responder!=null){long serverTime=Instant.now().getEpochSecond();exchange.getResponseHeaders().set("X-BP-Server-Time",Long.toString(serverTime));
            // Session-authenticated routes have no verified request envelope, so they pass no nonce.
            // Signing with a plain (unverified) client nonce is still worth doing: it binds the response
            // to that request, so a captured signed response cannot be replayed against a later request,
            // and only the platform can produce it. It is NOT a substitute for request authentication -
            // nothing here proves who sent the nonce. Callers that already verified an envelope keep
            // their own nonce, which is the stronger binding.
            String nonce=requestNonce!=null?requestNonce:presentableNonce(exchange);
            if(nonce!=null){
                try{exchange.getResponseHeaders().set("X-BP-Response-Signature",responder.sign(status,body,nonce,serverTime));}
                // Signing input is validated before this point; this catch exists so an unexpected
                // rejection degrades to an unsigned response instead of killing the connection, which
                // is what happens when an unchecked exception escapes an HttpHandler.
                catch(RuntimeException unsignable){/* unsigned; the client fails closed on the missing header */}
            }}
        if(code!=null)exchange.getResponseHeaders().set("X-BP-Error-Code",code.name());
        exchange.getResponseHeaders().set("Content-Type","application/json; charset=utf-8");exchange.getResponseHeaders().set("Cache-Control","no-store");
        exchange.sendResponseHeaders(status,body.length);try(OutputStream out=exchange.getResponseBody()){out.write(body);}
    }
    /**
     * Reads an optional request nonce for response signing. The nonce has to be one the signer can
     * actually cover - canonical unpadded base64url of 16 random bytes - so that is the test applied
     * here; anything else yields no signature instead of a dropped connection.
     */
    private static String presentableNonce(HttpExchange exchange){
        String value;
        try{value=exchange.getRequestHeaders().getFirst("X-BP-Nonce");}catch(RuntimeException malformed){return null;}
        if(value==null)return null;
        String trimmed=value.trim();
        return com.blockpivot.platform.signature.ResponseSigner.isSignableNonce(trimmed)?trimmed:null;
    }
    private static UUID tryParseUuid(String value){try{return UUID.fromString(value);}catch(RuntimeException e){return null;}}
    /**
     * Read-only audit query for one site: {@code GET /v1/site/audit?siteId=...&limit=...&before=...}.
     *
     * <p>Authorization mirrors the catalog route: a Bearer session identifies the caller, the site
     * comes from the {@code X-BP-Site-Id} header (never from the query string, so a caller cannot
     * widen its own scope by editing a URL), and {@link PlatformRbac} decides whether the caller may
     * read that site. The query parameter {@code siteId} is accepted only as a consistency check and
     * must match the header when present.
     */
    private void handleAuditRead(HttpExchange exchange,String query,UUID traceId)throws IOException{
        try{
            if((auditLog==null&&auditReader==null)||sessionSupport==null){sendError(exchange,404,PlatformError.Code.NOT_FOUND,traceId,null);return;}
            String authorization=exchange.getRequestHeaders().getFirst("Authorization");
            if(authorization==null||!authorization.startsWith("Bearer ")||authorization.length()<8||authorization.length()>1031){
                audit(null,null,"authz.audit","audit",null,"unauthenticated",traceId);sendError(exchange,401,PlatformError.Code.AUTH_REQUIRED,traceId,null);return;
            }
            com.blockpivot.platform.security.SessionTokens.Session session=sessionSupport.tokens().verify(authorization.substring(7),Instant.now(),sessionSupport.versions());
            if(session==null){audit(null,null,"auth.bearer","session",null,"invalid",traceId);sendError(exchange,401,PlatformError.Code.AUTH_REQUIRED,traceId,null);return;}
            PlatformRbac.Principal principal=sessionSupport.accountPrincipals().resolve(session.accountId());
            if(principal==null){audit(session.accountId().toString(),null,"auth.bearer","session",null,"no_grants",traceId);sendError(exchange,401,PlatformError.Code.AUTH_REQUIRED,traceId,null);return;}
            String siteHeader=exchange.getRequestHeaders().getFirst("X-BP-Site-Id");
            UUID siteId=tryParseUuid(siteHeader);
            if(siteId==null){audit(principal.accountId().toString(),null,"authz.audit","audit",null,"missing_site",traceId);sendError(exchange,403,PlatformError.Code.FORBIDDEN,traceId,null);return;}
            // A siteId in the query string is only a consistency check; a mismatch is a scope probe.
            String siteQuery=queryParameter(query,"siteId");
            if(siteQuery!=null){
                UUID fromQuery=tryParseUuid(siteQuery);
                if(fromQuery==null||!fromQuery.equals(siteId)){audit(principal.accountId().toString(),siteId.toString(),"authz.audit","audit",null,"site_mismatch",traceId);sendError(exchange,403,PlatformError.Code.FORBIDDEN,traceId,null);return;}
            }
            // Reading the audit trail requires an audit-capable role for this exact site.
            try{PlatformRbac.require(principal,siteId,PlatformRbac.Permission.AUDIT_READ,Instant.now());}
            catch(PlatformRbac.AuthorizationDeniedException denied){audit(principal.accountId().toString(),siteId.toString(),"authz.audit","audit",null,denied.decision().name(),traceId);sendError(exchange,403,PlatformError.Code.FORBIDDEN,traceId,null);return;}
            int limit=AuditJson.parseBounded(queryParameter(query,"limit"),50,AuditJson.MAX_ENTRIES);
            int before=AuditJson.parseBounded(queryParameter(query,"before"),-1,Integer.MAX_VALUE);
            AuditJson.Page page;
            com.blockpivot.platform.audit.AuditReader reader=auditReader;
            if(reader!=null){
                com.blockpivot.platform.audit.AuditReader.Page persisted=reader.page(siteId,limit,before);
                page=AuditJson.renderWindow(persisted.entries(),siteId,persisted.nextBefore(),persisted.truncated());
            }else{
                page=AuditJson.render(auditLog.snapshot(),siteId,limit,before);
            }
            audit(principal.accountId().toString(),siteId.toString(),"audit.read","site",siteId.toString(),"ok",traceId);
            // page.json() is already a complete {"data":{...}} document; splice the traceId in.
            byte[] body=(page.json().substring(0,page.json().length()-1)+",\"traceId\":\""+traceId+"\"}").getBytes(StandardCharsets.UTF_8);
            sendResponse(exchange,200,body,null,traceId,null);
        }catch(Exception failure){try{sendError(exchange,500,PlatformError.Code.INTERNAL_ERROR,traceId,null);}catch(IOException alreadySent){exchange.close();}}
        finally{exchange.close();}
    }
    /**
     * Read-only order listing for one site: {@code GET /v1/site/orders?limit=...&offset=...}.
     *
     * <p>Scope comes from {@code X-BP-Site-Id} only. {@link PlatformRbac.Permission#ORDER_READ} is
     * required, which {@code SITE_ADMIN} and {@code SITE_VIEWER} hold.
     */
    private void handleOrderRead(HttpExchange exchange,String query,UUID traceId)throws IOException{
        try{
            if(orderReader==null||sessionSupport==null){sendError(exchange,404,PlatformError.Code.NOT_FOUND,traceId,null);return;}
            String authorization=exchange.getRequestHeaders().getFirst("Authorization");
            if(authorization==null||!authorization.startsWith("Bearer ")||authorization.length()<8||authorization.length()>1031){
                audit(null,null,"authz.orders","order",null,"unauthenticated",traceId);sendError(exchange,401,PlatformError.Code.AUTH_REQUIRED,traceId,null);return;
            }
            com.blockpivot.platform.security.SessionTokens.Session session=sessionSupport.tokens().verify(authorization.substring(7),Instant.now(),sessionSupport.versions());
            if(session==null){audit(null,null,"auth.bearer","session",null,"invalid",traceId);sendError(exchange,401,PlatformError.Code.AUTH_REQUIRED,traceId,null);return;}
            PlatformRbac.Principal principal=sessionSupport.accountPrincipals().resolve(session.accountId());
            if(principal==null){audit(session.accountId().toString(),null,"auth.bearer","session",null,"no_grants",traceId);sendError(exchange,401,PlatformError.Code.AUTH_REQUIRED,traceId,null);return;}
            UUID siteId=tryParseUuid(exchange.getRequestHeaders().getFirst("X-BP-Site-Id"));
            if(siteId==null){audit(principal.accountId().toString(),null,"authz.orders","order",null,"missing_site",traceId);sendError(exchange,403,PlatformError.Code.FORBIDDEN,traceId,null);return;}
            String siteQuery=queryParameter(query,"siteId");
            if(siteQuery!=null){
                UUID fromQuery=tryParseUuid(siteQuery);
                if(fromQuery==null||!fromQuery.equals(siteId)){audit(principal.accountId().toString(),siteId.toString(),"authz.orders","order",null,"site_mismatch",traceId);sendError(exchange,403,PlatformError.Code.FORBIDDEN,traceId,null);return;}
            }
            try{PlatformRbac.require(principal,siteId,PlatformRbac.Permission.ORDER_READ,Instant.now());}
            catch(PlatformRbac.AuthorizationDeniedException denied){audit(principal.accountId().toString(),siteId.toString(),"authz.orders","order",null,denied.decision().name(),traceId);sendError(exchange,403,PlatformError.Code.FORBIDDEN,traceId,null);return;}
            int limit=AuditJson.parseBounded(queryParameter(query,"limit"),50,OrderJson.MAX_ORDERS);
            int offset=AuditJson.parseBounded(queryParameter(query,"offset"),0,Integer.MAX_VALUE);
            java.util.List<com.blockpivot.platform.orders.OrderService.Order> orders=orderReader.listBySite(siteId,limit,offset);
            OrderJson.Page page=OrderJson.render(orders,siteId,limit,-1);
            audit(principal.accountId().toString(),siteId.toString(),"orders.read","site",siteId.toString(),"ok",traceId);
            byte[] body=(page.json().substring(0,page.json().length()-1)+",\"traceId\":\""+traceId+"\"}").getBytes(StandardCharsets.UTF_8);
            sendResponse(exchange,200,body,null,traceId,null);
        }catch(Exception failure){try{sendError(exchange,500,PlatformError.Code.INTERNAL_ERROR,traceId,null);}catch(IOException alreadySent){exchange.close();}}
        finally{exchange.close();}
    }    /**
     * Read-only subscription lookup for one site: {@code GET /v1/site/subscription}.
     *
     * <p>Scope comes from {@code X-BP-Site-Id} only and requires
     * {@link PlatformRbac.Permission#SUBSCRIPTION_READ}. The reported state is the effective state at
     * the current instant, so a lapsed grace window shows READ_ONLY even if the row still says GRACE.
     * Capabilities are recomputed from that state rather than read from a stored projection.
     */
    private void handleSubscriptionRead(HttpExchange exchange,UUID traceId)throws IOException{
        try{
            if(subscriptionReader==null||sessionSupport==null){sendError(exchange,404,PlatformError.Code.NOT_FOUND,traceId,null);return;}
            String authorization=exchange.getRequestHeaders().getFirst("Authorization");
            if(authorization==null||!authorization.startsWith("Bearer ")||authorization.length()<8||authorization.length()>1031){
                audit(null,null,"authz.subscription","subscription",null,"unauthenticated",traceId);sendError(exchange,401,PlatformError.Code.AUTH_REQUIRED,traceId,null);return;
            }
            com.blockpivot.platform.security.SessionTokens.Session session=sessionSupport.tokens().verify(authorization.substring(7),Instant.now(),sessionSupport.versions());
            if(session==null){audit(null,null,"auth.bearer","session",null,"invalid",traceId);sendError(exchange,401,PlatformError.Code.AUTH_REQUIRED,traceId,null);return;}
            PlatformRbac.Principal principal=sessionSupport.accountPrincipals().resolve(session.accountId());
            if(principal==null){audit(session.accountId().toString(),null,"auth.bearer","session",null,"no_grants",traceId);sendError(exchange,401,PlatformError.Code.AUTH_REQUIRED,traceId,null);return;}
            UUID siteId=tryParseUuid(exchange.getRequestHeaders().getFirst("X-BP-Site-Id"));
            if(siteId==null){audit(principal.accountId().toString(),null,"authz.subscription","subscription",null,"missing_site",traceId);sendError(exchange,403,PlatformError.Code.FORBIDDEN,traceId,null);return;}
            try{PlatformRbac.require(principal,siteId,PlatformRbac.Permission.SUBSCRIPTION_READ,Instant.now());}
            catch(PlatformRbac.AuthorizationDeniedException denied){audit(principal.accountId().toString(),siteId.toString(),"authz.subscription","subscription",null,denied.decision().name(),traceId);sendError(exchange,403,PlatformError.Code.FORBIDDEN,traceId,null);return;}
            com.blockpivot.platform.subscriptions.SubscriptionStateMachine.Subscription subscription=subscriptionReader.find(siteId);
            if(subscription==null){audit(principal.accountId().toString(),siteId.toString(),"subscription.read","site",siteId.toString(),"not_found",traceId);sendError(exchange,404,PlatformError.Code.NOT_FOUND,traceId,null);return;}
            String rendered=SubscriptionJson.renderOne(siteId,subscription,Instant.now());
            audit(principal.accountId().toString(),siteId.toString(),"subscription.read","site",siteId.toString(),"ok",traceId);
            byte[] body=("{\"data\":{\"subscription\":"+rendered+"},\"traceId\":\""+traceId+"\"}").getBytes(StandardCharsets.UTF_8);
            sendResponse(exchange,200,body,null,traceId,null);
        }catch(Exception failure){try{sendError(exchange,500,PlatformError.Code.INTERNAL_ERROR,traceId,null);}catch(IOException alreadySent){exchange.close();}}
        finally{exchange.close();}
    }    /**
     * Lists site bindings: {@code GET /v1/site/bindings}.
     *
     * <p>Scope is the {@code X-BP-Site-Id} header and requires {@link PlatformRbac.Permission#SITE_READ}.
     * A caller who is not a platform administrator is pinned to that header value even if the query
     * string names a different site - the query is only a consistency check, never the authority.
     * Binding secrets are never read: the contract keeps them in a KMS-isolated store, so this route
     * can only ever emit {@code key_id} and a fingerprint digest.
     */
    private void handleSiteBindingRead(HttpExchange exchange,String query,UUID traceId)throws IOException{
        try{
            if(siteBindingReader==null||sessionSupport==null){sendError(exchange,404,PlatformError.Code.NOT_FOUND,traceId,null);return;}
            String authorization=exchange.getRequestHeaders().getFirst("Authorization");
            if(authorization==null||!authorization.startsWith("Bearer ")||authorization.length()<8||authorization.length()>1031){
                audit(null,null,"authz.bindings","binding",null,"unauthenticated",traceId);sendError(exchange,401,PlatformError.Code.AUTH_REQUIRED,traceId,null);return;
            }
            com.blockpivot.platform.security.SessionTokens.Session session=sessionSupport.tokens().verify(authorization.substring(7),Instant.now(),sessionSupport.versions());
            if(session==null){audit(null,null,"auth.bearer","session",null,"invalid",traceId);sendError(exchange,401,PlatformError.Code.AUTH_REQUIRED,traceId,null);return;}
            PlatformRbac.Principal principal=sessionSupport.accountPrincipals().resolve(session.accountId());
            if(principal==null){audit(session.accountId().toString(),null,"auth.bearer","session",null,"no_grants",traceId);sendError(exchange,401,PlatformError.Code.AUTH_REQUIRED,traceId,null);return;}
            UUID siteId=tryParseUuid(exchange.getRequestHeaders().getFirst("X-BP-Site-Id"));
            if(siteId==null){audit(principal.accountId().toString(),null,"authz.bindings","binding",null,"missing_site",traceId);sendError(exchange,403,PlatformError.Code.FORBIDDEN,traceId,null);return;}
            try{PlatformRbac.require(principal,siteId,PlatformRbac.Permission.SITE_READ,Instant.now());}
            catch(PlatformRbac.AuthorizationDeniedException denied){audit(principal.accountId().toString(),siteId.toString(),"authz.bindings","binding",null,denied.decision().name(),traceId);sendError(exchange,403,PlatformError.Code.FORBIDDEN,traceId,null);return;}
            // The query string may name a site; if it disagrees with the header, refuse rather than
            // silently honour either one. Two sources of authority is how scope bugs happen.
            UUID requested=tryParseUuid(queryParameter(query,"siteId"));
            if(requested!=null&&!requested.equals(siteId)){
                audit(principal.accountId().toString(),siteId.toString(),"authz.bindings","binding",requested.toString(),"scope_mismatch",traceId);
                sendError(exchange,403,PlatformError.Code.FORBIDDEN,traceId,null);return;
            }
            int limit=AuditJson.parseBounded(queryParameter(query,"limit"),20,com.blockpivot.platform.sites.JdbcSiteBindingStore.MAX_LIST_LIMIT);
            int offset=AuditJson.parseBounded(queryParameter(query,"offset"),0,1000000);
            java.util.List<com.blockpivot.platform.sites.SiteBinding> bindings=siteBindingReader.list(siteId,limit,offset);
            String rendered=SiteJson.renderData(bindings,siteId,limit,-1);
            audit(principal.accountId().toString(),siteId.toString(),"binding.list","site",siteId.toString(),"ok",traceId);
            byte[] body=("{\"data\":"+rendered+",\"traceId\":\""+traceId+"\"}").getBytes(StandardCharsets.UTF_8);
            sendResponse(exchange,200,body,null,traceId,null);
        }catch(Exception failure){try{sendError(exchange,500,PlatformError.Code.INTERNAL_ERROR,traceId,null);}catch(IOException alreadySent){exchange.close();}}
        finally{exchange.close();}
    }    /** Extracts one query parameter without allocating a map; null when absent or malformed. */
    private static String queryParameter(String query,String name){
        if(query==null||query.isEmpty()||query.length()>512)return null;
        for(String pair:query.split("&")){
            int eq=pair.indexOf('=');
            if(eq<1)continue;
            if(pair.substring(0,eq).equals(name))return pair.substring(eq+1);
        }
        return null;
    }
    /** Bearer-session administration endpoint: grant or revoke site-scoped roles. Requires POST and session auth. */
    private void handleGrants(HttpExchange exchange,String method,String path,UUID traceId)throws IOException{        try{
            if(!"POST".equals(method)){sendError(exchange,405,PlatformError.Code.VALIDATION_FAILED,traceId,null);return;}
            if(!limiter.allow(exchange.getRemoteAddress().getAddress(),Instant.now().getEpochSecond())){sendError(exchange,429,PlatformError.Code.AUTH_DENIED,traceId,null);return;}
            if(sessionSupport==null||grants==null){sendError(exchange,404,PlatformError.Code.NOT_FOUND,traceId,null);return;}
            String authorization=exchange.getRequestHeaders().getFirst("Authorization");
            if(authorization==null||!authorization.startsWith("Bearer ")||authorization.length()<8||authorization.length()>1031){audit(null,null,"authz.grant","grant",null,"unauthenticated",traceId);sendError(exchange,401,PlatformError.Code.AUTH_REQUIRED,traceId,null);return;}
            com.blockpivot.platform.security.SessionTokens.Session session=sessionSupport.tokens().verify(authorization.substring(7),Instant.now(),sessionSupport.versions());
            if(session==null){audit(null,null,"auth.bearer","session",null,"invalid",traceId);sendError(exchange,401,PlatformError.Code.AUTH_REQUIRED,traceId,null);return;}
            PlatformRbac.Principal actor=sessionSupport.accountPrincipals().resolve(session.accountId());
            if(actor==null){audit(session.accountId().toString(),null,"auth.bearer","session",null,"no_grants",traceId);sendError(exchange,401,PlatformError.Code.AUTH_REQUIRED,traceId,null);return;}
            byte[] body=readBody(exchange);if(body==null){sendError(exchange,413,PlatformError.Code.VALIDATION_FAILED,traceId,null);return;}
            if(path.equals("/v1/site/grants")){
                GrantJson.Request request=GrantJson.parse(body);
                if(request==null){audit(actor.accountId().toString(),null,"authz.grant","grant",null,"malformed",traceId);sendError(exchange,400,PlatformError.Code.VALIDATION_FAILED,traceId,null);return;}
                PlatformRbac.Role role=PlatformRbac.Role.fromCode(request.role());
                if(role==null){sendError(exchange,400,PlatformError.Code.VALIDATION_FAILED,traceId,null);return;}
                if(com.blockpivot.platform.security.GrantPolicy.authorize(actor,request.siteId(),role,Instant.now())!=com.blockpivot.platform.security.GrantPolicy.Result.ALLOW){
                    audit(actor.accountId().toString(),request.siteId().toString(),"authz.grant","grant",null,"denied_scope",traceId);sendError(exchange,403,PlatformError.Code.FORBIDDEN,traceId,null);return;
                }
                boolean inserted=grants.grant(UUID.randomUUID(),request.targetAccountId(),role,request.siteId(),request.expiresAtEpochSeconds()==null?null:Instant.ofEpochSecond(request.expiresAtEpochSeconds()),actor.accountId());
                if(!inserted){sendError(exchange,409,PlatformError.Code.VALIDATION_FAILED,traceId,null);return;}
                audit(actor.accountId().toString(),request.siteId().toString(),"authz.grant","grant",request.targetAccountId().toString(),"ok",traceId);
                byte[] ok=("{\"data\":{\"granted\":true},\"traceId\":\""+traceId+"\"}").getBytes(StandardCharsets.UTF_8);
                sendResponse(exchange,200,ok,null,traceId,null);return;
            }else{
                GrantJson.RevokeRequest revoke=GrantJson.parseRevoke(body);
                if(revoke==null){audit(actor.accountId().toString(),null,"authz.revoke","grant",null,"malformed",traceId);sendError(exchange,400,PlatformError.Code.VALIDATION_FAILED,traceId,null);return;}
                // Only site admins may revoke; the grant must belong to an authorized site.
                boolean allowed=actor.active()&&actor.grants().stream().anyMatch(g->g.role()==PlatformRbac.Role.PLATFORM_ADMIN||(g.role()==PlatformRbac.Role.SITE_ADMIN&&revoke.siteId().equals(g.siteId())&&(g.expiresAt()==null||g.expiresAt().isAfter(Instant.now()))));
                if(!allowed){audit(actor.accountId().toString(),revoke.siteId().toString(),"authz.revoke","grant",revoke.grantId().toString(),"denied_scope",traceId);sendError(exchange,403,PlatformError.Code.FORBIDDEN,traceId,null);return;}
                boolean belongs=grants.siteMatches(revoke.grantId(),revoke.siteId());
                if(!belongs){audit(actor.accountId().toString(),revoke.siteId().toString(),"authz.revoke","grant",revoke.grantId().toString(),"not_found",traceId);sendError(exchange,404,PlatformError.Code.NOT_FOUND,traceId,null);return;}
                boolean revoked=grants.revokeInSite(revoke.grantId(),revoke.siteId());
                audit(actor.accountId().toString(),revoke.siteId().toString(),"authz.revoke","grant",revoke.grantId().toString(),revoked?"ok":"not_found",traceId);
                if(!revoked){sendError(exchange,404,PlatformError.Code.NOT_FOUND,traceId,null);return;}
                byte[] ok=("{\"data\":{\"revoked\":true},\"traceId\":\""+traceId+"\"}").getBytes(StandardCharsets.UTF_8);
                sendResponse(exchange,200,ok,null,traceId,null);return;
            }
        }catch(Exception failure){try{sendError(exchange,500,PlatformError.Code.INTERNAL_ERROR,traceId,null);}catch(IOException alreadySent){exchange.close();}}
        finally{exchange.close();}
    }
    /**
     * Operator-side binding administration: {@code POST /v1/site/bindings:create|activate|suspend|revoke}.
     *
     * <p>Session-authenticated and role-checked, deliberately not key-authenticated. If the site's own HMAC
     * secret could drive these routes, one leaked site key would be enough to reactivate or extend that
     * site's authorisation - the secret proves identity, not permission. {@code create} therefore requires a
     * platform administrator (a brand new site has no site admin yet), and the other three require a
     * platform administrator or a site administrator of the exact site named in the body.
     *
     * <p>The body carries the {@code version} the operator's screen read; a mismatch answers 409 rather than
     * overwriting, so a revoke cannot be undone by a stale "activate" click.
     */
    private void handleBindingAdmin(HttpExchange exchange,String method,String path,UUID traceId)throws IOException{
        try{
            if(!"POST".equals(method)){sendError(exchange,405,PlatformError.Code.VALIDATION_FAILED,traceId,null);return;}
            if(!limiter.allow(exchange.getRemoteAddress().getAddress(),Instant.now().getEpochSecond())){sendError(exchange,429,PlatformError.Code.AUTH_DENIED,traceId,null);return;}
            String action=path.substring("/v1/site/bindings:".length());
            if(!action.equals("create")&&!action.equals("activate")&&!action.equals("suspend")&&!action.equals("revoke")){sendError(exchange,404,PlatformError.Code.NOT_FOUND,traceId,null);return;}
            if(sessionSupport==null){sendError(exchange,404,PlatformError.Code.NOT_FOUND,traceId,null);return;}
            String authorization=exchange.getRequestHeaders().getFirst("Authorization");
            if(authorization==null||!authorization.startsWith("Bearer ")||authorization.length()<8||authorization.length()>1031){audit(null,null,"binding."+action,"binding",null,"unauthenticated",traceId);sendError(exchange,401,PlatformError.Code.AUTH_REQUIRED,traceId,null);return;}
            com.blockpivot.platform.security.SessionTokens.Session session=sessionSupport.tokens().verify(authorization.substring(7),Instant.now(),sessionSupport.versions());
            if(session==null){audit(null,null,"auth.bearer","session",null,"invalid",traceId);sendError(exchange,401,PlatformError.Code.AUTH_REQUIRED,traceId,null);return;}
            PlatformRbac.Principal actor=sessionSupport.accountPrincipals().resolve(session.accountId());
            if(actor==null){audit(session.accountId().toString(),null,"auth.bearer","session",null,"no_grants",traceId);sendError(exchange,401,PlatformError.Code.AUTH_REQUIRED,traceId,null);return;}
            byte[] body=readBody(exchange);if(body==null){sendError(exchange,413,PlatformError.Code.VALIDATION_FAILED,traceId,null);return;}
            // Parse first: the site whose administrators may act is named in the body, so the scope check
            // cannot happen before it.
            BindingJson.Create create=null;BindingJson.Activate activate=null;BindingJson.Switch switchTo=null;
            UUID targetSite;String keyId;
            if(action.equals("create")){
                create=BindingJson.parseCreate(body);
                if(create==null){audit(actor.accountId().toString(),null,"binding.create","binding",null,"malformed",traceId);sendError(exchange,400,PlatformError.Code.VALIDATION_FAILED,traceId,null);return;}
                targetSite=create.siteId();keyId=create.keyId();
            }else if(action.equals("activate")){
                activate=BindingJson.parseActivate(body);
                if(activate==null){audit(actor.accountId().toString(),null,"binding.activate","binding",null,"malformed",traceId);sendError(exchange,400,PlatformError.Code.VALIDATION_FAILED,traceId,null);return;}
                targetSite=activate.siteId();keyId=activate.keyId();
            }else{
                switchTo=BindingJson.parseSwitch(body);
                if(switchTo==null){audit(actor.accountId().toString(),null,"binding."+action,"binding",null,"malformed",traceId);sendError(exchange,400,PlatformError.Code.VALIDATION_FAILED,traceId,null);return;}
                targetSite=switchTo.siteId();keyId=switchTo.keyId();
            }
            Instant now=Instant.now();
            boolean platformAdmin=actor.active()&&actor.grants().stream().anyMatch(g->g.role()==PlatformRbac.Role.PLATFORM_ADMIN&&(g.expiresAt()==null||g.expiresAt().isAfter(now)));
            boolean siteAdmin=actor.active()&&actor.grants().stream().anyMatch(g->(g.role()==PlatformRbac.Role.SITE_ADMIN||g.role()==PlatformRbac.Role.PLATFORM_ADMIN)&&targetSite.equals(g.siteId())&&(g.expiresAt()==null||g.expiresAt().isAfter(now)));
            // Creating the first binding of a site is a platform action: whoever is named as the account in
            // the body has no grant for that site yet, so a site-admin check could never succeed.
            boolean allowed=action.equals("create")?platformAdmin:(platformAdmin||siteAdmin);
            if(!allowed){audit(actor.accountId().toString(),targetSite.toString(),"binding."+action,"binding",keyId,"denied_scope",traceId);sendError(exchange,403,PlatformError.Code.FORBIDDEN,traceId,null);return;}
            com.blockpivot.platform.sites.BindingLifecycle admin=bindingAdmin;
            if(admin==null){audit(actor.accountId().toString(),targetSite.toString(),"binding."+action,"binding",keyId,"unavailable",traceId);sendError(exchange,503,PlatformError.Code.INTERNAL_ERROR,traceId,null);return;}
            com.blockpivot.platform.sites.BindingLifecycle.Result result;
            if(create!=null)result=admin.create(create.siteId(),create.accountId(),create.keyId(),create.graceDays());
            else if(activate!=null)result=admin.activate(activate.siteId(),activate.keyId(),activate.fingerprintDigestHex(),activate.version(),now);
            else if(action.equals("suspend"))result=admin.suspend(switchTo.siteId(),switchTo.keyId(),switchTo.version(),now);
            else result=admin.revoke(switchTo.siteId(),switchTo.keyId(),switchTo.version(),now);
            audit(actor.accountId().toString(),targetSite.toString(),"binding."+action,"binding",keyId,result.outcome().name().toLowerCase(),traceId);
            if(!result.outcome().applied()){
                PlatformError.Code code=switch(result.outcome()){
                    case NOT_FOUND->PlatformError.Code.NOT_FOUND;
                    case INVALID,FINGERPRINT_INVALID->PlatformError.Code.VALIDATION_FAILED;
                    case SECRET_MISSING->PlatformError.Code.INTERNAL_ERROR;
                    default->PlatformError.Code.CONFLICT;
                };
                int status=switch(result.outcome()){
                    case NOT_FOUND->404;
                    case INVALID,FINGERPRINT_INVALID->400;
                    case SECRET_MISSING->503;
                    default->409;
                };
                sendError(exchange,status,code,traceId,null);return;
            }
            // 201 only for a row that did not exist a moment ago; state changes report the row that now is.
            String data="{\"outcome\":\""+result.outcome().name().toLowerCase()+"\",\"binding\":"
                +(result.binding()==null?"null":SiteJson.renderOne(result.binding()))+"}";
            sendResponse(exchange,result.outcome()==com.blockpivot.platform.sites.BindingLifecycle.Outcome.CREATED?201:200,
                ("{\"data\":"+data+",\"traceId\":\""+traceId+"\"}").getBytes(StandardCharsets.UTF_8),null,traceId,null);
        }catch(Exception failure){try{sendError(exchange,500,PlatformError.Code.INTERNAL_ERROR,traceId,null);}catch(IOException alreadySent){exchange.close();}}
        finally{exchange.close();}
    }
    /**
     * Site machine protocol: {@code POST /v1/site/authorize} and {@code POST /v1/site/heartbeat}.
     *
     * <p>Authentication is a site key, not an operator session: the HMAC signature covers the whole
     * body, and the body's key id must equal the signed header key id, so one captured request cannot
     * be retargeted at another binding. The response carries the request nonce, which means the caller
     * can verify {@code X-BP-Response-Signature} on it like any other platform response.
     *
     * <p>Both routes answer 200 with an {@code authorized} boolean even for a suspended or revoked
     * binding: the contract says these routes *return* the authorization state, and the holder of the
     * key is entitled to be told it is not currently authorized. A non-active state never updates
     * {@code last_seen_at} - "the site was seen" and "the site may act" must not become the same fact.
     */
    private void handleSiteMachine(HttpExchange exchange,String method,String path,String query,UUID traceId)throws IOException{
        boolean heartbeat=path.endsWith("/heartbeat");
        boolean refresh=path.endsWith("/refresh");
        String action=heartbeat?"site.heartbeat":refresh?"site.refresh":"site.authorize";
        String nonce=null;
        try{
            // Capture the nonce before the first possible rejection. A signed request that fails a later
            // check still deserves a verifiable refusal: otherwise the caller's client throws "missing
            // response signature" and cannot tell a 405 from a transport failure.
            try{nonce=header(exchange,"X-BP-Nonce");}catch(RuntimeException absent){}
            if(!"POST".equals(method)){sendError(exchange,405,PlatformError.Code.VALIDATION_FAILED,traceId,nonce);return;}
            com.blockpivot.platform.sites.SiteBindingDirectory directory=siteMachine;
            if(directory==null){sendError(exchange,404,PlatformError.Code.NOT_FOUND,traceId,nonce);return;}
            if(!limiter.allow(exchange.getRemoteAddress().getAddress(),Instant.now().getEpochSecond())){sendError(exchange,429,PlatformError.Code.AUTH_DENIED,traceId,nonce);return;}
            byte[] body=readBody(exchange);
            if(body==null){sendError(exchange,413,PlatformError.Code.VALIDATION_FAILED,traceId,nonce);return;}
            long timestamp;String keyId,signature;
            try{timestamp=Long.parseLong(header(exchange,"X-BP-Timestamp"));keyId=header(exchange,"X-BP-Key-Id");signature=header(exchange,"X-BP-Signature");}
            catch(RuntimeException missing){sendError(exchange,401,PlatformError.Code.AUTH_REQUIRED,traceId,nonce);return;}
            HmacRequestVerifier.Result result;
            try{result=verifier.verifyAndConsume(method,path,query,timestamp,nonce,body,keyId,signature,Instant.now());}
            catch(Exception unavailable){sendError(exchange,503,PlatformError.Code.INTERNAL_ERROR,traceId,nonce);return;}
            if(result==HmacRequestVerifier.Result.INVALID){audit(null,null,action,"binding",keyId,"signature_invalid",traceId);sendError(exchange,401,PlatformError.Code.SIGNATURE_INVALID,traceId,nonce);return;}
            if(result==HmacRequestVerifier.Result.REPLAY){audit(null,null,action,"binding",keyId,"replay",traceId);sendError(exchange,409,PlatformError.Code.REPLAY_DETECTED,traceId,nonce);return;}
            SiteProtocolJson.Request request=refresh?null:SiteProtocolJson.parse(body);
            SiteProtocolJson.RefreshRequest refreshRequest=refresh?SiteProtocolJson.parseRefresh(body):null;
            if(refresh?refreshRequest==null:request==null){audit(null,null,action,"binding",keyId,"malformed",traceId);sendError(exchange,400,PlatformError.Code.VALIDATION_FAILED,traceId,nonce);return;}
            String bodyKeyId=refresh?refreshRequest.keyId():request.keyId();
            if(!keyId.equals(bodyKeyId)){audit(null,null,action,"binding",keyId,"key_mismatch",traceId);sendError(exchange,400,PlatformError.Code.VALIDATION_FAILED,traceId,nonce);return;}
            UUID bodySiteId=refresh?refreshRequest.siteId():request.siteId();
            String bodyFingerprint=refresh?refreshRequest.fingerprintDigestHex():request.fingerprintDigestHex();
            com.blockpivot.platform.sites.SiteBindingDirectory.KeyBinding binding=directory.findByKeyId(keyId);
            if(binding==null){audit(null,null,action,"binding",keyId,"unknown_binding",traceId);sendError(exchange,401,PlatformError.Code.AUTH_REQUIRED,traceId,nonce);return;}
            if(!binding.siteId().equals(bodySiteId)){audit(null,binding.siteId().toString(),action,"binding",keyId,"site_mismatch",traceId);sendError(exchange,403,PlatformError.Code.FORBIDDEN,traceId,nonce);return;}
            if(binding.fingerprintDigestHex()!=null&&!binding.fingerprintDigestHex().equalsIgnoreCase(bodyFingerprint)){audit(null,binding.siteId().toString(),action,"binding",keyId,"fingerprint_mismatch",traceId);sendError(exchange,403,PlatformError.Code.FORBIDDEN,traceId,nonce);return;}
            boolean authorised=binding.authorising();
            Instant now=Instant.now();
            if(refresh){emitSiteRefresh(exchange,nonce,traceId,keyId,binding,authorised,refreshRequest,now);return;}
            long lastSeenEpoch;
            if(heartbeat&&authorised){
                boolean touched;
                try{touched=directory.touchLastSeen(binding.siteId(),keyId,now);}
                catch(RuntimeException failure){sendError(exchange,503,PlatformError.Code.INTERNAL_ERROR,traceId,nonce);return;}
                if(!touched){sendError(exchange,503,PlatformError.Code.INTERNAL_ERROR,traceId,nonce);return;}
                lastSeenEpoch=now.getEpochSecond();
            }else{
                lastSeenEpoch=binding.lastSeenAt()==null?0:binding.lastSeenAt().getEpochSecond();
            }
            StringBuilder json=new StringBuilder(256).append("{\"data\":{\"authorized\":").append(authorised)
                .append(",\"status\":\"").append(binding.status())
                .append("\",\"serverTime\":").append(now.getEpochSecond())
                .append(",\"bindingVersion\":").append(binding.version())
                .append(",\"graceDays\":").append(binding.graceDays());
            if(heartbeat)json.append(",\"lastSeenAt\":").append(lastSeenEpoch==0?"null":Long.toString(lastSeenEpoch));
            json.append("},\"traceId\":\"").append(traceId).append("\"}");
            audit(null,binding.siteId().toString(),action,"binding",keyId,authorised?"ok":binding.status(),traceId);
            sendResponse(exchange,200,json.toString().getBytes(StandardCharsets.UTF_8),nonce,traceId,null);
        }catch(Exception failure){
            try{sendError(exchange,500,PlatformError.Code.INTERNAL_ERROR,traceId,nonce);}catch(IOException alreadySent){exchange.close();}
        }finally{exchange.close();}
    }
    /**
     * Answers {@code POST /v1/site/refresh}: the signed authorization projection the site caches.
     *
     * <p>Response shape (flat on purpose - a site-side consumer only needs top-level fields):
     * {@code {"data":{"authorized":true,"status":...,"notChanged":false,"etag":"\"<hex>\"",
     * "siteId":...,"bindingVersion":N,"subscriptionVersion":N,"tierRevision":N,
     * "fetchedAt":"<iso>","validUntil":"<iso>","serverTime":"<iso>",
     * "sourceSignature":"<hex>","projection":"<base64url>"},"traceId":"..."}}. {@code projection} is
     * omitted when {@code notChanged} is true. The HTTP response is signed by {@code sendResponse} like
     * every other machine response; {@code sourceSignature} is a second, site-keyed signature over the
     * projection metadata and content, which is what the site stores and re-verifies offline.
     *
     * <p>Why an unchanged projection is a 200 and not a 304: the cached projection carries a validity
     * window, and a 304 has no metadata to carry a new one. A site that kept receiving 304 would be
     * told "nothing changed" while its cache expired into read-only. So an unchanged projection still
     * gets a fresh validity window, fresh metadata and a fresh signature, and only the content field is
     * omitted - the caller already holds byte-identical content, whose hash is the ETag.
     */
    private void emitSiteRefresh(HttpExchange exchange,String nonce,UUID traceId,String keyId,
            com.blockpivot.platform.sites.SiteBindingDirectory.KeyBinding binding,boolean authorised,
            SiteProtocolJson.RefreshRequest request,Instant now)throws IOException{
        final String siteText=binding.siteId().toString();
        if(!authorised){
            // A suspended or revoked key gets an explicit answer with no projection. Handing out a
            // projection would also hand out a fresh validity window, letting a key the platform has
            // decided may not act extend its offline grace.
            byte[] body=("{\"data\":{\"authorized\":false,\"status\":"+SiteProjectionDocument.quote(binding.status())
                +",\"serverTime\":"+now.getEpochSecond()+",\"bindingVersion\":"+binding.version()
                +"},\"traceId\":\""+traceId+"\"}").getBytes(StandardCharsets.UTF_8);
            audit(null,siteText,"site.refresh","binding",keyId,"not_authorised",traceId);
            sendResponse(exchange,200,body,nonce,traceId,null);return;
        }
        java.util.function.Function<String,byte[]> secrets=machineSecrets;
        com.blockpivot.platform.sites.SiteSubscriptionCursor cursor=subscriptionCursor;
        if(secrets==null||cursor==null){audit(null,siteText,"site.refresh","binding",keyId,"unavailable",traceId);sendError(exchange,503,PlatformError.Code.INTERNAL_ERROR,traceId,nonce);return;}
        byte[] secret;
        try{secret=secrets.apply(keyId);}catch(RuntimeException failure){secret=null;}
        if(secret==null||secret.length<32){audit(null,siteText,"site.refresh","binding",keyId,"secret_unavailable",traceId);sendError(exchange,503,PlatformError.Code.INTERNAL_ERROR,traceId,nonce);return;}
        com.blockpivot.platform.sites.SiteSubscriptionCursor.Row subscription;
        com.blockpivot.platform.api.TierCatalog.Snapshot snapshot;
        try{
            subscription=cursor.findByKeyBinding(binding.siteId(),keyId);
            snapshot=catalog.readForSiteMachine(now);
        }catch(Exception failure){audit(null,siteText,"site.refresh","binding",keyId,"projection_unavailable",traceId);sendError(exchange,503,PlatformError.Code.INTERNAL_ERROR,traceId,nonce);return;}
        SiteProjectionDocument.Rendered rendered=SiteProjectionDocument.render(binding.siteId(),binding,subscription,snapshot.tiers());
        long subscriptionVersion=subscription==null?1:subscription.version();
        long tierRevision=SiteProjectionDocument.tierRevision(snapshot.tiers());
        boolean notChanged=request.cursorsMatch(binding.version(),subscriptionVersion,tierRevision)
            ||etagMatches(exchange,rendered.etag());
        Instant issuedAt=now.truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        Instant validUntil=issuedAt.plus(PROJECTION_VALIDITY);
        byte[] content=rendered.content().getBytes(StandardCharsets.UTF_8);
        byte[] projectionKey=com.blockpivot.platform.session.ProjectionSignature.deriveProjectionKey(secret);
        com.blockpivot.platform.session.ProjectionCache.Metadata signed;
        try{
            signed=com.blockpivot.platform.session.ProjectionSignature.seal(projectionKey,
                com.blockpivot.platform.session.ProjectionSignature.unsigned(binding.siteId(),binding.version(),
                    subscriptionVersion,tierRevision,issuedAt,validUntil,issuedAt),content);
        }finally{java.util.Arrays.fill(projectionKey,(byte)0);}
        StringBuilder json=new StringBuilder(512).append("{\"data\":{\"authorized\":true,\"status\":")
            .append(SiteProjectionDocument.quote(binding.status()))
            .append(",\"notChanged\":").append(notChanged)
            .append(",\"etag\":").append(SiteProjectionDocument.quote(rendered.etag()))
            .append(",\"siteId\":\"").append(siteText)
            .append("\",\"bindingVersion\":").append(binding.version())
            .append(",\"subscriptionVersion\":").append(subscriptionVersion)
            .append(",\"tierRevision\":").append(tierRevision)
            .append(",\"fetchedAt\":\"").append(issuedAt)
            .append("\",\"validUntil\":\"").append(validUntil)
            .append("\",\"serverTime\":\"").append(issuedAt)
            .append("\",\"sourceSignature\":\"").append(java.util.HexFormat.of().formatHex(signed.sourceSignature()))
            .append('"');
        if(!notChanged)json.append(",\"projection\":\"")
            .append(java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(content)).append('"');
        json.append("},\"traceId\":\"").append(traceId).append("\"}");
        audit(null,siteText,"site.refresh","binding",keyId,notChanged?"not_modified":"ok",traceId);
        sendResponse(exchange,200,json.toString().getBytes(StandardCharsets.UTF_8),nonce,traceId,null);
    }

    /** Lenient RFC 7232 ETag comparison: weak prefix and comma lists accepted, "*" matches anything. */
    private static boolean etagMatches(HttpExchange exchange,String etag){
        String header;
        try{header=exchange.getRequestHeaders().getFirst("If-None-Match");}catch(RuntimeException absent){return false;}
        if(header==null||header.isBlank()||header.length()>1024)return false;
        for(String candidate:header.split(",")){
            String trimmed=candidate.trim();
            if(trimmed.startsWith("W/"))trimmed=trimmed.substring(2).trim();
            if(trimmed.equals("*")||trimmed.equals(etag))return true;
        }
        return false;
    }
    private void handleLogin(HttpExchange exchange,String method,UUID traceId)throws IOException{
        try{
            if(!"POST".equals(method)){sendError(exchange,405,PlatformError.Code.VALIDATION_FAILED,traceId,null);return;}
            java.net.InetAddress remote=exchange.getRemoteAddress()==null?null:exchange.getRemoteAddress().getAddress();
            long now=Instant.now().getEpochSecond();
            if(!limiter.allow(exchange.getRemoteAddress().getAddress(),now)){sendError(exchange,429,PlatformError.Code.AUTH_DENIED,traceId,null);return;}
            if(!loginFailures.allow(remote,now)){audit(null,null,"auth.login","credential",null,"throttled",traceId);sendError(exchange,429,PlatformError.Code.AUTH_DENIED,traceId,null);return;}
            if(sessions==null){sendError(exchange,404,PlatformError.Code.NOT_FOUND,traceId,null);return;}
            byte[] body=readBody(exchange);if(body==null){sendError(exchange,413,PlatformError.Code.VALIDATION_FAILED,traceId,null);return;}
            LoginJson.Credentials credentials=LoginJson.parse(body);
            if(credentials==null){audit(null,null,"auth.login","credential",null,"malformed",traceId);sendError(exchange,400,PlatformError.Code.VALIDATION_FAILED,traceId,null);return;}
            if(loginService==null){sendError(exchange,404,PlatformError.Code.NOT_FOUND,traceId,null);return;}
            com.blockpivot.platform.security.LoginService.Account account=loginService.authenticate(credentials.email(),credentials.password());
            if(account==null){loginFailures.recordFailure(remote,now);audit(null,null,"auth.login","credential",null,"denied",traceId);sendError(exchange,401,PlatformError.Code.AUTH_REQUIRED,traceId,null);return;}
            loginFailures.clear(remote);
            String token=sessions.issue(account.accountId(),account.authVersion(),Instant.now());
            byte[] sessionBody=("{\"data\":{\"tokenType\":\"Bearer\",\"sessionToken\":\""+token+"\"},\"traceId\":\""+traceId+"\"}").getBytes(StandardCharsets.UTF_8);
            audit(account.accountId().toString(),null,"auth.login","credential",null,"ok",traceId);
            sendResponse(exchange,200,sessionBody,null,traceId,null);return;
        }catch(Exception failure){try{sendError(exchange,500,PlatformError.Code.INTERNAL_ERROR,traceId,null);}catch(IOException alreadySent){exchange.close();}}
        finally{exchange.close();}
    }
    private byte[] readBody(HttpExchange exchange)throws IOException{
        java.io.ByteArrayOutputStream buffer=new java.io.ByteArrayOutputStream();
        byte[] chunk=new byte[1024];int total=0;
        java.io.InputStream in=exchange.getRequestBody();
        int read;
        while((read=in.read(chunk))>0){total+=read;if(total>LoginJson.MAX_BODY_BYTES)return null;buffer.write(chunk,0,read);}
        return buffer.toByteArray();
    }
    private void audit(String actorId,String siteId,String action,String subjectType,String subjectId,String outcome,UUID traceId){
        if(recorder==null)return;
        try{recorder.record(actorId,siteId,action,subjectType,subjectId,outcome,traceId.toString());}catch(RuntimeException failure){/* audit failure must not break request path; documented limitation */}
    }
    private static String header(HttpExchange exchange,String name){String value=exchange.getRequestHeaders().getFirst(name);if(value==null||value.isEmpty()||value.length()>MAX_HEADER_VALUE)throw new IllegalArgumentException("Missing header");return value;}
    private void sendError(HttpExchange exchange,int status,PlatformError.Code code,UUID traceId,String requestNonce)throws IOException{
        byte[] body=("{\"error\":{\"code\":\""+code+"\",\"retryable\":"+(status==429||status==503)+"},\"traceId\":\""+traceId+"\"}").getBytes(StandardCharsets.UTF_8);
        sendResponse(exchange,status,body,requestNonce,traceId,code);
    }
    private static String jsonSnapshot(TierCatalog.Snapshot snapshot,UUID traceId){
        StringBuilder json=new StringBuilder(1024).append("{\"data\":{\"tiers\":[");
        for(int i=0;i<snapshot.tiers().size();i++){TierCatalog.Tier tier=snapshot.tiers().get(i);if(i>0)json.append(',');json.append("{\"id\":\"").append(tier.id()).append("\",\"code\":\"").append(tier.code()).append("\",\"name\":\"").append(escape(tier.name())).append("\",\"revision\":").append(tier.revision());if(tier.priceMinor()!=null)json.append(",\"priceMinor\":").append(tier.priceMinor()).append(",\"currency\":\"").append(tier.currency()).append('"');json.append('}');}
        return json.append("]},\"traceId\":\"").append(traceId).append("\"}").toString();
    }
    private static String escape(String value){StringBuilder out=new StringBuilder(value.length());for(char c:value.toCharArray()){if(c=='"'||c=='\\'){out.append('\\').append(c);}else if(c<0x20){out.append(String.format("\\u%04x",(int)c));}else out.append(c);}return out.toString();}
}
