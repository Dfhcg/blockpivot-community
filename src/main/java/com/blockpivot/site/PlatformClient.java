package com.blockpivot.site;

import com.blockpivot.platform.signature.HmacSignature;
import com.blockpivot.platform.signature.ResponseSigner;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import java.util.Objects;

/**
 * Site-side client for the platform API: it signs every request and verifies every response signature.
 *
 * <p>Why this class exists: the platform has emitted {@code X-BP-Response-Signature} since early on,
 * but nothing in this repository ever verified it (threat-model finding F1 - the documented threat
 * model review recorded 0 production callers of {@link ResponseSigner#verify}). The contract requires
 * a site to "verify HTTPS, the response signature/certificate policy, and version monotonicity"
 * before trusting a projection, so the missing consumer meant the control was decorative.
 *
 * <p>Behaviour that is deliberately fail-closed:
 *
 * <ul>
 *   <li>A response whose status, body, nonce or server time does not match the platform signature is
 *       rejected with {@link ResponseRejected} - the caller never sees unverified bytes.</li>
 *   <li>The signature is bound to the exact request nonce, so a replay of an old signed response to a
 *       new request fails.</li>
 *   <li>Server time is checked against the local clock by {@link ResponseSigner#verify}, so a
 *       response replayed much later is also rejected.</li>
 *   <li>Plain HTTP is refused unless the host is loopback, mirroring the platform's own bind guard.
 *       TLS termination is assumed at the proxy; this class does not add or remove TLS.</li>
 *   <li>Response bodies are read with a hard size cap, because the signature covers the body hash and
 *       an unbounded read is a trivial memory-exhaustion vector on untrusted input.</li>
 * </ul>
 *
 * <p>When the deployment relies on TLS plus a trusted platform certificate instead of a response
 * signature (the contract allows either), pass a {@code null} response signing key. In that mode
 * {@link Response#signatureVerified()} is false and callers must not describe the response as
 * signature-verified.
 */
public final class PlatformClient {

    /** Maximum accepted response body. Matches the ceiling {@link ResponseSigner} will sign over. */
    public static final int MAX_BODY_BYTES = 2_000_000;

    /**
     * One received platform response.
     *
     * @param signatureVerified true only when a response signature was present and verified against
     *                          this exact request nonce and the server time inside the skew window
     */
    public record Response(int status, byte[] body, String requestNonce, long serverTime,
                           boolean signatureVerified, String errorCode) {
        public Response {
            Objects.requireNonNull(body, "body");
            body = body.clone();
        }

        @Override public byte[] body() { return body.clone(); }

        public String bodyText() { return new String(body, StandardCharsets.UTF_8); }

        public boolean isSuccess() { return status >= 200 && status < 300; }
    }

    /** A response that could not be trusted. The caller must not read the body it describes. */
    public static final class ResponseRejected extends IOException {
        private static final long serialVersionUID = 1L;
        private final String reason;

        public ResponseRejected(String reason) {
            super("platform response rejected: " + reason);
            this.reason = reason;
        }

        public String reason() { return reason; }
    }

    private final URI base;
    private final String keyId;
    private final byte[] secret;
    private final ResponseSigner responseVerifier;
    private final Duration timeout;
    private final Clock clock;
    private final HttpClient http;

    public PlatformClient(URI base, String keyId, byte[] secret, byte[] responseSigningKey,
                          Duration timeout) {
        this(base, keyId, secret, responseSigningKey, timeout, Clock.systemUTC());
    }

    public PlatformClient(URI base, String keyId, byte[] secret, byte[] responseSigningKey,
                          Duration timeout, Clock clock) {
        Objects.requireNonNull(base, "base");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.timeout = Objects.requireNonNull(timeout, "timeout");
        if (timeout.isZero() || timeout.isNegative()) throw new IllegalArgumentException("timeout must be positive");
        String scheme = base.getScheme() == null ? "" : base.getScheme().toLowerCase(java.util.Locale.ROOT);
        if (!scheme.equals("https") && !scheme.equals("http")) {
            throw new IllegalArgumentException("base URI must use http or https");
        }
        if (scheme.equals("http") && !isLoopback(base.getHost())) {
            throw new IllegalArgumentException("plain http is only allowed for loopback; use https or a local proxy");
        }
        if (base.getRawQuery() != null || base.getRawFragment() != null) {
            throw new IllegalArgumentException("base URI must not carry a query or fragment");
        }
        String path = base.getRawPath() == null ? "" : base.getRawPath();
        if (!path.isEmpty() && !path.equals("/")) {
            throw new IllegalArgumentException("base URI must not carry a path prefix");
        }
        if (keyId == null || !keyId.matches("[A-Za-z0-9._-]{1,64}")) {
            throw new IllegalArgumentException("keyId must match [A-Za-z0-9._-]{1,64}");
        }
        if (secret == null || secret.length < 32) {
            throw new IllegalArgumentException("signing secret must be at least 256 bits");
        }
        if (responseSigningKey != null && responseSigningKey.length < 32) {
            throw new IllegalArgumentException("response signing key must be at least 256 bits");
        }
        this.base = base;
        this.keyId = keyId;
        this.secret = secret.clone();
        this.responseVerifier = responseSigningKey == null ? null : new ResponseSigner(responseSigningKey.clone());
        this.http = HttpClient.newBuilder()
            .connectTimeout(timeout)
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    }

