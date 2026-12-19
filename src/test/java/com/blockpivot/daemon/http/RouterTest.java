package com.blockpivot.daemon.http;

import com.blockpivot.daemon.core.InstanceRegistry;
import com.blockpivot.daemon.core.ResourceSampler;
import com.blockpivot.daemon.security.AdminApprovalVerifier;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpContext;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpPrincipal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class RouterTest {
    @TempDir Path root;
    @Test void rejectsMalformedDuplicateTrailingAndEncodedInput() throws Exception {
        var registry=new InstanceRegistry(root);try(var sampler=new ResourceSampler(2,60)){
            var router=router(registry,sampler);
            assertEquals(404,router.route(exchange("GET","/api/v1/nope","",new Headers())).status());
            assertEquals(400,router.route(exchange("POST","/api/v1/instances/create","{bad",new Headers())).status());
            assertEquals(400,router.route(exchange("POST","/api/v1/instances/create","{} {}",new Headers())).status());
            assertEquals(400,router.route(exchange("POST","/api/v1/instances/create","{\"name\":\"a\",\"name\":\"b\",\"directory\":\"x\",\"command\":\"y\"}",new Headers())).status());
            assertEquals(400,router.route(exchange("GET","/api/v1/instances%2f..","",new Headers())).status());
            assertEquals(400,router.route(exchange("GET","/api/v1/console?instance=00000000-0000-4000-8000-000000000000&limit=999999", "",new Headers())).status());
        }finally{registry.close();}
    }
    @Test void approvalBindsExactRequestAndCannotReplay() throws Exception {
        var registry=new InstanceRegistry(root);try(var sampler=new ResourceSampler(2,60)){
            byte[] secret=new byte[32];java.util.Arrays.fill(secret,(byte)9);var verifier=new AdminApprovalVerifier(secret,Clock.fixed(java.time.Instant.parse("2026-01-01T00:00:00Z"),java.time.ZoneOffset.UTC),Duration.ofMinutes(2));var router=new Router(registry,sampler,verifier);
            String body="{\"name\":\"test\",\"directory\":\""+root.toString().replace("\\","\\\\")+"\",\"command\":\"java -version\"}";UUID id=UUID.randomUUID();var headers=approval(verifier,id,"instance.create",sha(body));
            assertEquals(201,router.route(exchange("POST","/api/v1/instances/create",body,headers)).status());assertEquals(403,router.route(exchange("POST","/api/v1/instances/create",body,headers)).status());
            var forged=approval(verifier,UUID.randomUUID(),"instance.create",sha(body));assertEquals(403,router.route(exchange("POST","/api/v1/instances/create",body.replace("test","forged"),forged)).status());
        }finally{registry.close();}
    }
    private Router router(InstanceRegistry r,ResourceSampler s){byte[] k=new byte[32];java.util.Arrays.fill(k,(byte)7);return new Router(r,s,new AdminApprovalVerifier(k,Clock.systemUTC(),Duration.ofMinutes(2)));}
    private static Headers approval(AdminApprovalVerifier v,UUID id,String action,String subject){Headers h=new Headers();h.set("X-BP-Approval-Id",id.toString());h.set("X-BP-Approval-Proof",v.issue(action,subject,id));return h;}
    private static String sha(String s)throws Exception{return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));}
    private static HttpExchange exchange(String m,String p,String b,Headers h){return new FakeExchange(m,p,b,h);}
    private static final class FakeExchange extends HttpExchange{
        private final String method;private final URI uri;private final Headers request;private final ByteArrayOutputStream out=new ByteArrayOutputStream();private final byte[] body;
        FakeExchange(String m,String p,String b,Headers h){method=m;uri=URI.create("http://localhost"+p);body=b.getBytes(StandardCharsets.UTF_8);request=h;}
        public Headers getRequestHeaders(){return request;}public Headers getResponseHeaders(){return new Headers();}public URI getRequestURI(){return uri;}public String getRequestMethod(){return method;}public HttpContext getHttpContext(){return null;}public void close(){}public InputStream getRequestBody(){return new ByteArrayInputStream(body);}public OutputStream getResponseBody(){return out;}public void sendResponseHeaders(int c,long l){}public InetSocketAddress getRemoteAddress(){return new InetSocketAddress("127.0.0.1",10000);}public int getResponseCode(){return 200;}public InetSocketAddress getLocalAddress(){return new InetSocketAddress("127.0.0.1",8787);}public String getProtocol(){return "HTTP/1.1";}public Object getAttribute(String n){return null;}public void setAttribute(String n,Object v){}public void setStreams(InputStream i,OutputStream o){}public HttpPrincipal getPrincipal(){return null;}
    }
}
