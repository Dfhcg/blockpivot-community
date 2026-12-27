package com.blockpivot.daemon.license;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * 授权状态机：离线签名验证 + 在线心跳校验双通道。
 *
 * 状态：
 *  - ACTIVE    离线签名有效且未过期（在线校验若可用则以其过期时间为准）
 *  - GRACE     已过期但距过期未超过 7 天；功能保持不变
 *  - COMMUNITY 无有效码 / 过期超过 7 天 / 在线校验明确判定为撤销（INVALID）
 *
 * 在线校验失败为「不可达(UNREACHABLE)」时不降级——以离线结果为准，保证服务器
 * 断网时不被误伤；只有在线明确返回撤销(INVALID)才立即降级。
 */
public final class LicenseState {

    public static final Duration GRACE = Duration.ofDays(7);

    public enum Status { ACTIVE, GRACE, COMMUNITY }

    public record Decision(Status status, String plan, int seats, Instant expiresAt, Instant graceUntil, String reason) {
        public Decision {
            Objects.requireNonNull(status, "status");
            Objects.requireNonNull(plan, "plan");
        }

        public boolean fullFeatured() {
            return status != Status.COMMUNITY;
        }
    }

    /** 在线校验结果。 */
    public enum Online {
        VALID, INVALID, UNREACHABLE, DISABLED
    }

    /**
     * 计算当前授权决策。
     *
     * @param activated    本地已激活记录（可能为 null）
     * @param offlineValid 离线签名是否仍然有效（由 LicenseVerifier 得出）
     * @param online       最近一次在线校验结果
     * @param onlineExpiresAt 在线返回的权威过期时间（可为 null）
     * @param now          当前时间
     */
    public Decision evaluate(LicenseStore.Activated activated, boolean offlineValid,
                             Online online, Instant onlineExpiresAt, Instant now) {
        Objects.requireNonNull(online, "online");
        Objects.requireNonNull(now, "now");

        // 在线明确撤销：立即降级，无论离线如何
        if (online == Online.INVALID) {
            return new Decision(Status.COMMUNITY, "community", 0, null, null,
                "在线校验判定激活码已撤销");
        }
        if (activated == null) {
            return new Decision(Status.COMMUNITY, "community", 0, null, null, "未激活");
        }
        if (!offlineValid) {
            return new Decision(Status.COMMUNITY, "community", 0, null, null,
                "离线签名无效（可能被篡改）");
        }

        // 权威过期时间：在线可用时以在线为准，否则用离线
        Instant expiry = (online == Online.VALID && onlineExpiresAt != null)
            ? onlineExpiresAt : activated.expiresAt();
        Instant graceUntil = expiry.plus(GRACE);

        if (now.isBefore(expiry)) {
            return new Decision(Status.ACTIVE, activated.plan(), activated.seats(), expiry, graceUntil, "有效");
        }
        if (now.isBefore(graceUntil)) {
            return new Decision(Status.GRACE, activated.plan(), activated.seats(), expiry, graceUntil,
                "已过期，宽限期内（功能不变，剩余 " + remaining(now, graceUntil) + "）");
        }
        return new Decision(Status.COMMUNITY, "community", 0, expiry, graceUntil,
            "已过期超过 7 天宽限期，降级社区版");
    }

    private static String remaining(Instant now, Instant until) {
        long hours = Duration.between(now, until).toHours();
        return hours + " 小时";
    }
}
