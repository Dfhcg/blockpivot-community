package com.blockpivot.site;

import com.blockpivot.platform.session.ProjectionCache;
import com.blockpivot.platform.session.ProjectionSignature;
import com.blockpivot.platform.session.SiteHeartbeatClient;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Real {@link SiteHeartbeatClient.Transport}: asks the platform for the signed projection over
 * {@link PlatformClient}, which signs the request and verifies the response signature.
 *
 * <p>This closes the gap where the heartbeat client could only ever be driven by a test double. It adds
 * no cryptography of its own: request signing, response verification and projection verification stay
 * in {@code PlatformClient} and {@code SiteHeartbeatClient} respectively.
 *
 * <p><b>Key agreement.</b> {@code SiteHeartbeatClient} verifies the projection with the key it was
 * constructed with, so the site must pass
 * {@link ProjectionSignature#deriveProjectionKey(byte[])} applied to the same site secret given to
 * {@link PlatformClient}. Handing the heartbeat client the raw request secret makes every check fail
 * with {@code SIGNATURE_MISSING} - a mismatch that is silent except for the heartbeat outcome, which is
 * why the derivation is exposed as one shared function rather than written twice.
 *
 * <p>This transport never sends version cursors or {@code If-None-Match}, so the platform always returns
 * full content: the transport has no cache to read previous bytes from, and claiming "unchanged" without
 * content would be unusable here. Callers that hold a cache and want to skip the body can use the
 * endpoint directly.
 */
public final class PlatformProjectionSource implements SiteHeartbeatClient.Transport {

    private final PlatformClient client;
    private final UUID siteId;
    private final String fingerprintDigestHex;

    public PlatformProjectionSource(PlatformClient client, UUID siteId) {
        this(client, siteId, null);
    }

    public PlatformProjectionSource(PlatformClient client, UUID siteId, String fingerprintDigestHex) {
        this.client = Objects.requireNonNull(client, "client");
        this.siteId = Objects.requireNonNull(siteId, "siteId");
        if (fingerprintDigestHex != null
                && !fingerprintDigestHex.matches("[0-9a-fA-F]{32,128}")) {
            throw new IllegalArgumentException("fingerprintDigestHex must be 32-128 hex characters");
        }
        this.fingerprintDigestHex = fingerprintDigestHex;
    }

    @Override public SiteHeartbeatClient.Fetched fetch(byte[] keyMaterial, Instant clientTime) throws Exception {
        Objects.requireNonNull(keyMaterial, "keyMaterial");
        Objects.requireNonNull(clientTime, "clientTime");
        StringBuilder body = new StringBuilder(160)
            .append("{\"siteId\":\"").append(siteId)
            .append("\",\"keyId\":\"").append(client.keyId()).append('"');
        if (fingerprintDigestHex != null) {
            body.append(",\"fingerprintDigestHex\":\"").append(fingerprintDigestHex).append('"');
        }
        body.append('}');

        PlatformClient.Response response = client.send("POST", "/v1/site/refresh", null,
            body.toString().getBytes(StandardCharsets.UTF_8), Map.of());
        if (!response.isSuccess()) {
            // PlatformClient already refused an unsigned or mis-signed body before returning here, so a
            // non-2xx is a genuine platform decision and safe to surface.
            throw new IOException("refresh refused: HTTP " + response.status()
                + (response.errorCode() == null ? "" : " " + response.errorCode()));
        }
        SiteRefreshResponse parsed = SiteRefreshResponse.parse(response.body());
        if (parsed == null) throw new IOException("refresh response unusable");
        if (!parsed.authorized()) throw new IOException("refresh not authorised: " + parsed.status());
        if (!siteId.equals(parsed.siteId())) throw new IOException("refresh site mismatch");
        if (parsed.projection() == null) throw new IOException("refresh carried no projection content");

        ProjectionCache.Metadata metadata = new ProjectionCache.Metadata(parsed.siteId(),
            parsed.bindingVersion(), parsed.subscriptionVersion(), parsed.tierRevision(),
            parsed.fetchedAt(), parsed.validUntil(), parsed.serverTime(), parsed.sourceSignature());
        return new SiteHeartbeatClient.Fetched(parsed.siteId(), parsed.serverTime(),
            parsed.sourceSignature(), metadata, parsed.projection());
    }
}
