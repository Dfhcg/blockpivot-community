package com.blockpivot.bridge.protocol;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** Loader-neutral skill registry and invocation gate; enforces capability, expiry and approval binding. */
public final class SkillRegistry {
    private static final int MAX_SKILLS = 256;
    private static final int MAX_USED_APPROVALS = 10_000;
    private final Map<String, Registration> skills = new ConcurrentHashMap<>();
    private final Map<String, Instant> usedApprovals = new ConcurrentHashMap<>();
    private final AtomicLong audit = new AtomicLong();
    /** Last clock second at which expired approvals were swept; see invoke(). */
    private long lastApprovalSweepSecond = Long.MIN_VALUE;

    private record Registration(String sessionId, SkillRegistration descriptor, Set<String> sessionCapabilities, Instant registeredAt) { }

    public void register(String sessionId, SkillRegistration registration, Set<String> grantedCapabilities) {
        if (sessionId == null || registration == null || grantedCapabilities == null) throw new IllegalArgumentException("Skill registration inputs are required");
        CapabilityGuard.require(grantedCapabilities, BridgeCapabilities.SKILL_REGISTER);
        if (registration.permissions().stream().anyMatch(p -> !grantedCapabilities.contains(p))) throw new BridgeProtocolException("CAPABILITY_UNAVAILABLE", "Skill requests ungranted capability");
        if (skills.size() >= MAX_SKILLS && !skills.containsKey(registration.skillId())) throw new BridgeProtocolException("CAPACITY_REACHED", "Skill capacity reached");
        skills.put(registration.skillId(), new Registration(sessionId, registration, Set.copyOf(grantedCapabilities), Instant.now()));
    }

    public SkillInvokeResult invoke(SkillInvoke invoke, String sessionId, java.time.Clock clock, java.util.function.BiFunction<SkillRegistration, SkillInvoke, String> executor) {
        if (invoke == null || sessionId == null || clock == null || executor == null) throw new IllegalArgumentException("Invoke inputs are required");
        Registration registration = skills.get(invoke.skillId());
        if (registration == null || !registration.sessionId().equals(sessionId)) throw new BridgeProtocolException("SKILL_NOT_FOUND", "Skill is not registered for this session");
        CapabilityGuard.require(registration.sessionCapabilities(), BridgeCapabilities.SKILL_INVOKE);
        SkillRegistration descriptor = registration.descriptor();
        if (descriptor.permissions().stream().anyMatch(p -> !registration.sessionCapabilities().contains(p))) throw new BridgeProtocolException("CAPABILITY_UNAVAILABLE", "Skill permission is not granted");
        if (descriptor.risk() == SkillRegistration.Risk.high_risk) {
            SkillApproval approval = invoke.approval();
            if (approval == null || !approval.expiresAt().isAfter(clock.instant()) || approval.approvedAt().isAfter(clock.instant())) throw new BridgeProtocolException("APPROVAL_REQUIRED", "Valid approval is required for high-risk skill");
            Instant now = clock.instant();
            synchronized (usedApprovals) {
                // Sweeping the whole map on every invocation was O(n) per call and O(n^2) overall;
                // at the 10k ceiling that makes high-risk skills unusable. Sweep once per clock second.
                long nowSecond = now.getEpochSecond();
                if (nowSecond != lastApprovalSweepSecond) {
                    usedApprovals.entrySet().removeIf(e -> !e.getValue().isAfter(now));
                    lastApprovalSweepSecond = nowSecond;
                }
                if (usedApprovals.size() >= MAX_USED_APPROVALS) throw new BridgeProtocolException("CAPACITY_REACHED", "Approval capacity reached");
                if (usedApprovals.putIfAbsent(approval.approvalId(), approval.expiresAt()) != null) throw new BridgeProtocolException("APPROVAL_REQUIRED", "Approval has already been used");
            }
        }
        String result;
        try { result = executor.apply(descriptor, invoke); }
        catch (RuntimeException e) { return new SkillInvokeResult(BridgeSchemas.SKILL_RESULT, invoke.requestId(), "failed", "{\"error\":\"execution_failed\"}", audit.incrementAndGet() + "", null); }
        if (result == null || result.length() > 16384) result = "{\"error\":\"result_too_large\"}";
        return new SkillInvokeResult(BridgeSchemas.SKILL_RESULT, invoke.requestId(), "ok", result, audit.incrementAndGet() + "", null);
    }

    public List<String> skillIds(String sessionId) {
        return skills.values().stream().filter(r -> r.sessionId().equals(sessionId)).map(r -> r.descriptor().skillId()).sorted().toList();
    }
}
