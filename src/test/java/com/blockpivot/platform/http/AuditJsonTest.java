package com.blockpivot.platform.http;

import com.blockpivot.platform.audit.AuditLog;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Paging and scoping rules for the audit read endpoint.
 *
 * <p>The first version of this logic sliced the raw entry list and then skipped other sites' rows,
 * which produced short pages and a nextBefore that pointed into the unfiltered list. These tests pin
 * the corrected contract: filter first, page second, and never let a foreign site through.
 */
class AuditJsonTest {
    private static final UUID SITE_A = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID SITE_B = UUID.fromString("22222222-2222-4222-8222-222222222222");

    private static AuditLog tenPlusOne() {
        AuditLog log = new AuditLog(1000);
        for (int i = 0; i < 10; i++) log.record("acct", SITE_A.toString(), "action" + i, "site", SITE_A.toString(), "ok", "trace" + i, null);
        log.record("acct", SITE_B.toString(), "foreign", "site", SITE_B.toString(), "ok", "traceX", null);
        return log;
    }

    @Test void pagesContainLimitEntriesAndDoNotOverlap() {
        List<AuditLog.Entry> entries = tenPlusOne().snapshot();
        AuditJson.Page first = AuditJson.render(entries, SITE_A, 4, -1);
        assertEquals(4, first.included());
        assertTrue(first.truncated());
        assertTrue(first.json().contains("\"action9\""));
        assertTrue(first.json().contains("\"action6\""));
        assertFalse(first.json().contains("\"action5\""));
        assertFalse(first.json().contains("foreign"));

        int next = Integer.parseInt(first.json().replaceAll(".*\"nextBefore\":(\\d+).*", "$1"));
        AuditJson.Page second = AuditJson.render(entries, SITE_A, 4, next);
        assertEquals(4, second.included());
        assertTrue(second.json().contains("\"action5\""));
        assertTrue(second.json().contains("\"action2\""));
        assertFalse(second.json().contains("\"action6\""));

        int next2 = Integer.parseInt(second.json().replaceAll(".*\"nextBefore\":(\\d+).*", "$1"));
        AuditJson.Page third = AuditJson.render(entries, SITE_A, 4, next2);
        assertEquals(2, third.included());
        assertTrue(third.json().contains("\"action1\""));
        assertTrue(third.json().contains("\"action0\""));
        assertFalse(third.truncated());
    }

    @Test void everyEntryAppearsExactlyOnceAcrossPages() {
        List<AuditLog.Entry> entries = tenPlusOne().snapshot();
        java.util.Set<String> seen = new java.util.HashSet<>();
        int before = -1;
        while (true) {
            AuditJson.Page page = AuditJson.render(entries, SITE_A, 3, before);
            var matcher = java.util.regex.Pattern.compile("\"action(\\d+)\"").matcher(page.json());
            while (matcher.find()) assertTrue(seen.add(matcher.group(1)), "duplicate action" + matcher.group(1));
            if (!page.truncated()) break;
            before = Integer.parseInt(page.json().replaceAll(".*\"nextBefore\":(\\d+).*", "$1"));
        }
        assertEquals(10, seen.size());
    }

    @Test void limitIsClampedIntoRange() {
        List<AuditLog.Entry> entries = tenPlusOne().snapshot();
        assertEquals(1, AuditJson.render(entries, SITE_A, 0, -1).included());
        assertEquals(1, AuditJson.render(entries, SITE_A, -5, -1).included());
        assertEquals(10, AuditJson.render(entries, SITE_A, 999999, -1).included());
    }

    @Test void foreignSiteIsNeverRendered() {
        List<AuditLog.Entry> entries = tenPlusOne().snapshot();
        AuditJson.Page foreign = AuditJson.render(entries, SITE_B, 10, -1);
        assertEquals(1, foreign.included());
        assertTrue(foreign.json().contains("foreign"));
        assertFalse(foreign.json().contains("\"action9\""));
    }

