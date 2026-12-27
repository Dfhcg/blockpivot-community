package com.blockpivot.daemon.license;

import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * A+ 版本划分的运行时门禁：同一份代码，按授权档位决定功能是否放行。
 *
 * 档位能力取自 docs/phase-10-tiers-permissions.md：
 *  - community（社区/免费）: 文件管理、QQ 绑定、登录插件、（2 条隧道、备份 10 份等配额）
 *  - pro（专业）: 加 模组热重载、内存调整、更多隧道/备份、多用户角色、OneBot 适配层
 *  - business（商业）: 加 删模组、AI 运维、3D 地图、反向 WS、Markdown、细粒度权限、备份不限
 *
 * 状态 → 可用档位：ACTIVE/GRACE 用所购档位；COMMUNITY 一律按 community。
 */
public final class FeatureGate {

    public enum Feature {
        FILE_MANAGEMENT, QQ_BINDING, LOGIN_PLUGIN,
        MOD_TOGGLE, MEMORY_UPDATE, CHUNK_REPAIR, CHUNK_ROLLBACK, FRP_TUNNELS,
        MULTI_USER_ROLES, ONEBOT_ADAPTER,
        MOD_DELETE, AI_OPERATIONS, MAP_3D, ONEBOT_REVERSE_WS, ONEBOT_MARKDOWN,
        FINE_GRAINED_PERMISSIONS, UNLIMITED_BACKUPS
    }

    private static final Set<Feature> COMMUNITY = Set.of(
        Feature.FILE_MANAGEMENT, Feature.QQ_BINDING, Feature.LOGIN_PLUGIN,
        Feature.CHUNK_REPAIR, Feature.FRP_TUNNELS);

    private static final Set<Feature> PRO = union(COMMUNITY, Set.of(
        Feature.MOD_TOGGLE, Feature.MEMORY_UPDATE, Feature.CHUNK_ROLLBACK,
        Feature.MULTI_USER_ROLES, Feature.ONEBOT_ADAPTER));

    private static final Set<Feature> BUSINESS = union(PRO, Set.of(
        Feature.MOD_DELETE, Feature.AI_OPERATIONS, Feature.MAP_3D,
        Feature.ONEBOT_REVERSE_WS, Feature.ONEBOT_MARKDOWN,
        Feature.FINE_GRAINED_PERMISSIONS, Feature.UNLIMITED_BACKUPS));

    private final String effectiveTier;

    public FeatureGate(LicenseState.Decision decision) {
        Objects.requireNonNull(decision, "decision");
        // COMMUNITY 状态强制按 community；ACTIVE/GRACE 用所购档位（未知档位回退 community）
        this.effectiveTier = decision.fullFeatured()
            ? normalize(decision.plan()) : "community";
    }

    public String effectiveTier() {
        return effectiveTier;
    }

    public boolean allows(Feature feature) {
        Objects.requireNonNull(feature, "feature");
        return switch (effectiveTier) {
            case "business" -> BUSINESS.contains(feature);
            case "pro" -> PRO.contains(feature);
            default -> COMMUNITY.contains(feature);
        };
    }

    /** 被锁定功能需要的档位（用于提示"升级到专业版/商业版"）。 */
    public String requiredTierFor(Feature feature) {
        if (COMMUNITY.contains(feature)) return "community";
        if (PRO.contains(feature)) return "pro";
        return "business";
    }

    private static String normalize(String plan) {
        String p = plan == null ? "" : plan.toLowerCase(Locale.ROOT).trim();
        return (p.equals("pro") || p.equals("business")) ? p : "community";
    }

    private static Set<Feature> union(Set<Feature> a, Set<Feature> b) {
        var out = java.util.EnumSet.noneOf(Feature.class);
        out.addAll(a);
        out.addAll(b);
        return Set.copyOf(out);
    }
}