    /** Signs a GET and verifies the response signature. Extra headers may carry e.g. a Bearer session. */
    public Response get(String path, String rawQuery, Map<String, String> extraHeaders)
            throws IOException, InterruptedException {
        return send("GET", path, rawQuery, new byte[0], extraHeaders == null ? Map.of() : extraHeaders);
    }

    public Response get(String path) throws IOException, InterruptedException {
        return get(path, null, Map.of());
    }

    /**
     * Signs and sends one request.
     *
     * @throws ResponseRejected when a response signature (or server time) is missing or invalid; the
     *                          caller must treat the request as failed, not as a valid empty response
     */
    public Response send(String method, String path, String rawQuery, byte[] body,
                         Map<String, String> extraHeaders) throws IOException, InterruptedException {
        Objects.requireNonNull(method, "method");
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(body, "body");
        String query = rawQuery == null ? "" : rawQuery;
        String nonce = HmacSignature.newNonce();
        long timestamp = clock.instant().getEpochSecond();
        String signature;
        try {
            signature = HmacSignature.sign(method, path, query, timestamp, nonce, body, keyId, secret);
        } catch (RuntimeException badInput) {
            throw new IllegalArgumentException("request cannot be signed: " + badInput.getMessage(), badInput);
        }
        URI target;
        try {
            target = new URI(base.getScheme(), null, base.getHost(), base.getPort(),
                path, query.isEmpty() ? null : query, null);
        } catch (java.net.URISyntaxException e) {
            throw new IllegalArgumentException("request target is not a valid URI", e);
        }

        HttpRequest.Builder builder = HttpRequest.newBuilder(target)
            .timeout(timeout)
            .header("X-BP-Key-Id", keyId)
            .header("X-BP-Timestamp", Long.toString(timestamp))
            .header("X-BP-Nonce", nonce)
            .header("X-BP-Content-SHA256", HmacSignature.sha256Hex(body))
            .header("X-BP-Signature", signature);
        if (method.equals("GET")) {
            builder.GET();
        } else {
            builder.method(method, HttpRequest.BodyPublishers.ofByteArray(body));
        }
        for (Map.Entry<String, String> header : extraHeaders.entrySet()) {
            builder.header(header.getKey(), header.getValue());
        }

        HttpResponse<InputStream> response = http.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
        byte[] responseBody;
        try (InputStream in = response.body()) {
            responseBody = readLimited(in, MAX_BODY_BYTES);
        }

        String serverTimeHeader = response.headers().firstValue("X-BP-Server-Time").orElse(null);
        String signatureHeader = response.headers().firstValue("X-BP-Response-Signature").orElse(null);
        String errorCode = response.headers().firstValue("X-BP-Error-Code").orElse(null);
        long serverTime = 0;
        boolean verified = false;

        if (responseVerifier != null) {
            if (signatureHeader == null) throw new ResponseRejected("missing response signature");
            if (serverTimeHeader == null) throw new ResponseRejected("missing server time");
            try {
                serverTime = Long.parseLong(serverTimeHeader);
            } catch (NumberFormatException e) {
                throw new ResponseRejected("malformed server time");
            }
            long now = clock.instant().getEpochSecond();
            if (!responseVerifier.verify(response.statusCode(), responseBody, nonce, serverTime,
                    signatureHeader, now)) {
                // Deliberately one opaque reason: an attacker learns nothing about which of
                // status/body/nonce/time differed, and callers have no legitimate use for the split.
                throw new ResponseRejected("signature mismatch");
            }
            verified = true;
        }

        return new Response(response.statusCode(), responseBody, nonce, serverTime, verified, errorCode);
    }

    /** Key id is not secret and is safe to log; the signing secret is never returned. */
    public String keyId() { return keyId; }

    /** Wipes this client's copy of the signing secret. Later requests fail rather than reuse it. */
    public void close() {
        Arrays.fill(secret, (byte) 0);
    }

    private static byte[] readLimited(InputStream in, int maximum) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int total = 0;
        int read;
        while ((read = in.read(buffer)) >= 0) {
            if (read == 0) continue;
            total += read;
            if (total > maximum) throw new ResponseRejected("response body exceeds " + maximum + " bytes");
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    private static boolean isLoopback(String host) {
        if (host == null) return false;
        String h = host;
        if (h.startsWith("[") && h.endsWith("]")) h = h.substring(1, h.length() - 1);
        if (h.equalsIgnoreCase("localhost") || h.equals("::1") || h.startsWith("127.")) return true;
        try {
            return java.net.InetAddress.getByName(h).isLoopbackAddress();
        } catch (java.net.UnknownHostException e) {
            return false;
        }
    }
}
