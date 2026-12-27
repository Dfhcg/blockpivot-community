package com.blockpivot.daemon.http;

import com.blockpivot.daemon.core.InstanceRegistry;
import com.blockpivot.daemon.core.ResourceSampler;
import com.blockpivot.daemon.security.AddressRateLimiter;
import com.blockpivot.daemon.security.AdminApprovalVerifier;
import com.blockpivot.daemon.security.ApiKeyAuthenticator;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsServer;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import java.io.FileInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.logging.Level;
import java.util.logging.Logger;

public final class DaemonMain {
    private static final Logger LOG=Logger.getLogger("blockpivot.daemon");
    private DaemonMain(){}
    public static void main(String[] args)throws Exception{
        String key=requiredEnv("BP_DAEMON_API_KEY"),saltHex=requiredEnv("BP_DAEMON_API_KEY_SALT_HEX"),adminProof=requiredEnv("BP_DAEMON_ADMIN_PROOF");
        byte[] adminBytes;try{adminBytes=java.util.Base64.getUrlDecoder().decode(adminProof);}catch(IllegalArgumentException e){throw new IllegalStateException("BP_DAEMON_ADMIN_PROOF must be valid Base64URL",e);}
        if(adminBytes.length<32){java.util.Arrays.fill(adminBytes,(byte)0);throw new IllegalStateException("BP_DAEMON_ADMIN_PROOF must contain at least 256-bit Base64URL secret material");}java.util.Arrays.fill(adminBytes,(byte)0);
        String bind=System.getenv().getOrDefault("BP_DAEMON_BIND","127.0.0.1");int port;try{port=Integer.parseInt(System.getenv().getOrDefault("BP_DAEMON_PORT","8787"));}catch(NumberFormatException e){throw new IllegalStateException("BP_DAEMON_PORT must be an integer",e);}
        String tlsValue=System.getenv().getOrDefault("BP_DAEMON_TLS_ENABLED","false");if(!tlsValue.equalsIgnoreCase("true")&&!tlsValue.equalsIgnoreCase("false"))throw new IllegalStateException("BP_DAEMON_TLS_ENABLED must be true or false");boolean tlsEnabled=Boolean.parseBoolean(tlsValue);validateBind(bind,port,tlsEnabled);
        if(key.length()>512)throw new IllegalStateException("BP_DAEMON_API_KEY exceeds the supported length");byte[] salt;try{salt=java.util.HexFormat.of().parseHex(saltHex);}catch(IllegalArgumentException e){throw new IllegalStateException("BP_DAEMON_API_KEY_SALT_HEX must be valid hex",e);}if(salt.length<16){java.util.Arrays.fill(salt,(byte)0);throw new IllegalStateException("BP_DAEMON_API_KEY_SALT_HEX must encode at least 128 bits");}java.util.Arrays.fill(salt,(byte)0);
        ApiKeyAuthenticator auth=ApiKeyAuthenticator.fromEnvironmentKey(key,saltHex);java.util.Arrays.fill(salt,(byte)0);AddressRateLimiter limiter=new AddressRateLimiter(120,Duration.ofMinutes(1));Path root=Path.of(System.getenv().getOrDefault("BP_DAEMON_ROOT","./instances")).toAbsolutePath().normalize();java.nio.file.Files.createDirectories(root);
        String approvalHex=requiredEnv("BP_DAEMON_APPROVAL_SECRET_HEX");byte[] approvalSecret;try{approvalSecret=java.util.HexFormat.of().parseHex(approvalHex);}catch(IllegalArgumentException e){throw new IllegalStateException("BP_DAEMON_APPROVAL_SECRET_HEX must be valid hex",e);}AdminApprovalVerifier approvals;try{approvals=new AdminApprovalVerifier(approvalSecret,java.time.Clock.systemUTC(),Duration.ofMinutes(2),new com.blockpivot.daemon.security.ApprovalReplayStore(root.resolveSibling("approval-replay.tsv")));}finally{java.util.Arrays.fill(approvalSecret,(byte)0);}
        var runtimeEvents=new com.blockpivot.daemon.core.RuntimeEvents(4096);
        com.blockpivot.daemon.core.Events.install(runtimeEvents);
        InstanceRegistry registry=new InstanceRegistry(root,new com.blockpivot.daemon.core.InstancePersistence(root,root.resolveSibling("instances.tsv")),runtimeEvents);ResourceSampler sampler=new ResourceSampler(600,5);HttpServer server;
        try{server=createServer(bind,port,tlsEnabled);}catch(Exception e){registry.close();sampler.close();throw e;}
        ThreadFactory factory=daemonThreadFactory();ExecutorService executor=daemonExecutor(factory);server.setExecutor(executor);
        com.blockpivot.daemon.license.LicenseVerifier licenseVerifier=null;
        String pubKeyB64=System.getenv("BP_LICENSE_PUBLIC_KEY");
        if(pubKeyB64!=null&&!pubKeyB64.isBlank()){try{licenseVerifier=new com.blockpivot.daemon.license.LicenseVerifier(java.util.Base64.getDecoder().decode(pubKeyB64.trim()));}catch(IllegalArgumentException e){throw new IllegalStateException("BP_LICENSE_PUBLIC_KEY must be a base64 X.509 SPKI Ed25519 public key",e);}}
        com.blockpivot.daemon.license.LicenseStore licenseStore=new com.blockpivot.daemon.license.LicenseStore(root.resolveSibling("license.json"));
        Router router=new Router(registry,sampler,approvals,licenseVerifier,licenseStore);
        var handshakes=new com.blockpivot.bridge.protocol.BridgeHandshakeService(java.time.Clock.systemUTC(),java.time.Duration.ofSeconds(60),30,16384);
        var bridgeKeysValue=System.getenv("BP_BRIDGE_PLUGIN_KEYS");
        var bridgeKeys=bridgeKeysValue==null||bridgeKeysValue.isBlank()?java.util.Set.<String>of():java.util.Arrays.stream(bridgeKeysValue.split(",")).map(String::trim).filter(s->!s.isEmpty()).collect(java.util.stream.Collectors.toUnmodifiableSet());
        var bridgeRouter=new BridgeRouter(handshakes,bridgeKeys);
        server.createContext("/bridge/v1/",ex->handleBridge(ex,bridgeRouter));
        server.createContext("/api/v1/",ex->handle(ex,auth,limiter,tlsEnabled,()->router.route(ex)));
        Runtime.getRuntime().addShutdownHook(shutdownThread(()->{LOG.info("daemon.shutdown.begin");server.stop(2);executor.shutdown();registry.close();sampler.close();LOG.info("daemon.shutdown.complete");}));server.start();LOG.info(()->"daemon.started bind="+bind+" port="+port+" tls="+tlsEnabled);
    }
    /** Java 21 virtual thread factory; Java 17 falls back to daemon named platform threads for local probes. */
    private static ThreadFactory daemonThreadFactory(){
        try{Object builder=Thread.class.getMethod("ofVirtual").invoke(null);Object named=builder.getClass().getMethod("name",String.class,long.class).invoke(builder,"bp-http-",0L);return (ThreadFactory)named.getClass().getMethod("factory").invoke(named);}
        catch(ReflectiveOperationException|RuntimeException unavailable){java.util.concurrent.atomic.AtomicLong counter=new java.util.concurrent.atomic.AtomicLong();return runnable->{Thread t=new Thread(runnable,"bp-http-"+counter.getAndIncrement());t.setDaemon(true);return t;};}
    }
    @SuppressWarnings("unchecked")
    private static ExecutorService daemonExecutor(ThreadFactory factory){
        try{return (ExecutorService)Executors.class.getMethod("newThreadPerTaskExecutor",ThreadFactory.class).invoke(null,factory);}
        catch(ReflectiveOperationException|RuntimeException unavailable){return Executors.newCachedThreadPool(factory);}
    }
    private static Thread shutdownThread(Runnable runnable){
        try{Object builder=Thread.class.getMethod("ofPlatform").invoke(null);Object named=builder.getClass().getMethod("name",String.class).invoke(builder,"bp-shutdown");return (Thread)named.getClass().getMethod("unstarted",Runnable.class).invoke(named,runnable);}
        catch(ReflectiveOperationException|RuntimeException unavailable){Thread thread=new Thread(runnable,"bp-shutdown");thread.setDaemon(false);return thread;}
    }
    private static String requiredEnv(String name){String value=System.getenv(name);if(value==null||value.isBlank())throw new IllegalStateException("Configure "+name);return value;}
    static void validateBind(String bind,int port,boolean tlsEnabled)throws Exception{if(port<1||port>65535)throw new IllegalArgumentException("Invalid port");InetAddress address=InetAddress.getByName(bind);if(!tlsEnabled&&!address.isLoopbackAddress())throw new IllegalStateException("Non-loopback bind requires TLS enabled");}
    static HttpServer createServer(String bind,int port,boolean tlsEnabled)throws Exception{
        validateBind(bind,port,tlsEnabled);if(!tlsEnabled)return HttpServer.create(new InetSocketAddress(bind,port),128);String storePath=requiredEnv("BP_DAEMON_TLS_KEYSTORE");char[] password=requiredEnv("BP_DAEMON_TLS_KEYSTORE_PASSWORD").toCharArray();
        try{KeyStore store=KeyStore.getInstance("PKCS12");try(FileInputStream in=new FileInputStream(storePath)){store.load(in,password);}KeyManagerFactory kmf=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());kmf.init(store,password);SSLContext ssl=SSLContext.getInstance("TLS");ssl.init(kmf.getKeyManagers(),null,new java.security.SecureRandom());HttpsServer https=HttpsServer.create(new InetSocketAddress(bind,port),128);https.setHttpsConfigurator(new com.sun.net.httpserver.HttpsConfigurator(ssl){@Override public void configure(com.sun.net.httpserver.HttpsParameters params){SSLParameters p=getSSLContext().getDefaultSSLParameters();p.setProtocols(new String[]{"TLSv1.3","TLSv1.2"});params.setSSLParameters(p);}});return https;}finally{java.util.Arrays.fill(password,'\0');}
    }
    private static void handle(HttpExchange ex,ApiKeyAuthenticator auth,AddressRateLimiter limiter,boolean tlsEnabled,Handler action)throws IOException{
        String trace=UUID.randomUUID().toString();try{DaemonRequestGuard.Decision d=new DaemonRequestGuard(auth,limiter,tlsEnabled).check(ex,tlsEnabled);if(d!=DaemonRequestGuard.Decision.ALLOW){int status=switch(d){case TLS_REQUIRED->400;case RATE_LIMITED->429;case AUTH_DENIED->401;default->500;};if(d==DaemonRequestGuard.Decision.RATE_LIMITED)ex.getResponseHeaders().set("Retry-After","60");String code=switch(d){case TLS_REQUIRED->"TLS_REQUIRED";case RATE_LIMITED->"RATE_LIMITED";case AUTH_DENIED->"AUTH_DENIED";default->"INTERNAL_ERROR";};String msg=switch(d){case TLS_REQUIRED->"HTTPS required";case RATE_LIMITED->"Too many requests";case AUTH_DENIED->"Unauthorized";default->"Request failed";};json(status,error(code,msg,trace)).send(ex);return;}action.run().send(ex);
        }catch(IllegalArgumentException e){json(400,error("VALIDATION_FAILED","Invalid request",trace)).send(ex);}catch(Exception e){LOG.log(Level.WARNING,"request.failed traceId="+trace+" type="+e.getClass().getSimpleName());json(500,error("INTERNAL_ERROR","Request failed",trace)).send(ex);}finally{ex.close();}
    }
    private static void handleBridge(HttpExchange ex,BridgeRouter bridge)throws IOException{String trace=UUID.randomUUID().toString();try{Response response=bridge.route(ex);if(response==null)response=new Response(404,"{\"code\":\"NOT_FOUND\",\"message\":\"Not found\",\"traceId\":\""+trace+"\"}");response.send(ex);}catch(IllegalArgumentException e){new Response(400,"{\"code\":\"VALIDATION_FAILED\",\"message\":\"Invalid request\",\"traceId\":\""+trace+"\"}").send(ex);}catch(Exception e){LOG.log(Level.WARNING,"bridge.request.failed traceId="+trace);new Response(500,"{\"code\":\"INTERNAL_ERROR\",\"message\":\"Request failed\",\"traceId\":\""+trace+"\"}").send(ex);}finally{ex.close();}}
    private static Response json(int status,String body){return new Response(status,body);}private static String error(String code,String msg,String trace){return "{\"code\":\""+code+"\",\"message\":\""+msg+"\",\"traceId\":\""+trace+"\"}";}
    static String escape(String s){StringBuilder out=new StringBuilder();for(int i=0;i<s.length();i++){char c=s.charAt(i);switch(c){case '\\'->out.append("\\\\");case '"'->out.append("\\\"");case '\n'->out.append("\\n");case '\r'->out.append("\\r");case '\t'->out.append("\\t");default->{if(c<0x20)out.append(String.format("\\u%04x",(int)c));else out.append(c);}}}return out.toString();}
    @FunctionalInterface private interface Handler{Response run()throws Exception;}
    static record Response(int status,String body){void send(HttpExchange ex)throws IOException{byte[] bytes=body.getBytes(StandardCharsets.UTF_8);ex.getResponseHeaders().set("Content-Type","application/json; charset=utf-8");ex.getResponseHeaders().set("Cache-Control","no-store");ex.sendResponseHeaders(status,bytes.length);ex.getResponseBody().write(bytes);}}
}
