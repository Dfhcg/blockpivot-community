package com.blockpivot.site;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;

/**
 * A parsed {@code POST /v1/site/refresh} response.
 *
 * <p>The site side is the consumer the contract's response-signing requirements exist for, so this
 * type only ever hands back something complete: a payload that is missing a metadata field, carries a
 * version below the cache's floor, or has an unparsable timestamp parses to {@code null} instead of a
 * partially-filled record. Half a projection is worse than none, because the caller would have to sign,
 * cache, and degrade on it.
 *
 * <p>{@code sourceSignature} is verified elsewhere on purpose. {@link com.blockpivot.platform.session.SiteHeartbeatClient}
 * verifies it against the projection key it already holds, so that the same code path works for a
 * transport fed by the platform and for a transport fed by a test double.
 */
public record SiteRefreshResponse(boolean authorized, String status, boolean notChanged, String etag,
                                  UUID siteId, long bindingVersion, long subscriptionVersion, long tierRevision,
                                  Instant fetchedAt, Instant validUntil, Instant serverTime,
                                  byte[] sourceSignature, byte[] projection) {

    // Compact constructor: a record's canonical constructor inherits the record's access, so it cannot
    // be private. Defensive copying happens here and in the accessors below.
    public SiteRefreshResponse {
        sourceSignature = sourceSignature == null ? null : sourceSignature.clone();
        projection = projection == null ? null : projection.clone();
    }

    @Override public byte[] sourceSignature() { return sourceSignature == null ? null : sourceSignature.clone(); }
    @Override public byte[] projection() { return projection == null ? null : projection.clone(); }

    /** A refusal to authorise: no projection, no metadata, nothing to cache. */
    public static SiteRefreshResponse refusal(String status) {
        return new SiteRefreshResponse(false, status, false, null, null, 0, 0, 0, null, null, null, null, null);
    }

    /** Returns null for any deviation from the documented shape; never throws. */
    public static SiteRefreshResponse parse(byte[] body) {
        Object document = JsonValues.parse(body);
        if (!(document instanceof Map<?, ?> raw)) return null;
        @SuppressWarnings("unchecked")
        Map<String, Object> root = (Map<String, Object>) raw;
        Map<String, Object> data = JsonValues.object(root, "data");
        if (data == null) return null;
        Boolean authorized = JsonValues.bool(data, "authorized");
        String status = JsonValues.string(data, "status");
        if (authorized == null || status == null) return null;
        if (!authorized) return refusal(status);

        Boolean notChanged = JsonValues.bool(data, "notChanged");
        String etag = JsonValues.string(data, "etag");
        String siteText = JsonValues.string(data, "siteId");
        Long bindingVersion = JsonValues.number(data, "bindingVersion");
        Long subscriptionVersion = JsonValues.number(data, "subscriptionVersion");
        Long tierRevision = JsonValues.number(data, "tierRevision");
        String fetchedText = JsonValues.string(data, "fetchedAt");
        String validText = JsonValues.string(data, "validUntil");
        String serverText = JsonValues.string(data, "serverTime");
        String signatureHex = JsonValues.string(data, "sourceSignature");
        String projectionText = JsonValues.string(data, "projection");
        if (notChanged == null || etag == null || siteText == null || signatureHex == null) return null;
        if (bindingVersion == null || subscriptionVersion == null || tierRevision == null) return null;
        // These floors are ProjectionCache.Metadata's own preconditions; catching them here turns a
        // server bug into a null parse instead of an exception inside the heartbeat loop.
        if (bindingVersion < 1 || subscriptionVersion < 1 || tierRevision < 0) return null;
        UUID site;
        try {
            site = UUID.fromString(siteText);
        } catch (IllegalArgumentException malformed) {
            return null;
        }
        Instant fetchedAt = instant(fetchedText);
        Instant validUntil = instant(validText);
        Instant serverTime = instant(serverText);
        if (fetchedAt == null || validUntil == null || serverTime == null) return null;
        if (validUntil.isBefore(fetchedAt.plusSeconds(1))) return null; // at least one second of validity
        if (validUntil.isAfter(fetchedAt.plus(Duration.ofDays(1)))) return null;
        byte[] signature;
        try {
            if (signatureHex.length() != 64) return null;
            signature = HexFormat.of().parseHex(signatureHex);
        } catch (IllegalArgumentException malformed) {
            return null;
        }
        byte[] projection = null;
        if (projectionText != null) {
            try {
                projection = Base64.getUrlDecoder().decode(projectionText);
            } catch (IllegalArgumentException malformed) {
                return null;
            }
            if (projection.length == 0) return null;
        } else if (!notChanged) {
            return null; // a changed projection without content cannot be cached or verified
        }
        if (notChanged && projection != null) return null; // the platform promises to omit content
        return new SiteRefreshResponse(true, status, notChanged, etag, site, bindingVersion,
            subscriptionVersion, tierRevision, fetchedAt, validUntil, serverTime, signature, projection);
    }

    private static Instant instant(String value) {
        if (value == null || value.length() > 40) return null;
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException malformed) {
            return null;
        }
    }

    /** Convenience for callers that only log the outcome. */
    @Override public String toString() {
        return "SiteRefreshResponse[authorized=" + authorized + ", status=" + status
            + ", notChanged=" + notChanged + ", bindingVersion=" + bindingVersion
            + ", subscriptionVersion=" + subscriptionVersion + ", tierRevision=" + tierRevision
            + ", validUntil=" + validUntil + ", projectionBytes="
            + (projection == null ? 0 : projection.length) + "]";
    }
}
