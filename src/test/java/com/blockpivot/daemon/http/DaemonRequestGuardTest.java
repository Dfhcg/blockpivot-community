package com.blockpivot.daemon.http;

import com.blockpivot.daemon.security.AddressRateLimiter;
import com.blockpivot.daemon.security.ApiKeyAuthenticator;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpContext;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpPrincipal;
import org.junit.jupiter.api.Test;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import static org.junit.jupiter.api.Assertions.*;

class DaemonRequestGuardTest {
    @Test void checksKeyLoopbackTlsAndRateLimit(){byte[] salt=new byte[16];var auth=new ApiKeyAuthenticator("test-key-value-long-enough-32-characters",salt);
        var local=new DaemonRequestGuard(auth,new AddressRateLimiter(5,Duration.ofMinutes(1)),false);
        assertEquals(DaemonRequestGuard.Decision.AUTH_DENIED,local.check(new X("bad",true,true),false));
        assertEquals(DaemonRequestGuard.Decision.ALLOW,local.check(new X("test-key-value-long-enough-32-characters",true,true),false));
        assertEquals(DaemonRequestGuard.Decision.TLS_REQUIRED,local.check(new X("test-key-value-long-enough-32-characters",false,false),false));
        var tls=new DaemonRequestGuard(auth,new AddressRateLimiter(5,Duration.ofMinutes(1)),true);
        assertEquals(DaemonRequestGuard.Decision.ALLOW,tls.check(new X("test-key-value-long-enough-32-characters",false,false),true));
        assertEquals(DaemonRequestGuard.Decision.TLS_REQUIRED,tls.check(new X("test-key-value-long-enough-32-characters",true,true),false));
        var limited=new DaemonRequestGuard(auth,new AddressRateLimiter(1,Duration.ofMinutes(1)),false);
        assertEquals(DaemonRequestGuard.Decision.AUTH_DENIED,limited.check(new X("bad",true,true),false));
        assertEquals(DaemonRequestGuard.Decision.RATE_LIMITED,limited.check(new X("test-key-value-long-enough-32-characters",true,true),false));
        var tlsMismatch=new DaemonRequestGuard(auth,new AddressRateLimiter(5,Duration.ofMinutes(1)),true);
        assertEquals(DaemonRequestGuard.Decision.TLS_REQUIRED,tlsMismatch.check(new X("test-key-value-long-enough-32-characters",false,false),false));
    }
    private static final class X extends HttpExchange{final Headers headers=new Headers();final boolean remoteLoop,localLoop;X(String k,boolean r,boolean l){headers.set("X-BP-Daemon-Key",k);remoteLoop=r;localLoop=l;}public Headers getRequestHeaders(){return headers;}public Headers getResponseHeaders(){return new Headers();}public URI getRequestURI(){return URI.create("http://localhost/");}public String getRequestMethod(){return "GET";}public HttpContext getHttpContext(){return null;}public void close(){}public InputStream getRequestBody(){return InputStream.nullInputStream();}public OutputStream getResponseBody(){return OutputStream.nullOutputStream();}public void sendResponseHeaders(int c,long l){}public InetSocketAddress getRemoteAddress(){return new InetSocketAddress(remoteLoop?"127.0.0.1":"192.0.2.1",1234);}public int getResponseCode(){return 200;}public InetSocketAddress getLocalAddress(){return new InetSocketAddress(localLoop?"127.0.0.1":"192.0.2.2",8787);}public String getProtocol(){return "HTTP/1.1";}public Object getAttribute(String n){return null;}public void setAttribute(String n,Object v){}public void setStreams(InputStream i,OutputStream o){}public HttpPrincipal getPrincipal(){return null;}}
}