    @Test void nullInputsProduceEmptyPage() {
        assertEquals(0, AuditJson.render(null, SITE_A, 10, -1).included());
        assertEquals(0, AuditJson.render(tenPlusOne().snapshot(), null, 10, -1).included());
    }

    @Test void stringsAreEscapedAndLoneSurrogatesReplaced() {
        assertEquals("\"a\\\"b\"", AuditJson.quote("a\"b"));
        assertEquals("\"a\\\\b\"", AuditJson.quote("a\\b"));
        assertEquals("\"a\\nb\"", AuditJson.quote("a\nb"));
        assertEquals("\"a\\u0001b\"", AuditJson.quote("a\u0001b"));
        assertEquals("null", AuditJson.quote(null));
        assertEquals("\"\\ufffd\"", AuditJson.quote("\ud800"));
        assertEquals("\"\\ufffd\"", AuditJson.quote("\udc00"));
        assertEquals("\"\ud83d\ude00\"", AuditJson.quote("\ud83d\ude00"));
    }

    @Test void boundedQueryParameterParsing() {
        assertEquals(42, AuditJson.parseBounded("42", -1, 200));
        assertEquals(200, AuditJson.parseBounded("999", -1, 200));
        assertEquals(-1, AuditJson.parseBounded(null, -1, 200));
        assertEquals(-1, AuditJson.parseBounded("-5", -1, 200));
        assertEquals(-1, AuditJson.parseBounded("12a", -1, 200));
        assertEquals(-1, AuditJson.parseBounded("", -1, 200));
        assertEquals(-1, AuditJson.parseBounded("999999999999", -1, 200));
    }

    /**
     * The database-backed route renders a window it was handed instead of re-deriving one, so the
     * scoping and the paging flags have to survive that hand-off.
     */
    @Test void renderWindowReappliesSiteScopeAndPassesPagingFlagsThrough() {
        AuditLog log = tenPlusOne();
        List<AuditLog.Entry> mixed = new java.util.ArrayList<>(log.snapshot());
        AuditJson.Page own = AuditJson.renderWindow(mixed, SITE_A, 7, true);
        assertTrue(own.json().contains("\"action0\""), own.json());
        assertFalse(own.json().contains("foreign"), "a foreign-site row must not be rendered just because it was handed in: " + own.json());
        assertEquals(10, own.included(), "only the requested site counts toward the page size");
        assertTrue(own.json().contains("\"truncated\":true"), own.json());
        assertTrue(own.json().contains("\"nextBefore\":7"), own.json());

        AuditJson.Page last = AuditJson.renderWindow(mixed, SITE_A, 0, false);
        assertTrue(last.json().contains("\"truncated\":false"), last.json());
        assertTrue(last.json().contains("\"nextBefore\":0"), last.json());
        assertFalse(last.truncated());

        // A negative nextBefore cannot escape into the response as a bogus cursor.
        assertTrue(AuditJson.renderWindow(mixed, SITE_A, -5, true).json().contains("\"nextBefore\":0"));
        assertEquals(0, AuditJson.renderWindow(null, SITE_A, 0, false).included());
        assertEquals(0, AuditJson.renderWindow(mixed, null, 0, false).included());
        assertTrue(AuditJson.renderWindow(List.of(), SITE_A, 0, false).json().contains("\"entries\":[]"));
    }

    /** render() and renderWindow() must agree byte for byte on the same window, or pages would drift. */
    @Test void windowAndRenderAgreeOnTheSameSlice() {
        List<AuditLog.Entry> entries = tenPlusOne().snapshot();
        AuditJson.Page rendered = AuditJson.render(entries, SITE_A, 4, -1);
        List<AuditLog.Entry> window = new java.util.ArrayList<>();
        for (int i = 6; i < 10; i++) window.add(entries.get(i));
        AuditJson.Page windowed = AuditJson.renderWindow(window, SITE_A, 6, true);
        assertEquals(rendered.json(), windowed.json(), "the same four entries must serialise identically");
    }
}
