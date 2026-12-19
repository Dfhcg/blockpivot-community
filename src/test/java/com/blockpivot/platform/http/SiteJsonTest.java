package com.blockpivot.platform.http;

import com.blockpivot.platform.sites.SiteBinding;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Rendering rules for the site binding endpoint.
 *
 * <p>Pinned here: an earlier {@code renderData} built the envelope with {@code indexOf} arithmetic and
 * emitted {@code {"data"::{...}} - invalid JSON that the endpoint probe caught. The renderer now
 * unwraps with an explicit prefix/suffix check, and this test asserts the wrapped result parses.
 */
class SiteJsonTest {
    private static final UUID SITE_A = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID SITE_B = UUID.fromString("22222222-2222-4222-8222-222222222222");
    private static final UUID ACCOUNT = UUID.fromString("33333333-3333-4333-8333-333333333333");
    private static final Instant T0 = Instant.parse("2030-01-01T00:00:00Z");

    private static SiteBinding binding(UUID site, String keyId, String status) {
        return new SiteBinding(site, ACCOUNT, keyId, status, "aabbccdd11223344aabbccdd11223344",
            T0.minusSeconds(60), 14, 1, T0.minusSeconds(86400));
    }

    @Test void rendersAllContractFields() {
        String json = SiteJson.renderOne(binding(SITE_A, "key_a1", "active"));
        assertTrue(json.contains("\"keyId\":\"key_a1\""));
        assertTrue(json.contains("\"status\":\"active\""));
        assertTrue(json.contains("\"authorising\":true"));
        assertTrue(json.contains("\"graceDays\":14"));
        assertTrue(json.contains("\"version\":1"));
        assertTrue(json.contains("\"fingerprintDigest\":\"aabbccdd11223344aabbccdd11223344\""));
        assertTrue(json.contains("\"boundAt\":"));
    }

    /**
     * Regression guard for the invisible-pending-binding defect: account_id and bound_at are nullable in
     * the schema, and a binding awaiting activation is exactly the row an operator needs to see. If the
     * renderer or the record starts treating those nulls as corruption, this fails.
     */
    @Test void rendersPendingBindingWithoutAccountOrBoundAt() {
        SiteBinding pending = new SiteBinding(SITE_A, null, "key_new", "pending", null, null, 14, 1, null);
        String json = SiteJson.renderOne(pending);
        assertTrue(json.contains("\"accountId\":null"), json);
        assertTrue(json.contains("\"boundAt\":null"), json);
        assertTrue(json.contains("\"fingerprintDigest\":null"), json);
        assertTrue(json.contains("\"lastSeenAt\":null"), json);
        assertTrue(json.contains("\"authorising\":false"), json);
        assertTrue(json.contains("\"allowedTransitions\":[\"active\",\"revoked\"]"), json);
        assertFalse(json.contains("nullnull"), "nulls must be JSON null, not the string 'null' concatenated: " + json);

        String page = SiteJson.renderData(java.util.List.of(
            pending, binding(SITE_A, "key_a1", "active")), SITE_A, 20, -1);
        assertTrue(page.contains("\"bindings\":["), page);
        assertTrue(page.indexOf("key_new") < page.indexOf("key_a1"),
            "both rows must be present, with the pending one rendered first: " + page);
        assertTrue(page.contains("\"included\":2"), page);
    }

    @Test void neverEmitsSecretMaterial() {
        String json = SiteJson.renderOne(binding(SITE_A, "key_a1", "active"));
        assertFalse(json.contains("secret"), "the read model must carry no key material");
        assertFalse(json.contains("Secret"));
        assertFalse(json.contains("hmac"));
    }

    @Test void allowedTransitionsAreSortedAndMatchStatus() {
        String active = SiteJson.renderOne(binding(SITE_A, "key_a1", "active"));
        assertTrue(active.contains("\"allowedTransitions\":[\"revoked\",\"suspended\"]"),
            "transitions must be sorted so bytes are stable across JVM runs");

        String revoked = SiteJson.renderOne(binding(SITE_A, "key_a1", "revoked"));
        assertTrue(revoked.contains("\"allowedTransitions\":[]"), "a revoked binding cannot move anywhere");

        String pending = SiteJson.renderOne(binding(SITE_A, "key_a1", "pending"));
        assertTrue(pending.contains("\"allowedTransitions\":[\"active\",\"revoked\"]"));
    }

    @Test void authorisingIsTrueOnlyForActive() {
        for (String status : SiteBinding.STATUSES) {
            String json = SiteJson.renderOne(binding(SITE_A, "key_a1", status));
            assertEquals("active".equals(status), json.contains("\"authorising\":true"),
                status + " authorising flag");
        }
    }

    @Test void dataPayloadWrapsIntoValidJson() {
        // Mirrors what the handler does: wrap renderData in an envelope with a traceId.
        String rendered = SiteJson.renderData(List.of(binding(SITE_A, "key_a1", "active")), SITE_A, 20, -1);
        String wrapped = "{\"data\":" + rendered + ",\"traceId\":\"abc\"}";
        assertTrue(wrapped.startsWith("{\"data\":{"), "envelope must not contain a doubled brace or colon");
        assertFalse(wrapped.contains("::"), "the earlier indexOf bug emitted a doubled colon");
        // A structural check without pulling in a JSON library: braces must balance.
        int depth = 0;
        for (char c : wrapped.toCharArray()) {
            if (c == '{') depth++;
            else if (c == '}') depth--;
            assertTrue(depth >= 0, "unbalanced closing brace");
        }
        assertEquals(0, depth, "braces must balance");
        assertTrue(wrapped.contains("\"bindings\":["));
    }

    @Test void foreignSiteRowsAreNeverRendered() {
        List<SiteBinding> bindings = List.of(
            binding(SITE_A, "key_a1", "active"),
            binding(SITE_B, "key_b1", "active"));
        SiteJson.Page page = SiteJson.render(bindings, SITE_A, 20, -1);
        assertEquals(1, page.included());
        assertFalse(page.json().contains("key_b1"));
        assertTrue(page.json().contains("key_a1"));
    }

    @Test void pagingFiltersBeforeSlicing() {
        List<SiteBinding> bindings = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            bindings.add(binding(SITE_A, "key_a" + i, "active"));
            bindings.add(binding(SITE_B, "key_b" + i, "active"));
        }
        SiteJson.Page first = SiteJson.render(bindings, SITE_A, 4, -1);
        assertEquals(4, first.included(), "a page must be full when enough same-site rows exist");
        assertTrue(first.truncated());
        SiteJson.Page second = SiteJson.render(bindings, SITE_A, 4, first.nextBefore());
        assertEquals(2, second.included());
        assertFalse(second.truncated());
    }

    @Test void nullInputsAreEmpty() {
        assertEquals(0, SiteJson.render(null, SITE_A, 20, -1).included());
        assertEquals(1, SiteJson.render(java.util.Arrays.asList(null, binding(SITE_A, "k", "active")), SITE_A, 20, -1).included());
        assertTrue(SiteJson.renderOne(null).equals("null"));
        assertEquals(1, SiteJson.render(List.of(binding(SITE_A, "k", "active")), SITE_A, 0, -1).included());
    }

    @Test void rejectedStatusesAndDigests() {
        assertThrows(IllegalArgumentException.class, () -> new SiteBinding(SITE_A, ACCOUNT, "k", "enabled", null, null, 14, 1, T0));
        assertThrows(IllegalArgumentException.class, () -> new SiteBinding(SITE_A, ACCOUNT, "bad key!", "active", null, null, 14, 1, T0));
        assertThrows(IllegalArgumentException.class,
            () -> new SiteBinding(SITE_A, ACCOUNT, "k", "active", "RAW-HARDWARE-FINGERPRINT", null, 14, 1, T0));
        assertThrows(IllegalArgumentException.class, () -> new SiteBinding(SITE_A, ACCOUNT, "k", "active", null, null, -1, 1, T0));
        assertThrows(IllegalArgumentException.class, () -> new SiteBinding(SITE_A, ACCOUNT, "k", "active", null, null, 14, 0, T0));
    }
}