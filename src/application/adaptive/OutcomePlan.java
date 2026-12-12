package application.adaptive;

import java.time.Instant;
import java.util.List;

/**
 * 结果评价的计划快照：目标版本、目标值/范围/最小有意义变化、基线、数据版本、观察窗口与执行状态。
 *
 * <p>评估时只读本快照，不读“当前目标”；目标后来被修改也不改写历史评价。</p>
 */
public record OutcomePlan(Integer goalRevision, Double expectedTargetValue, Double expectedRangeLow,
                          Double expectedRangeHigh, Double minMeaningfulChange, Double baselineValue,
                          String datasetVersion, String executionState, String observedWindowStart,
                          String observedWindowEnd, String evaluatedAt, List<String> evidenceRefs,
                          String policyVersion, String expectedScope, String decisionAt,
                          String appliedAt, String executedAt, String executionDeadline) {

    /** 兼容 v18 构造：无执行宽限截止。 */
    public OutcomePlan(Integer goalRevision, Double expectedTargetValue, Double expectedRangeLow,
                       Double expectedRangeHigh, Double minMeaningfulChange, Double baselineValue,
                       String datasetVersion, String executionState, String observedWindowStart,
                       String observedWindowEnd, String evaluatedAt, List<String> evidenceRefs,
                       String policyVersion, String expectedScope, String decisionAt,
                       String appliedAt, String executedAt) {
        this(goalRevision, expectedTargetValue, expectedRangeLow, expectedRangeHigh,
                minMeaningfulChange, baselineValue, datasetVersion, executionState,
                observedWindowStart, observedWindowEnd, evaluatedAt, evidenceRefs, policyVersion,
                expectedScope, decisionAt, appliedAt, executedAt, "");
    }

    /** 兼容 v15/v16 旧构造：时间分解未知。 */
    public OutcomePlan(Integer goalRevision, Double expectedTargetValue, Double expectedRangeLow,
                       Double expectedRangeHigh, Double minMeaningfulChange, Double baselineValue,
                       String datasetVersion, String executionState, String observedWindowStart,
                       String observedWindowEnd, String evaluatedAt, List<String> evidenceRefs,
                       String policyVersion, String expectedScope) {
        this(goalRevision, expectedTargetValue, expectedRangeLow, expectedRangeHigh,
                minMeaningfulChange, baselineValue, datasetVersion, executionState,
                observedWindowStart, observedWindowEnd, evaluatedAt, evidenceRefs, policyVersion,
                expectedScope, null, null, null);
    }

    /** 兼容 v15 旧构造：范围未知。 */
    public OutcomePlan(Integer goalRevision, Double expectedTargetValue, Double expectedRangeLow,
                       Double expectedRangeHigh, Double minMeaningfulChange, Double baselineValue,
                       String datasetVersion, String executionState, String observedWindowStart,
                       String observedWindowEnd, String evaluatedAt, List<String> evidenceRefs,
                       String policyVersion) {
        this(goalRevision, expectedTargetValue, expectedRangeLow, expectedRangeHigh,
                minMeaningfulChange, baselineValue, datasetVersion, executionState,
                observedWindowStart, observedWindowEnd, evaluatedAt, evidenceRefs, policyVersion, "");
    }

    public static final String EXECUTION_UNKNOWN = "UNKNOWN";
    public static final String EXECUTION_NOT_EXECUTED = "NOT_EXECUTED";
    public static final String EXECUTION_APPLIED = "APPLIED";
    public static final String EXECUTION_REJECTED = "REJECTED";
    public static final String EXECUTION_CONFLICT = "CONFLICT";
    /** 计划已修改，但观察窗口没有实际有效训练。 */
    public static final String EXECUTION_PLANNED_ONLY = "PLANNED_ONLY";
    /** 计划已修改且找到实际有效训练。 */
    public static final String EXECUTION_EXECUTED = "EXECUTED";
    /** 实际训练存在，但只完成部分目标重量/组数。 */
    public static final String EXECUTION_PARTIALLY_EXECUTED = "PARTIALLY_EXECUTED";
    /** 训练了目标动作，但不是目标日程或建议重量。 */
    public static final String EXECUTION_DEVIATED = "DEVIATED";
    /** 缺少可核验的日程/时间/处方关联，不能下结论。 */
    public static final String EXECUTION_UNVERIFIED = "UNVERIFIED";
    /** 实际完成但晚于目标日程日期。 */
    public static final String EXECUTION_DELAYED = "DELAYED";
    /** 原观察窗口到期仍可能执行（推迟/等待），不能提前终结。 */
    public static final String EXECUTION_POSTPONED = "POSTPONED";
    /** 日程/会话被明确取消。 */
    public static final String EXECUTION_CANCELLED = "CANCELLED";

    public OutcomePlan {
        datasetVersion = datasetVersion == null ? "" : datasetVersion;
        executionState = executionState == null || executionState.isBlank()
                ? EXECUTION_UNKNOWN : executionState.trim().toUpperCase(java.util.Locale.ROOT);
        observedWindowStart = observedWindowStart == null ? null : observedWindowStart;
        observedWindowEnd = observedWindowEnd == null ? null : observedWindowEnd;
        evaluatedAt = evaluatedAt == null ? null : evaluatedAt;
        evidenceRefs = evidenceRefs == null ? List.of() : List.copyOf(evidenceRefs);
        policyVersion = policyVersion == null ? "" : policyVersion;
        expectedScope = expectedScope == null ? "" : expectedScope.trim();
        decisionAt = decisionAt == null ? "" : decisionAt;
        appliedAt = appliedAt == null ? "" : appliedAt;
        executedAt = executedAt == null ? "" : executedAt;
        executionDeadline = executionDeadline == null ? "" : executionDeadline;
    }

    public static OutcomePlan empty() {
        return new OutcomePlan(null, null, null, null, null, null, "", EXECUTION_UNKNOWN,
                null, null, null, List.of(), "", "");
    }

    public boolean windowEnded(String todayIso) {
        if (observedWindowEnd == null || todayIso == null) {
            return false;
        }
        return observedWindowEnd.compareTo(todayIso) <= 0;
    }

    public OutcomePlan withExecution(String state) {
        return new OutcomePlan(goalRevision, expectedTargetValue, expectedRangeLow, expectedRangeHigh,
                minMeaningfulChange, baselineValue, datasetVersion, state, observedWindowStart,
                observedWindowEnd, evaluatedAt, evidenceRefs, policyVersion, expectedScope,
                decisionAt, appliedAt, executedAt, executionDeadline);
    }

    public OutcomePlan withExpectedScope(String scope) {
        return new OutcomePlan(goalRevision, expectedTargetValue, expectedRangeLow, expectedRangeHigh,
                minMeaningfulChange, baselineValue, datasetVersion, executionState, observedWindowStart,
                observedWindowEnd, evaluatedAt, evidenceRefs, policyVersion,
                scope == null ? "" : scope.trim(), decisionAt, appliedAt, executedAt, executionDeadline);
    }

    public OutcomePlan withAppliedAt(String at) {
        return new OutcomePlan(goalRevision, expectedTargetValue, expectedRangeLow, expectedRangeHigh,
                minMeaningfulChange, baselineValue, datasetVersion, executionState, observedWindowStart,
                observedWindowEnd, evaluatedAt, evidenceRefs, policyVersion, expectedScope,
                decisionAt, at == null ? appliedAt : at, executedAt, executionDeadline);
    }

    /** 首次实际执行后，以执行日重新建立干预观察窗口，并保存执行时间。 */
    public OutcomePlan fromFirstExecution(String executionIso, String newStart, String newEnd) {
        return new OutcomePlan(goalRevision, expectedTargetValue, expectedRangeLow, expectedRangeHigh,
                minMeaningfulChange, baselineValue, datasetVersion, executionState, newStart, newEnd,
                evaluatedAt, evidenceRefs, policyVersion, expectedScope, decisionAt, appliedAt,
                executionIso, executionDeadline);
    }

    public OutcomePlan withExecutionDeadline(String deadline) {
        return new OutcomePlan(goalRevision, expectedTargetValue, expectedRangeLow, expectedRangeHigh,
                minMeaningfulChange, baselineValue, datasetVersion, executionState, observedWindowStart,
                observedWindowEnd, evaluatedAt, evidenceRefs, policyVersion, expectedScope,
                decisionAt, appliedAt, executedAt, deadline == null ? "" : deadline);
    }

    public OutcomePlan evaluated(String dataset, String at, List<String> refs) {
        return new OutcomePlan(goalRevision, expectedTargetValue, expectedRangeLow, expectedRangeHigh,
                minMeaningfulChange, baselineValue, dataset == null ? "" : dataset, executionState,
                observedWindowStart, observedWindowEnd, at == null ? Instant.now().toString() : at,
                refs == null ? List.of() : List.copyOf(refs), policyVersion, expectedScope,
                decisionAt, appliedAt, executedAt, executionDeadline);
    }
}
