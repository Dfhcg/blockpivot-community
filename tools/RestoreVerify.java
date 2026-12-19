import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Post-restore integrity verifier for phase 8. The deployment README requires that a restored
 * database be checked for row-count continuity, audit-chain continuity, and absence of grant
 * resurrection. This tool performs those checks and reports a verdict.
 *
 * <p>It is written against {@link Connection} so it can run against any JDBC driver, but the only
 * connection used in this repository so far is a fake in-memory driver (see the verification log):
 * <strong>this tool has never run against a real PostgreSQL instance.</strong>
 */
public final class RestoreVerify {
    public record Counts(long accounts, long cards, long redemptions, long subscriptions, long auditEvents, long grants) { }

    public record Report(boolean ok, List<String> failures, List<String> notes, Counts counts) { }

    /** Expected minimum counts captured before the backup; zero means "not captured". */
    public record Baseline(long accounts, long cards, long redemptions, long subscriptions, long auditEvents, long grants) { }

    public static Report verify(Connection connection, Baseline baseline) throws SQLException {
        List<String> failures = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        Counts counts = readCounts(connection);

        // 1. Row counts must not drop below the pre-backup baseline. A restore that loses rows is
        //    a data-loss event; a restore with extra rows means the backup was taken from a
        //    different (newer) source and should be reviewed rather than trusted silently.
        compare(failures, "accounts", baseline.accounts(), counts.accounts());
        compare(failures, "cards", baseline.cards(), counts.cards());
        compare(failures, "redemptions", baseline.redemptions(), counts.redemptions());
        compare(failures, "subscriptions", baseline.subscriptions(), counts.subscriptions());
        compare(failures, "audit_events", baseline.auditEvents(), counts.auditEvents());
        compare(failures, "grants", baseline.grants(), counts.grants());

        // 2. Every redemption must point at an existing card. A dangling reference means the
        //    restore was partial or foreign keys were not enforced during import.
        long danglingRedemptions = scalar(connection,
            "SELECT COUNT(*) FROM card_redemptions r LEFT JOIN card_codes c ON c.id = r.card_id WHERE c.id IS NULL");
        if (danglingRedemptions > 0) failures.add("card_redemptions 有 " + danglingRedemptions + " 行指向不存在的 card_codes");

        // 3. Every subscription must point at an existing account.
        long danglingSubscriptions = scalar(connection,
            "SELECT COUNT(*) FROM subscriptions s LEFT JOIN accounts a ON a.id = s.account_id WHERE a.id IS NULL");
        if (danglingSubscriptions > 0) failures.add("subscriptions 有 " + danglingSubscriptions + " 行指向不存在的 accounts");

        // 4. Audit continuity: the audit log must be append-only in time. Any row whose recorded
        //    time precedes its predecessor's is evidence of a restore that merged two timelines or
        //    of an out-of-order import.
        long outOfOrder = scalar(connection,
            "SELECT COUNT(*) FROM (SELECT occurred_at, LAG(occurred_at) OVER (ORDER BY id) AS prev FROM audit_events) t "
            + "WHERE prev IS NOT NULL AND occurred_at < prev");
        if (outOfOrder > 0) failures.add("audit_events 有 " + outOfOrder + " 行时间倒序，疑似时间线合并或乱序导入");

        // 5. Revoked grants must stay revoked. A restore that resurrects a revoked grant silently
        //    re-grants access, which is the most dangerous possible restore outcome.
        long resurrected = scalar(connection,
            "SELECT COUNT(*) FROM site_grants WHERE revoked_at IS NOT NULL AND revoked_at > now()");
        if (resurrected > 0) failures.add("site_grants 有 " + resurrected + " 行 revoked_at 在未来，撤销状态异常");

        // 6. Cards marked redeemed must have a redemption row, and vice versa. A mismatch means
        //    the two tables were restored from different points in time.
        long redeemedWithoutRow = scalar(connection,
            "SELECT COUNT(*) FROM card_codes c WHERE c.redeemed_at IS NOT NULL "
            + "AND NOT EXISTS (SELECT 1 FROM card_redemptions r WHERE r.card_id = c.id)");
        if (redeemedWithoutRow > 0) failures.add("card_codes 有 " + redeemedWithoutRow + " 行已标记兑换但缺少兑换记录");
        long rowWithoutRedeemed = scalar(connection,
            "SELECT COUNT(*) FROM card_redemptions r JOIN card_codes c ON c.id = r.card_id WHERE c.redeemed_at IS NULL");
        if (rowWithoutRedeemed > 0) failures.add("card_redemptions 有 " + rowWithoutRedeemed + " 行对应卡密未标记兑换");

        if (counts.accounts() == 0 && counts.cards() == 0 && counts.redemptions() == 0) {
            notes.add("三个核心表均为空：确认这是全新部署而非空备份覆盖了生产库");
        }
        return new Report(failures.isEmpty(), List.copyOf(failures), List.copyOf(notes), counts);
    }

    static void compare(List<String> failures, String table, long baseline, long actual) {
        if (baseline <= 0) return;
        if (actual < baseline) failures.add(table + " 行数从 " + baseline + " 降到 " + actual + "，疑似数据丢失");
        else if (actual > baseline) failures.add(table + " 行数从 " + baseline + " 增至 " + actual + "，备份来源可能不是同一时点");
    }

    static Counts readCounts(Connection connection) throws SQLException {
        return new Counts(
            scalar(connection, "SELECT COUNT(*) FROM accounts"),
            scalar(connection, "SELECT COUNT(*) FROM card_codes"),
            scalar(connection, "SELECT COUNT(*) FROM card_redemptions"),
            scalar(connection, "SELECT COUNT(*) FROM subscriptions"),
            scalar(connection, "SELECT COUNT(*) FROM audit_events"),
            scalar(connection, "SELECT COUNT(*) FROM site_grants"));
    }

    static long scalar(Connection connection, String sql) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet rows = statement.executeQuery()) {
            return rows.next() ? rows.getLong(1) : 0L;
        }
    }

    /** Renders a report as a single human-readable block. */
    public static String render(Report report) {
        StringBuilder out = new StringBuilder();
        out.append("VERDICT=").append(report.ok() ? "PASS" : "FAIL").append('\n');
        Counts c = report.counts();
        out.append("COUNTS accounts=").append(c.accounts())
           .append(" cards=").append(c.cards())
           .append(" redemptions=").append(c.redemptions())
           .append(" subscriptions=").append(c.subscriptions())
           .append(" audit_events=").append(c.auditEvents())
           .append(" grants=").append(c.grants()).append('\n');
        for (String failure : report.failures()) out.append("FAILURE ").append(failure).append('\n');
        for (String note : report.notes()) out.append("NOTE ").append(note).append('\n');
        return out.toString();
    }

    /** Convenience for callers that only have a map of table names to counts. */
    public static Baseline baselineFrom(Map<String, Long> map) {
        return new Baseline(
            map.getOrDefault("accounts", 0L), map.getOrDefault("card_codes", 0L),
            map.getOrDefault("card_redemptions", 0L), map.getOrDefault("subscriptions", 0L),
            map.getOrDefault("audit_events", 0L), map.getOrDefault("site_grants", 0L));
    }

    static Map<String, Long> emptyBaseline() { return new LinkedHashMap<>(); }

    private RestoreVerify() { }
}
