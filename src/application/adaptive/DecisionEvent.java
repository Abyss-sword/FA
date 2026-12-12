package application.adaptive;

import java.time.Instant;
import java.util.List;
import java.util.Locale;

/** 不可变决策历史：建议、确认、拒绝、回滚、冲突都追加，不覆盖。 */
public record DecisionEvent(String id, String profileId, String goalId, String baselineId,
                            List<String> findingIds, String action, String proposedChangeJson,
                            List<String> reasonCodes, String policyVersion, String algorithmVersion,
                            String actor, Integer beforeRevision, Integer afterRevision, String createdAt,
                            DecisionBasis basis) {

    /** 兼容 3.3-B 旧构造：没有结构化依据。 */
    public DecisionEvent(String id, String profileId, String goalId, String baselineId,
                         List<String> findingIds, String action, String proposedChangeJson,
                         List<String> reasonCodes, String policyVersion, String algorithmVersion,
                         String actor, Integer beforeRevision, Integer afterRevision, String createdAt) {
        this(id, profileId, goalId, baselineId, findingIds, action, proposedChangeJson, reasonCodes,
                policyVersion, algorithmVersion, actor, beforeRevision, afterRevision, createdAt,
                DecisionBasis.unknown());
    }

    public DecisionEvent {
        id = required(id, "decision id");
        profileId = profileId == null || profileId.isBlank() ? "default" : profileId;
        goalId = goalId == null ? "" : goalId;
        baselineId = baselineId == null ? "" : baselineId;
        findingIds = findingIds == null ? List.of() : List.copyOf(findingIds);
        action = required(action, "action").toUpperCase(Locale.ROOT);
        proposedChangeJson = proposedChangeJson == null || proposedChangeJson.isBlank() ? "{}" : proposedChangeJson;
        reasonCodes = reasonCodes == null ? List.of() : List.copyOf(reasonCodes);
        policyVersion = policyVersion == null ? "" : policyVersion;
        algorithmVersion = algorithmVersion == null ? "" : algorithmVersion;
        actor = actor == null || actor.isBlank() ? "SYSTEM" : actor;
        createdAt = createdAt == null ? Instant.now().toString() : createdAt;
        basis = basis == null ? DecisionBasis.unknown() : basis;
    }

    public boolean requiresConfirmation() {
        return "PROPOSE_CHANGE".equals(action);
    }

    /** 是否是可以产生干预效果评价的动作（只有改变计划的决策才需要结果评价）。 */
    public boolean isIntervention() {
        return "PROPOSE_CHANGE".equals(action);
    }

    public boolean isAuditOnly() {
        return switch (action) {
            case "CONFIRM", "REJECT", "APPLY_CONFLICT", "APPLY_FAILED", "REVERSAL_PROPOSED" -> true;
            default -> false;
        };
    }

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " 不能为空");
        return value.trim();
    }
}
