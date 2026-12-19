package com.blockpivot.platform.http;

import com.blockpivot.platform.api.TierCatalog;
import com.blockpivot.platform.sites.SiteBindingDirectory;
import com.blockpivot.platform.sites.SiteSubscriptionCursor;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Renders the authorization projection the site caches, and the ETag that identifies it.
 *
 * <p>Two properties matter more than the field list:
 *
 * <ul>
 *   <li><b>It excludes validity.</b> {@code fetchedAt}, {@code validUntil} and {@code serverTime} live
 *       in the projection metadata, which the platform signs per response. Putting them in the body
 *       would change the ETag on every refresh, making "nothing changed" impossible to express, and
 *       would make a cached body expire by content rather than by metadata.</li>
 *   <li><b>It is deterministic.</b> Equal inputs produce byte-identical output, because the ETag is
 *       the hash of those bytes and the site verifies the HMAC over exactly the bytes it received.
 *       Tiers are sorted by code then id and capabilities by name, so a re-read of the same catalog
 *       cannot produce a different hash.</li>
 * </ul>
 *
 * <p>Document version 2 adds {@code subscription.readOnlyUntil} (contract amendment §13, migration
 * 002). The field is present for every subscription row, {@code null} when the row has no horizon, so
 * the shape does not depend on the status; adding it changes the body bytes once, which changes the
 * ETag once, which is what should happen to cached content that gained a field. The site treats the
 * body as opaque (it verifies the signature over whatever bytes it was served and never parses the
 * fields), so the version bump signals a shape change to anyone reading the body by hand; it is not a
 * compatibility break.
 *
 * <p>Every string is JSON-escaped here rather than trusted: tier names come from the database and are
 * free text up to 128 characters.
 */
public final class SiteProjectionDocument {

    /** Content bytes plus the quoted ETag (`"<sha256 hex>"`) that identifies them. */
    public record Rendered(String content, String etag) { }

    private SiteProjectionDocument() { }

    public static Rendered render(UUID siteId, SiteBindingDirectory.KeyBinding binding,
                                  SiteSubscriptionCursor.Row subscription, List<TierCatalog.Tier> tiers) {
        if (siteId == null || binding == null || tiers == null) throw new IllegalArgumentException("Invalid projection input");
        StringBuilder out = new StringBuilder(512);
        out.append("{\"version\":2,\"siteId\":").append(quote(siteId.toString()));
        out.append(",\"binding\":{\"status\":").append(quote(binding.status()))
            .append(",\"version\":").append(binding.version())
            .append(",\"graceDays\":").append(binding.graceDays())
            .append(",\"fingerprintDigestHex\":")
            .append(binding.fingerprintDigestHex() == null ? "null" : quote(binding.fingerprintDigestHex()))
            .append('}');
        out.append(",\"subscription\":");
        if (subscription == null) {
            out.append("null");
        } else {
            out.append("{\"status\":").append(quote(subscription.status()))
                .append(",\"expiresAt\":").append(quote(subscription.expiresAt().toString()))
                .append(",\"graceUntil\":")
                .append(subscription.graceUntil() == null ? "null" : quote(subscription.graceUntil().toString()))
                .append(",\"readOnlyUntil\":")
                .append(subscription.readOnlyUntil() == null ? "null" : quote(subscription.readOnlyUntil().toString()))
                .append(",\"version\":").append(subscription.version())
                .append('}');
        }
        List<TierCatalog.Tier> sorted = new ArrayList<>(tiers);
        sorted.sort((left, right) -> {
            int byCode = left.code().compareTo(right.code());
            return byCode != 0 ? byCode : left.id().compareTo(right.id());
        });
        out.append(",\"tiers\":[");
        for (int index = 0; index < sorted.size(); index++) {
            TierCatalog.Tier tier = sorted.get(index);
            if (index > 0) out.append(',');
            out.append("{\"id\":").append(quote(tier.id().toString()))
                .append(",\"code\":").append(quote(tier.code()))
                .append(",\"name\":").append(quote(tier.name()))
                .append(",\"priceMinor\":").append(tier.priceMinor() == null ? "null" : tier.priceMinor().toString())
                .append(",\"currency\":").append(tier.currency() == null ? "null" : quote(tier.currency()))
                .append(",\"revision\":").append(tier.revision())
                .append(",\"capabilities\":[");
            List<String> capabilities = new ArrayList<>(new TreeSet<>(tier.capabilities()));
            for (int capabilityIndex = 0; capabilityIndex < capabilities.size(); capabilityIndex++) {
                if (capabilityIndex > 0) out.append(',');
                out.append(quote(capabilities.get(capabilityIndex)));
            }
            out.append("]}");
        }
        out.append("]}");
        String content = out.toString();
        String digest = com.blockpivot.platform.signature.HmacSignature
            .sha256Hex(content.getBytes(StandardCharsets.UTF_8));
        return new Rendered(content, "\"" + digest + "\"");
    }

    /** Highest active tier revision, or 0 when the catalog is empty - the floor Metadata accepts. */
    public static long tierRevision(List<TierCatalog.Tier> tiers) {
        long highest = 0;
        for (TierCatalog.Tier tier : tiers) highest = Math.max(highest, tier.revision());
        return highest;
    }

    /** JSON string literal, including the surrounding quotes. Public because the refresh response reuses it for its own fields. */
    public static String quote(String value) {
        StringBuilder out = new StringBuilder(value.length() + 2).append('"');
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            switch (character) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (character < 0x20) {
                        out.append(String.format("\\u%04x", (int) character));
                    } else {
                        out.append(character);
                    }
                }
            }
        }
        return out.append('"').toString();
    }
}
