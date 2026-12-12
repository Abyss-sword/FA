package application.adaptive;

import java.time.Instant;
import java.util.List;
import java.util.Locale;

/** 决策后的结果评估；窗口未结束或样本不足时不得给出因果关系。 */
public record OutcomeEvaluation(String id, String profileId, String decisionId, String goalId,
                                String expectedMetric, String expectedDirection,
                                Double expectedMagnitude, String followUpStart, String followUpEnd,
                                Double observedValue, String observedAt, String status,
                                List<String> confounders, String completeness, String conclusion,
                                List<String> limitations, String createdAt, OutcomePlan plan,
                                Double interventionDelta, String goalAchievement,
                                String observationSource) {

    public static final String WAITING = "WAITING";
    public static final String NOT_EXECUTED = "NOT_EXECUTED";
    public static final String INSUFFICIENT = "INSUFFICIENT";
    public static final String MET = "MET";
    public static final String PARTIALLY_MET = "PARTIALLY_MET";
    public static final String NOT_MET = "NOT_MET";
    public static final String CONFOUNDED = "CONFOUNDED";

    /** 兼容 3.3-B 旧构造：没有计划快照时按旧语义评估（不能声称完成）。 */
    /** 兼容 3.3-B 旧构造：没有计划快照与干预分解。 */
    public OutcomeEvaluation(String id, String profileId, String decisionId, String goalId,
                             String expectedMetric, String expectedDirection, Double expectedMagnitude,
                             String followUpStart, String followUpEnd, Double observedValue,
                             String observedAt, String status, List<String> confounders,
                             String completeness, String conclusion, List<String> limitations,
                             String createdAt) {
        this(id, profileId, decisionId, goalId, expectedMetric, expectedDirection, expectedMagnitude,
                followUpStart, followUpEnd, observedValue, observedAt, status, confounders, completeness,
                conclusion, limitations, createdAt, OutcomePlan.empty(), null, "UNKNOWN",
                "AUTOMATIC");
    }

    /** 兼容 v15/v16 旧构造：有快照但没有干预分解字段。 */
    public OutcomeEvaluation(String id, String profileId, String decisionId, String goalId,
                             String expectedMetric, String expectedDirection, Double expectedMagnitude,
                             String followUpStart, String followUpEnd, Double observedValue,
                             String observedAt, String status, List<String> confounders,
                             String completeness, String conclusion, List<String> limitations,
                             String createdAt, OutcomePlan plan) {
        this(id, profileId, decisionId, goalId, expectedMetric, expectedDirection, expectedMagnitude,
                followUpStart, followUpEnd, observedValue, observedAt, status, confounders, completeness,
                conclusion, limitations, createdAt, plan, null, "UNKNOWN", "AUTOMATIC");
    }

    /** 兼容 v17 构造：没有观测来源。 */
    public OutcomeEvaluation(String id, String profileId, String decisionId, String goalId,
                             String expectedMetric, String expectedDirection, Double expectedMagnitude,
                             String followUpStart, String followUpEnd, Double observedValue,
                             String observedAt, String status, List<String> confounders,
                             String completeness, String conclusion, List<String> limitations,
                             String createdAt, OutcomePlan plan, Double interventionDelta,
                             String goalAchievement) {
        this(id, profileId, decisionId, goalId, expectedMetric, expectedDirection, expectedMagnitude,
                followUpStart, followUpEnd, observedValue, observedAt, status, confounders,
                completeness, conclusion, limitations, createdAt, plan, interventionDelta,
                goalAchievement, "AUTOMATIC");
    }

    public OutcomeEvaluation {
        id = required(id, "outcome id");
        profileId = profileId == null || profileId.isBlank() ? "default" : profileId;
        decisionId = required(decisionId, "decision id");
        goalId = goalId == null ? "" : goalId;
        expectedMetric = expectedMetric == null ? "" : expectedMetric;
        expectedDirection = expectedDirection == null ? "" : expectedDirection;
        status = normalizeStatus(status);
        confounders = confounders == null ? List.of() : List.copyOf(confounders);
        completeness = completeness == null ? INSUFFICIENT : completeness.trim().toUpperCase(Locale.ROOT);
        conclusion = conclusion == null ? "" : conclusion;
        limitations = limitations == null ? List.of() : List.copyOf(limitations);
        createdAt = createdAt == null ? Instant.now().toString() : createdAt;
        plan = plan == null ? OutcomePlan.empty() : plan;
        goalAchievement = goalAchievement == null || goalAchievement.isBlank()
                ? "UNKNOWN" : goalAchievement.trim().toUpperCase(Locale.ROOT);
        observationSource = observationSource == null || observationSource.isBlank()
                ? "AUTOMATIC" : observationSource.trim().toUpperCase(Locale.ROOT);
    }

    /** 旧状态归一：PENDING→WAITING；COMPLETE 没有目标快照，不得继续声称完成。 */
    public static String normalizeStatus(String status) {
        String normalized = status == null ? "" : status.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case WAITING, NOT_EXECUTED, INSUFFICIENT, MET, PARTIALLY_MET, NOT_MET, CONFOUNDED -> normalized;
            case "PENDING" -> WAITING;
            case "COMPLETE" -> INSUFFICIENT;
            default -> WAITING;
        };
    }

    public boolean terminal() {
        return !WAITING.equals(status);
    }

    public boolean waiting() {
        return WAITING.equals(status);
    }

    public boolean negative() {
        return NOT_MET.equals(status) || CONFOUNDED.equals(status);
    }

    public OutcomeEvaluation withResult(String newStatus, Double observed, String observedAtIso,
                                        String newCompleteness, String newConclusion,
                                        List<String> newLimitations, OutcomePlan newPlan) {
        return new OutcomeEvaluation(id, profileId, decisionId, goalId, expectedMetric,
                expectedDirection, expectedMagnitude, followUpStart, followUpEnd, observed,
                observedAtIso, newStatus, confounders, newCompleteness, newConclusion,
                newLimitations, createdAt, newPlan == null ? plan : newPlan,
                interventionDelta, goalAchievement, observationSource);
    }

    /** 写入 RC2 干预分解：本次干预相对基线的变化与独立的目标达成状态。 */
    public OutcomeEvaluation withMetrics(Double newInterventionDelta, String newGoalAchievement) {
        return new OutcomeEvaluation(id, profileId, decisionId, goalId, expectedMetric,
                expectedDirection, expectedMagnitude, followUpStart, followUpEnd, observedValue,
                observedAt, status, confounders, completeness, conclusion, limitations, createdAt,
                plan, newInterventionDelta, newGoalAchievement, observationSource);
    }

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " 不能为空");
        return value.trim();
    }
}
