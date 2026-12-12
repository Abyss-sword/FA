package application.adaptive;

import application.ProposalService;
import application.analysis.core.AnalysisDataset;
import application.analysis.core.AnalysisTask;
import application.analysis.core.GoalMetricCatalog;
import application.analysis.core.MetricObservation;
import application.analysis.core.ProfessionalSufficiency;
import application.analysis.core.SufficiencyAssessment;
import application.analysis.core.UnifiedAnalysisService;
import intelligence.DataCompleteness;
import intelligence.JsonText;
import model.TrainingPlan;
import service.PlannedWorkoutStore;
import storage.AdaptiveDecisionStorage;
import storage.DatabaseTrainingPlanStorage;
import storage.TrainingSessionStorage;
import util.SimpleJson;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 3.3 自适应闭环受控执行：目标 → 统一数据集/指标 → 充分度 → 受约束决策 → 提案 → 结果评价。
 *
 * <p>安全边界：</p>
 * <ul>
 *   <li>策略只允许白名单动作；数据不足/冷却期/无基线/历史未达预期时降级为收集数据、等待或复查；</li>
 *   <li>本服务绝不自动写训练计划；真正的计划修改仍必须走 ProposalService + 用户确认；</li>
 *   <li>只有 PROPOSE_CHANGE（干预）才创建结果评价；WAIT/COLLECT/HOLD 不伪造干预效果；</li>
 *   <li>结果评价只读决策当时的目标/窗口/基线快照，不用“当前目标”改写历史。</li>
 * </ul>
 */
public final class AdaptiveDecisionService {

    public static final String ACTION_COLLECT = "COLLECT_MORE_DATA";
    public static final String ACTION_WAIT = "WAIT";
    public static final String ACTION_REVIEW = "REVIEW";
    public static final String ACTION_HOLD = "HOLD";
    public static final String ACTION_PROPOSE = "PROPOSE_CHANGE";
    /** RC4：原窗口到期后的执行宽限；避免把仍可能推迟执行的干预提前终结。 */
    public static final int EXECUTION_GRACE_DAYS = 14;
    public static final String ACTION_CONFIRM = "CONFIRM";
    public static final String ACTION_REJECT = "REJECT";
    public static final String ACTION_APPLY_CONFLICT = "APPLY_CONFLICT";
    public static final String ACTION_APPLY_FAILED = "APPLY_FAILED";
    public static final String ACTION_REVERSAL_PROPOSED = "REVERSAL_PROPOSED";

    public static final String ALGORITHM_VERSION = "3.3-HARDENING";
    public static final int DECISION_MAX_AGE_DAYS = 14;
    public static final int BASELINE_VALID_DAYS = 28;

    private final AdaptiveDecisionStorage storage;
    private final UnifiedAnalysisService analysis;
    private final ProgressionLoadPlanner loadPlanner;

    public AdaptiveDecisionService() {
        this(new AdaptiveDecisionStorage(), new UnifiedAnalysisService());
    }

    public AdaptiveDecisionService(AdaptiveDecisionStorage storage, UnifiedAnalysisService analysis) {
        this(storage, analysis, new ProgressionLoadPlanner());
    }

    public AdaptiveDecisionService(AdaptiveDecisionStorage storage, UnifiedAnalysisService analysis,
                                   ProgressionLoadPlanner loadPlanner) {
        this.storage = storage == null ? new AdaptiveDecisionStorage() : storage;
        this.analysis = analysis == null ? new UnifiedAnalysisService() : analysis;
        this.loadPlanner = loadPlanner == null ? new ProgressionLoadPlanner() : loadPlanner;
    }

    // ------------------------------------------------------------------
    // 目标 / 基线 / 策略
    // ------------------------------------------------------------------

    /** 保存目标：指标必须属于目标类型；同一 id 更新时 revision 单调递增（G-4）。 */
    public GoalState saveGoal(GoalState goal) {
        validateGoal(goal);
        GoalState previous = storage.goal(goal.id()).orElse(null);
        GoalState toSave = goal;
        if (previous != null) {
            int nextRevision = goal.revision() <= previous.revision()
                    ? previous.revision() + 1 : goal.revision();
            String achievement = goal.achievementState();
            if (!gateTypeOrMetricSame(previous, goal)) {
                achievement = GoalState.ACHIEVEMENT_NOT_STARTED;
            }
            toSave = new GoalState(goal.id(), goal.profileId(), goal.goalType(), goal.targetMetricId(),
                    goal.targetDirection(), goal.targetScope(), goal.targetValue(), goal.horizonWeeks(),
                    goal.constraintsJson(), goal.priority(), goal.confidence(), goal.state(),
                    nextRevision, previous.createdAt(), Instant.now().toString(), goal.targetUnit(),
                    goal.targetRangeLow(), goal.targetRangeHigh(), goal.minMeaningfulChange(),
                    achievement, goal.achievedAt());
        }
        storage.saveGoal(toSave);
        if (storage.activePolicy(toSave.profileId(), toSave.goalType()).isEmpty()) {
            storage.savePolicy(defaultPolicy(toSave.profileId(), toSave.goalType()));
        }
        return toSave;
    }

    public void saveBaseline(PersonalBaseline baseline) {
        storage.saveBaseline(baseline);
    }

    public void savePolicy(AdaptivePolicy policy) {
        storage.savePolicy(policy);
    }

    public Optional<GoalState> activeGoal(String profileId) {
        return storage.activeGoal(profileId);
    }

    public Optional<GoalState> goal(String goalId) {
        return storage.goal(goalId);
    }

    public List<GoalState> goals(String profileId) {
        return storage.goals(profileId, 20);
    }

    public Optional<DecisionEvent> decision(String id) {
        return storage.decision(id);
    }

    public List<DecisionEvent> history(String profileId, String goalId) {
        return storage.decisions(profileId, goalId, 50);
    }

    public List<DecisionEvent> history(String profileId, int limit) {
        return storage.allDecisions(profileId, limit);
    }

    public Optional<PersonalBaseline> latestBaseline(GoalState goal) {
        return storage.latestBaselineForGoal(goal);
    }

    public Optional<AdaptivePolicy> activePolicy(String profileId, String goalType) {
        return storage.activePolicy(profileId, goalType);
    }

    public AdaptivePolicy policyOr(GoalState goal) {
        return storage.activePolicy(goal.profileId(), goal.goalType())
                .orElseGet(() -> defaultPolicy(goal.profileId(), goal.goalType()));
    }

    public List<OutcomeEvaluation> outcomes(String decisionId) {
        return storage.outcomes(decisionId);
    }

    public List<OutcomeEvaluation> outcomesForGoal(String profileId, String goalId) {
        return storage.outcomesForGoal(profileId, goalId, 20);
    }

    public Optional<OutcomeEvaluation> outcome(String id) {
        return storage.outcome(id);
    }

    public boolean isExpired(PersonalBaseline baseline, LocalDate at) {
        if (baseline == null || baseline.validUntil() == null || baseline.validUntil().isBlank()) return false;
        try {
            return LocalDate.parse(baseline.validUntil()).isBefore(at == null ? LocalDate.now() : at);
        } catch (RuntimeException ignored) {
            return true;
        }
    }

    public AdaptivePolicy defaultPolicy(String profileId, String goalType) {
        String type = goalType == null || goalType.isBlank() ? "STRENGTH"
                : goalType.trim().toUpperCase(Locale.ROOT);
        return new AdaptivePolicy("policy:" + type.toLowerCase(Locale.ROOT) + ":default",
                profileId, "3.3", type,
                List.of(ACTION_COLLECT, ACTION_WAIT, ACTION_REVIEW, ACTION_HOLD, ACTION_PROPOSE),
                "{\"maxWeightIncreasePct\":5,\"minEffectiveSessionsForChange\":2,"
                        + "\"maxConsecutiveMisses\":2,\"painFlags\":[\"pain\",\"injury\"]}",
                0.05, 7, "MODERATE", true, Instant.now().toString(), 28);
    }

    // ------------------------------------------------------------------
    // 基线生成 / 目标进度
    // ------------------------------------------------------------------

    public Optional<PersonalBaseline> generateBaseline(GoalState goal, TrainingPlan plan, LocalDate at) {
        return generateBaseline(goal, plan, List.of(), at);
    }

    /** 从统一数据集生成个人基线；观测不可用时不写伪造值。 */
    public Optional<PersonalBaseline> generateBaseline(GoalState goal, TrainingPlan plan,
                                                       List<PlannedWorkoutStore.ScheduledWorkout> schedule,
                                                       LocalDate at) {
        if (goal == null) return Optional.empty();
        LocalDate today = at == null ? LocalDate.now() : at;
        String metricId = metricIdOf(goal);
        AnalysisDataset dataset = analysis.dataset(plan)
                .window(today.minusWeeks(goal.horizonWeeks()), today);
        MetricObservation observation = analysis.observation(dataset, metricId, goal.targetScope(),
                schedule, today);
        if (observation == null || observation.value() == null
                || observation.completeness() == DataCompleteness.INSUFFICIENT) {
            return Optional.empty();
        }
        AdaptivePolicy policy = policyOr(goal);
        String createdAt = Instant.now().toString();
        PersonalBaseline baseline = new PersonalBaseline("baseline:" + UUID.randomUUID(),
                goal.profileId(), goal.targetScope(), metricId, observation.value(), observation.unit(),
                dataset.firstDate() == null ? null : dataset.firstDate().toString(),
                dataset.lastDate() == null ? null : dataset.lastDate().toString(),
                observation.sampleCount(), observation.effectiveSetCount(), "ANALYSIS_DATASET",
                observation.algorithmVersion(), observation.completeness().name(),
                observation.qualityFlags(), today.plusDays(BASELINE_VALID_DAYS).toString(),
                evidenceRefs(observation), createdAt, goal.id(), goal.revision(),
                dataset.datasetVersion());
        storage.saveBaseline(baseline);
        return Optional.of(baseline);
    }

    public GoalProgress progress(GoalState goal, TrainingPlan plan, LocalDate at) {
        return progress(goal, plan, List.of(), at);
    }

    /** 刷新目标进度/达成状态（不修改目标 revision，不生成决策）。 */
    public GoalProgress refreshGoalProgress(GoalState goal, TrainingPlan plan,
                                            List<PlannedWorkoutStore.ScheduledWorkout> schedule,
                                            LocalDate at) {
        GoalProgress progress = progress(goal, plan, schedule, at);
        updateAchievement(goal, progress.achievementState(), at == null ? LocalDate.now() : at);
        return progress;
    }

    public GoalProgress progress(GoalState goal, TrainingPlan plan,
                                 List<PlannedWorkoutStore.ScheduledWorkout> schedule, LocalDate at) {
        if (goal == null) {
            return new GoalProgress(null, "", "", null, null, "", "", "", ConfidenceLevel.LOW.name(),
                    false, GoalState.ACHIEVEMENT_NOT_APPLICABLE, null, "目标不存在", List.of());
        }
        LocalDate today = at == null ? LocalDate.now() : at;
        String metricId = metricIdOf(goal);
        boolean allowed = GoalMetricCatalog.allows(goal.goalType(), metricId);
        AnalysisDataset dataset = analysis.dataset(plan)
                .window(today.minusWeeks(goal.horizonWeeks()), today);
        MetricObservation observation = allowed
                ? analysis.observation(dataset, metricId, goal.targetScope(), schedule, today) : null;
        PersonalBaseline baseline = storage.latestBaselineForGoal(goal).orElse(null);
        Double current = observation == null ? null : observation.value();
        String achievement = achievementOf(goal, current,
                baseline == null ? null : baseline.value(), today);
        Double distance = distanceToTarget(goal, current);
        ConfidenceLevel confidence = confidenceOf(observation, baseline);
        List<String> limitations = new ArrayList<>();
        if (observation == null) {
            limitations.add("METRIC_UNAVAILABLE");
        } else {
            limitations.addAll(observation.qualityFlags());
        }
        if (baseline == null) limitations.add("NO_PERSONAL_BASELINE");
        return new GoalProgress(goal, metricId, observation == null ? "" : observation.unit(),
                current, baseline == null ? null : baseline.value(), baseline == null ? "" : baseline.id(),
                observation == null ? "" : observation.windowText(),
                dataset.datasetVersion(), confidence.name(), current != null,
                achievement, distance,
                observation == null ? "当前窗口没有可用的目标指标观测" : "当前值 " + current + " "
                        + observation.unit() + "（样本 " + observation.sampleCount() + "）",
                limitations);
    }

    // ------------------------------------------------------------------
    // 决策
    // ------------------------------------------------------------------

    public DecisionEvent evaluate(String goalId, TrainingPlan plan, LocalDate at) {
        return evaluate(goalId, plan, List.of(), at);
    }

    /** 评估一次目标并追加决策；绝不修改 plan。 */
    public DecisionEvent evaluate(String goalId, TrainingPlan plan,
                                  List<PlannedWorkoutStore.ScheduledWorkout> schedule, LocalDate at) {
        GoalState goal = storage.goal(goalId)
                .orElseThrow(() -> new IllegalArgumentException("目标不存在: " + goalId));
        LocalDate today = at == null ? LocalDate.now() : at;
        AdaptivePolicy policy = policyOr(goal);
        String metricId = metricIdOf(goal);
        String scope = goal.targetScope();
        AnalysisDataset dataset = analysis.dataset(plan)
                .window(today.minusWeeks(goal.horizonWeeks()), today);
        String action;
        List<String> reasons = new ArrayList<>();
        String suggestedDirection = "";
        String rationale;
        MetricObservation observation = null;
        PersonalBaseline baseline = null;
        ConfidenceLevel confidence = ConfidenceLevel.LOW;
        ProgressionLoadPlanner.Suggestion loadSuggestion = null;
        String achievement = goal.achievementState();
        String confidenceName = confidence.name();

        if (!goal.active()) {
            action = ACTION_REVIEW;
            reasons.add("GOAL_NOT_ACTIVE");
            rationale = "目标状态不是 ACTIVE，不生成处方建议。";
        } else if (!GoalMetricCatalog.allows(goal.goalType(), metricId)) {
            action = ACTION_REVIEW;
            reasons.add("TARGET_METRIC_INVALID");
            rationale = "目标指标 " + metricId + " 不属于 " + goal.goalType()
                    + " 的允许口径（力量目标不得用总训练量替代）。请改用 "
                    + GoalMetricCatalog.defaultMetric(goal.goalType()) + "。";
        } else {
            observation = analysis.observation(dataset, metricId, scope, schedule, today);
            baseline = storage.latestBaselineForGoal(goal).orElse(null);
            confidence = confidenceOf(observation, baseline);
            confidenceName = confidence.name();
            boolean exerciseScoped = metricScopeIsExercise(metricId, scope);
            SufficiencyAssessment sufficiency = exerciseScoped && !scope.isBlank()
                    ? ProfessionalSufficiency.forExercise(dataset, scope, AnalysisTask.EXERCISE_PROGRESS)
                    : ProfessionalSufficiency.assess(dataset, taskFor(goal.goalType()));
            Double current = observation == null ? null : observation.value();
            Double baselineValue = baseline == null ? null : baseline.value();
            achievement = achievementOf(goal, current, baselineValue, today);
            boolean achievedNow = GoalState.ACHIEVEMENT_ACHIEVED.equals(achievement);

            if (!sufficiency.sufficient()) {
                action = ACTION_COLLECT;
                reasons.add(sufficiency.reasonCode());
                if (observation == null || current == null
                        || observation.completeness() == DataCompleteness.INSUFFICIENT) {
                    reasons.add("METRIC_UNAVAILABLE");
                }
                rationale = "样本/覆盖不足（" + sufficiency.basis() + "），不输出确定结论。";
            } else if (observation == null || current == null
                    || observation.completeness() == DataCompleteness.INSUFFICIENT) {
                action = ACTION_COLLECT;
                reasons.add("METRIC_UNAVAILABLE");
                rationale = "目标指标 " + metricId + " 在当前窗口没有可用观测，先收集数据。";
            } else if (achievedNow) {
                action = ACTION_HOLD;
                reasons.add("GOAL_ACHIEVED");
                rationale = "目标已达成，保持当前处方；不自动增负荷。";
                updateAchievement(goal, achievement, today);
            } else if (baseline == null) {
                action = ACTION_REVIEW;
                reasons.add("NO_PERSONAL_BASELINE");
                rationale = "没有可比的个人基线，先建立基线再决定是否调整。";
            } else if (baseline.value() == null || isExpired(baseline, today)) {
                action = ACTION_REVIEW;
                reasons.add(isExpired(baseline, today) ? "BASELINE_EXPIRED" : "BASELINE_UNAVAILABLE");
                rationale = "个人基线缺失或过期，需要复查后再决策。";
            } else if (storage.awaitingProposalCount(goal.id()) > 0) {
                action = ACTION_WAIT;
                reasons.add("PROPOSAL_PENDING");
                rationale = "已有提案等待用户确认，不重复生成。";
            } else if (cooldownActive(goal, policy, today)) {
                action = ACTION_WAIT;
                reasons.add("COOLDOWN_ACTIVE");
                rationale = "距离上次已应用的调整不足 " + policy.minCooldownDays() + " 天冷却期。";
            } else {
                PriorOutcomeGate priorGate = priorOutcomeGate(goal, policy);
                if (priorGate.blocked()) {
                    action = ACTION_REVIEW;
                    reasons.addAll(priorGate.reasonCodes());
                    rationale = priorGate.rationale();
                } else if (goal.maintain()) {
                    Double low = goal.bandLow();
                    Double high = goal.bandHigh();
                    if (low == null || high == null) {
                        action = ACTION_REVIEW;
                        reasons.add("NO_MAINTAIN_BAND");
                        rationale = "维持目标缺少目标范围/目标值，无法判断是否维持。";
                    } else if (current >= low && current <= high) {
                        action = ACTION_HOLD;
                        reasons.add("WITHIN_MAINTAIN_BAND");
                        rationale = "当前值在维持带 [" + low + ", " + high + "] 内，保持当前处方。";
                    } else {
                        action = ACTION_REVIEW;
                        reasons.add(current > high ? "ABOVE_MAINTAIN_BAND" : "BELOW_MAINTAIN_BAND");
                        rationale = "当前值超出维持带 [" + low + ", " + high
                                + "]，需要人工复查偏移原因；不得按 UP 目标处理。";
                    }
                } else {
                    double minChange = goal.minChange(baseline.value());
                    double delta = GoalState.DIRECTION_DOWN.equals(goal.targetDirection())
                            ? baseline.value() - current : current - baseline.value();
                    if (delta >= minChange) {
                        action = ACTION_HOLD;
                        reasons.add("TREND_TOWARD_GOAL");
                        rationale = "目标方向进展 " + round(delta) + "（最小有意义变化 "
                                + round(minChange) + "），保持当前处方。";
                    } else if (delta > 0) {
                        action = ACTION_HOLD;
                        reasons.add("BELOW_MIN_MEANINGFUL_CHANGE");
                        rationale = "有轻微进展但低于最小有意义变化 " + round(minChange)
                                + "，先保持并继续观察。";
                    } else if (delta > -minChange) {
                        MutationGate gate = mutationGate(goal, policy, dataset, confidence);
                        if (gate.allowed()) {
                            loadSuggestion = loadPlanner.plan(plan, schedule, goal, today);
                            if (!loadSuggestion.actionable()) {
                                action = ProgressionLoadPlanner.STATUS_INSUFFICIENT.equals(
                                        loadSuggestion.status()) ? ACTION_COLLECT : ACTION_REVIEW;
                                reasons.add("LOAD_PLAN_" + loadSuggestion.status());
                                reasons.addAll(loadSuggestion.reasonCodes());
                                rationale = "引擎未给出可执行加重建议：" + loadSuggestion.detail()
                                        + "（" + loadSuggestion.status() + "）。";
                            } else {
                                double changeRatio = loadSuggestion.fromWeightKg() <= 0 ? 0
                                        : (loadSuggestion.suggestedToWeightKg()
                                        - loadSuggestion.fromWeightKg()) / loadSuggestion.fromWeightKg();
                                if (policy.maxChangePerCycle() > 0
                                        && changeRatio > policy.maxChangePerCycle() + 1e-9) {
                                    action = ACTION_REVIEW;
                                    reasons.add("CHANGE_ABOVE_POLICY_LIMIT");
                                    rationale = "引擎建议变化 " + round(changeRatio * 100)
                                            + "% 超过策略上限 " + round(policy.maxChangePerCycle() * 100)
                                            + "%，降级人工复查。";
                                } else {
                                    action = ACTION_PROPOSE;
                                    reasons.add("STAGNATION_JUSTIFIES_CHANGE");
                                    reasons.add("PROGRESSION_ENGINE_ACTIONABLE");
                                    suggestedDirection = GoalState.DIRECTION_UP;
                                    rationale = "目标方向停滞（变化 " + round(delta) + "，最小有意义变化 "
                                            + round(minChange) + "）；"
                                            + loadSuggestion.detail()
                                            + "。引擎决策 " + loadSuggestion.engineDecision()
                                            + "，在策略上限与置信要求内生成调整提案。";
                                }
                            }
                        } else {
                            action = gate.downgradeAction();
                            reasons.addAll(gate.reasonCodes());
                            rationale = gate.rationale();
                        }
                    } else {
                        action = ACTION_REVIEW;
                        reasons.add("TREND_AWAY_FROM_GOAL");
                        rationale = "趋势背离目标（变化 " + round(delta) + "），需要人工复查，"
                                + "不自动加重或减重。";
                    }
                }
            }
            if (!policy.allows(action)) {
                action = ACTION_REVIEW;
                reasons.add("ACTION_NOT_ALLOWED_BY_POLICY");
                rationale = rationale + " 策略不允许动作 " + action + "，降级为复查。";
            }
        }

        DecisionBasis basis = new DecisionBasis(metricId,
                observation == null ? null : observation.value(),
                observation == null ? GoalMetricCatalog.unitOf(metricId) : observation.unit(),
                observation == null ? "" : observation.windowText(),
                baseline == null ? null : baseline.value(),
                dataset.datasetVersion(), confidenceName, rationale,
                observation == null ? List.of() : evidenceRefs(observation),
                goal.revision(), policy.policyParamsJson(), suggestedDirection, scope);
        String suggestionJson = null;
        if (loadSuggestion != null) {
            suggestionJson = JsonText.object()
                    .string("planName", loadSuggestion.planName())
                    .string("workoutUuid", loadSuggestion.workoutUuid())
                    .number("expectedRevision", loadSuggestion.expectedRevision())
                    .string("workoutDate", loadSuggestion.workoutDate() == null
                            ? null : loadSuggestion.workoutDate().toString())
                    .string("exerciseName", loadSuggestion.exerciseName())
                    .number("fromWeightKg", loadSuggestion.fromWeightKg())
                    .number("suggestedToWeightKg", loadSuggestion.suggestedToWeightKg())
                    .number("allowedMinWeightKg", loadSuggestion.allowedMinWeightKg())
                    .number("allowedMaxWeightKg", loadSuggestion.allowedMaxWeightKg())
                    .number("loadStepKg", loadSuggestion.loadStepKg())
                    .string("engineDecision", loadSuggestion.engineDecision())
                    .string("engineVersion", loadSuggestion.engineVersion())
                    .string("confidence", loadSuggestion.confidence())
                    .strings("reasonCodes", loadSuggestion.reasonCodes())
                    .strings("evidenceRefs", loadSuggestion.evidenceRefs())
                    .string("status", loadSuggestion.status())
                    .string("detail", loadSuggestion.detail())
                    .build();
        }
        String proposed = JsonText.object()
                .string("action", action)
                .string("metricId", metricId)
                .string("scope", scope)
                .string("planName", plan == null ? "" : plan.getName())
                .number("currentValue", observation == null ? null : observation.value())
                .string("unit", basis.metricUnit())
                .number("targetValue", goal.targetValue())
                .number("rangeLow", goal.bandLow())
                .number("rangeHigh", goal.bandHigh())
                .number("minMeaningfulChange", goal.minMeaningfulChange())
                .number("baselineValue", basis.baselineValue())
                .string("window", basis.metricWindow())
                .string("datasetVersion", dataset.datasetVersion())
                .string("policyVersion", policy.version())
                .string("confidence", confidenceName)
                .string("suggestedDirection", suggestedDirection)
                .string("achievementState", achievement)
                .field("loadSuggestion", suggestionJson == null ? "null" : suggestionJson)
                .build();
        DecisionEvent event = new DecisionEvent(UUID.randomUUID().toString(), goal.profileId(),
                goal.id(), baseline == null ? "" : baseline.id(),
                observation == null ? List.of() : observation.qualityFlags(),
                action, proposed, reasons, policy.version(), ALGORITHM_VERSION, "SYSTEM",
                null, goal.revision(), Instant.now().toString(), basis);
        storage.appendDecision(event);
        if (ACTION_PROPOSE.equals(action)) {
            saveOutcomePlan(event, goal, policy, observation, baseline, dataset, today);
        }
        if (!achievement.equals(goal.achievementState())) {
            updateAchievement(goal, achievement, today);
        }
        return event;
    }

    /** 用户确认决策（不写计划）；计划仍由 ProposalService 执行。 */
    public DecisionEvent confirm(String decisionId, String actor) {
        DecisionEvent original = storage.decision(decisionId)
                .orElseThrow(() -> new IllegalArgumentException("决策不存在: " + decisionId));
        DecisionEvent confirmed = new DecisionEvent(UUID.randomUUID().toString(), original.profileId(),
                original.goalId(), original.baselineId(), List.of(), ACTION_CONFIRM,
                "{\"confirmedDecisionId\":\"" + original.id() + "\"}", List.of("USER_CONFIRMED"),
                original.policyVersion(), original.algorithmVersion(),
                actor == null || actor.isBlank() ? "USER" : actor,
                original.beforeRevision(), original.afterRevision(), Instant.now().toString(),
                original.basis());
        storage.appendDecision(confirmed);
        return confirmed;
    }

    /** 用户拒绝决策：进入历史，不生成结果评价。 */
    public DecisionEvent reject(String decisionId, String actor, String reason) {
        DecisionEvent original = storage.decision(decisionId)
                .orElseThrow(() -> new IllegalArgumentException("决策不存在: " + decisionId));
        DecisionEvent rejected = new DecisionEvent(UUID.randomUUID().toString(), original.profileId(),
                original.goalId(), original.baselineId(), List.of(), ACTION_REJECT,
                "{\"rejectedDecisionId\":\"" + original.id() + "\"}",
                List.of(reason == null || reason.isBlank() ? "USER_REJECTED" : reason),
                original.policyVersion(), original.algorithmVersion(),
                actor == null || actor.isBlank() ? "USER" : actor,
                original.beforeRevision(), original.afterRevision(), Instant.now().toString(),
                original.basis());
        storage.appendDecision(rejected);
        return rejected;
    }

    // ------------------------------------------------------------------
    // 提案（计划修改仍由 ProposalService 执行）
    // ------------------------------------------------------------------

    /**
     * 为决策创建提案：当前重量与 revision 由日程实际值读取，不由用户手输。
     */
    public String createProposal(String decisionId, ProposalService proposals, String workoutUuid,
                                 String exerciseName, double toWeightKg) {
        DecisionEvent decision = requireIntervention(decisionId);
        GoalState goal = storage.goal(decision.goalId())
                .orElseThrow(() -> new IllegalArgumentException("决策关联目标不存在: " + decision.goalId()));
        ProposalService service = proposals == null ? new ProposalService() : proposals;
        ProposalService.WorkoutChoice workout = service.workout(workoutUuid)
                .orElseThrow(() -> new IllegalArgumentException("日程不存在: " + workoutUuid));
        ProposalService.ExerciseChoice exercise = workout.exercises().stream()
                .filter(item -> exerciseName != null && exerciseName.equals(item.exerciseName()))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("日程中没有该动作: " + exerciseName));
        Map<String, Object> suggestion = loadSuggestion(decision);
        if (suggestion == null || !"ACTIONABLE".equals(SimpleJson.string(suggestion, "status"))) {
            throw new IllegalArgumentException(
                    "[DECISION_LOAD_SUGGESTION_MISSING] 决策没有可执行的专业负荷建议，不能生成提案");
        }
        String targetScope = goal.targetScope() == null ? "" : goal.targetScope().trim();
        String suggestedExercise = SimpleJson.string(suggestion, "exerciseName");
        if (targetScope.isBlank() || !targetScope.equalsIgnoreCase(exerciseName)) {
            throw new IllegalArgumentException(
                    "[TARGET_SCOPE_MISMATCH] 提案动作必须等于目标动作：目标=" + targetScope
                            + "，提案=" + exerciseName);
        }
        if (suggestedExercise == null || !suggestedExercise.equalsIgnoreCase(exerciseName)) {
            throw new IllegalArgumentException(
                    "[LOAD_SUGGESTION_EXERCISE_MISMATCH] 提案动作与决策负荷建议不一致");
        }
        String suggestedWorkout = SimpleJson.string(suggestion, "workoutUuid");
        if (suggestedWorkout == null || !suggestedWorkout.equals(workoutUuid)) {
            throw new IllegalArgumentException(
                    "[LOAD_SUGGESTION_SCHEDULE_MISMATCH] 提案日程与决策负荷建议不一致");
        }
        String suggestedPlan = SimpleJson.string(suggestion, "planName");
        if (suggestedPlan != null && !suggestedPlan.isBlank()
                && !suggestedPlan.equals(workout.planName())) {
            throw new IllegalArgumentException(
                    "[LOAD_SUGGESTION_PLAN_MISMATCH] 日程不属于决策计划：" + workout.planName());
        }
        double suggestedRevision = SimpleJson.number(suggestion, "expectedRevision", -1);
        if (suggestedRevision >= 0 && (long) suggestedRevision != workout.revision()) {
            throw new IllegalArgumentException(
                    "[LOAD_SUGGESTION_STALE] 日程 revision 已变化，请重新评估决策");
        }
        double from = SimpleJson.number(suggestion, "fromWeightKg", Double.NaN);
        double min = SimpleJson.number(suggestion, "allowedMinWeightKg", Double.NaN);
        double max = SimpleJson.number(suggestion, "allowedMaxWeightKg", Double.NaN);
        if (!Double.isFinite(from) || !Double.isFinite(min) || !Double.isFinite(max)
                || min > max) {
            throw new IllegalArgumentException("[LOAD_SUGGESTION_INVALID] 决策允许范围无效");
        }
        if (Math.abs(exercise.currentWeightKg() - from) > 1e-6) {
            throw new IllegalArgumentException(
                    "[LOAD_SUGGESTION_STALE] 日程当前重量已变化，请重新评估决策");
        }
        // 允许范围由 ProposalSafetyValidator 在策略/方向校验之后统一执行，
        // 避免在安全校验之前用另一套错误码遮蔽策略上限/归属错误。
        if (storage.awaitingProposalCount(goal.id()) > 0) {
            throw new IllegalStateException("该目标已有待确认提案，先确认或拒绝");
        }
        ProposalService.ScheduleAdjustment adjustment = new ProposalService.ScheduleAdjustment(
                workoutUuid, exerciseName, exercise.currentWeightKg(), toWeightKg,
                workout.revision(), decision.id());
        ProposalService.ProposalBasis basis = new ProposalService.ProposalBasis(decision.id(),
                goal.id(), goal.revision(), decision.basis().evidenceRefs(),
                decision.policyVersion(), decision.basis().rationale(),
                "ADAPTIVE_DECISION", null);
        String proposalId = service.createScheduleWeightAdjustment(adjustment, basis);
        String proposed = JsonText.object()
                .string("proposalId", proposalId)
                .string("workoutUuid", workoutUuid)
                .string("exerciseName", exerciseName)
                .number("fromWeightKg", exercise.currentWeightKg())
                .number("toWeightKg", toWeightKg)
                .number("expectedRevision", workout.revision())
                .string("origin", "ADAPTIVE_DECISION")
                .build();
        storage.appendDecision(new DecisionEvent(UUID.randomUUID().toString(), decision.profileId(),
                decision.goalId(), decision.baselineId(), List.of(), ACTION_PROPOSE,
                proposed, List.of("PROPOSAL_CREATED"), decision.policyVersion(),
                decision.algorithmVersion(), "SYSTEM", decision.beforeRevision(),
                (int) workout.revision(), Instant.now().toString(), decision.basis()));
        return proposalId;
    }

    /** 用户确认提案：按 ProposalService 实际结果写审计；只有 APPLIED 才记录成功。 */
    public ProposalService.ApplyOutcome acceptProposal(String decisionId, ProposalService proposals,
                                                       String proposalId, String actor) {
        DecisionEvent decision = storage.decision(decisionId)
                .orElseThrow(() -> new IllegalArgumentException("决策不存在: " + decisionId));
        ProposalService service = proposals == null ? new ProposalService() : proposals;
        requireProposalBelongsToDecision(service, decisionId, proposalId);
        ProposalService.ApplyOutcome result = service.apply(proposalId);
        String outcomeAction = switch (result.status()) {
            case APPLIED, ALREADY_APPLIED -> ACTION_CONFIRM;
            case CONFLICT -> ACTION_APPLY_CONFLICT;
            default -> ACTION_APPLY_FAILED;
        };
        if (ACTION_CONFIRM.equals(outcomeAction) && isProposalAlreadyConfirmed(decision, proposalId)
                && result.status() == ProposalService.ApplyStatus.ALREADY_APPLIED) {
            return result;
        }
        List<String> reasons = new ArrayList<>();
        reasons.add(switch (result.status()) {
            case APPLIED -> "PROPOSAL_ACCEPTED";
            case ALREADY_APPLIED -> "PROPOSAL_ALREADY_APPLIED";
            case CONFLICT -> "PROPOSAL_CONFLICT";
            case NOT_FOUND -> "PROPOSAL_NOT_FOUND";
            case REJECTED -> "PROPOSAL_REJECTED";
            case FAILED -> "PROPOSAL_APPLY_FAILED";
        });
        String proposed = JsonText.object()
                .string("proposalId", proposalId)
                .string("applyStatus", result.status().name())
                .string("message", result.message())
                .number("newRevision", result.newRevision() == null ? null
                        : result.newRevision().doubleValue())
                .build();
        storage.appendDecision(new DecisionEvent(UUID.randomUUID().toString(), decision.profileId(),
                decision.goalId(), decision.baselineId(), List.of(), outcomeAction,
                proposed, reasons, decision.policyVersion(), decision.algorithmVersion(),
                actor == null || actor.isBlank() ? "USER" : actor,
                decision.beforeRevision(),
                result.newRevision() == null ? decision.afterRevision() : result.newRevision().intValue(),
                Instant.now().toString(), decision.basis()));
        if (outcomeAction.equals(ACTION_CONFIRM)) {
            // A4/A5：处方快照已在 ProposalService.apply 的同一事务内固化。
            updatePendingOutcomeExecution(decision.id(), OutcomePlan.EXECUTION_APPLIED);
        } else if (outcomeAction.equals(ACTION_APPLY_FAILED)) {
            updatePendingOutcomeExecution(decision.id(), OutcomePlan.EXECUTION_CONFLICT);
        }
        return result;
    }

    /** 用户拒绝提案：只改提案状态，不写训练计划。 */
    public void rejectProposal(String decisionId, ProposalService proposals, String proposalId,
                               String reason) {
        DecisionEvent decision = storage.decision(decisionId)
                .orElseThrow(() -> new IllegalArgumentException("决策不存在: " + decisionId));
        ProposalService service = proposals == null ? new ProposalService() : proposals;
        requireProposalBelongsToDecision(service, decisionId, proposalId);
        service.reject(proposalId);
        storage.appendDecision(new DecisionEvent(UUID.randomUUID().toString(), decision.profileId(),
                decision.goalId(), decision.baselineId(), List.of(), ACTION_REJECT,
                "{\"proposalId\":\"" + proposalId + "\",\"applyStatus\":\"REJECTED\"}",
                List.of(reason == null || reason.isBlank() ? "USER_REJECTED_PROPOSAL" : reason),
                decision.policyVersion(), decision.algorithmVersion(), "USER",
                decision.beforeRevision(), decision.afterRevision(), Instant.now().toString(),
                decision.basis()));
        updatePendingOutcomeExecution(decision.id(), OutcomePlan.EXECUTION_REJECTED);
    }

    /**
     * 生成反向调整提案：业务数据不变，等待用户确认；不再用“回滚日志”冒充已回滚。
     */
    public String createReversal(ProposalService proposals, String decisionId) {
        DecisionEvent decision = storage.decision(decisionId)
                .orElseThrow(() -> new IllegalArgumentException("决策不存在: " + decisionId));
        ProposalService service = proposals == null ? new ProposalService() : proposals;
        String proposalId = latestProposalId(decision.id());
        if (proposalId == null) {
            throw new IllegalArgumentException("该决策没有可反向的提案");
        }
        ProposalService.ProposalView original = service.view(proposalId)
                .orElseThrow(() -> new IllegalArgumentException("原提案不存在: " + proposalId));
        if (!"APPLIED".equals(original.state())) {
            throw new IllegalArgumentException("只有已应用的提案才能生成反向提案");
        }
        ProposalService.ScheduleAdjustment payload = original.payload();
        if (payload == null) {
            throw new IllegalArgumentException("原提案内容无法解析");
        }
        ProposalService.WorkoutChoice workout = service.workout(payload.workoutUuid())
                .orElseThrow(() -> new IllegalArgumentException("日程不存在: " + payload.workoutUuid()));
        ProposalService.ExerciseChoice exercise = workout.exercises().stream()
                .filter(item -> payload.exerciseName().equals(item.exerciseName()))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("日程中没有该动作: " + payload.exerciseName()));
        GoalState goal = storage.goal(decision.goalId()).orElse(null);
        ProposalService.ProposalBasis basis = new ProposalService.ProposalBasis(decision.id(),
                goal == null ? decision.goalId() : goal.id(),
                goal == null ? decision.basis().goalRevision() : goal.revision(),
                decision.basis().evidenceRefs(), decision.policyVersion(),
                "反向调整到原提案应用前的重量：" + payload.fromWeightKg() + " kg",
                "REVERSAL", proposalId);
        String reversalId = service.createReversal(original, workout.revision(), basis);
        storage.appendDecision(new DecisionEvent(UUID.randomUUID().toString(), decision.profileId(),
                decision.goalId(), decision.baselineId(), List.of(), ACTION_REVERSAL_PROPOSED,
                "{\"proposalId\":\"" + reversalId + "\",\"parentProposalId\":\"" + proposalId + "\"}",
                List.of("REVERSAL_PROPOSAL_CREATED"), decision.policyVersion(),
                decision.algorithmVersion(), "USER", decision.beforeRevision(),
                decision.afterRevision(), Instant.now().toString(), decision.basis()));
        return reversalId;
    }

    // ------------------------------------------------------------------
    // 结果评价
    // ------------------------------------------------------------------

    /** 评估到期结果：只看决策当时的窗口/目标快照；未执行/数据不足/混杂因素不得标 MET。 */
    public List<OutcomeEvaluation> evaluateDueOutcomes(String profileId, TrainingPlan plan, LocalDate at) {
        return evaluateDueOutcomes(profileId, plan, List.of(), at);
    }

    public List<OutcomeEvaluation> evaluateDueOutcomes(String profileId, TrainingPlan plan,
                                                       List<PlannedWorkoutStore.ScheduledWorkout> schedule,
                                                       LocalDate at) {
        LocalDate today = at == null ? LocalDate.now() : at;
        List<OutcomeEvaluation> done = new ArrayList<>();
        for (OutcomeEvaluation pending : storage.pendingOutcomes(profileId)) {
            if (pending.plan().observedWindowEnd() == null) {
                continue;
            }
            LocalDate end;
            try {
                end = LocalDate.parse(pending.plan().observedWindowEnd());
            } catch (RuntimeException ignored) {
                continue;
            }
            if (end.isAfter(today)) {
                continue;
            }
            OutcomeEvaluation evaluated = evaluateOutcome(pending, plan, schedule, today);
            storage.saveOutcome(evaluated);
            done.add(evaluated);
        }
        return done;
    }

    private OutcomeEvaluation evaluateOutcome(OutcomeEvaluation pending, TrainingPlan plan,
                                              List<PlannedWorkoutStore.ScheduledWorkout> schedule,
                                              LocalDate today) {
        OutcomePlan snapshot = pending.plan();
        LocalDate start = parseDate(snapshot.observedWindowStart());
        LocalDate end = parseDate(snapshot.observedWindowEnd());
        if (start == null || end == null) {
            OutcomePlan failed = snapshot.withExecution(OutcomePlan.EXECUTION_NOT_EXECUTED);
            return pending.withResult(OutcomeEvaluation.INSUFFICIENT, null, null,
                    DataCompleteness.INSUFFICIENT.name(), "缺少观察窗口快照，无法评价。",
                    append(pending.limitations(), "MISSING_WINDOW"), failed);
        }
        GoalState goal = snapshot.expectedScope().isBlank()
                ? storage.goal(pending.goalId()).orElse(null) : null;
        boolean legacyScopeFallback = snapshot.expectedScope().isBlank();
        OutcomePlan effective = legacyScopeFallback
                ? snapshot.withExpectedScope(goal == null ? "" : goal.targetScope()) : snapshot;
        AnalysisDataset fullDataset = plan == null ? null : analysis.dataset(plan);
        AnalysisDataset dataset = fullDataset == null ? null : fullDataset.window(start, end);
        ProposalExecutionTarget.Target target = ProposalExecutionTarget.resolve(pending.decisionId());
        OutcomeEvaluator.Execution execution = OutcomeEvaluator.execution(
                latestProposalState(pending.decisionId()), fullDataset, effective, target);
        OutcomePlan withExecution = effective.withExecution(execution.state())
                .withAppliedAt(target == null || target.appliedAt() == null
                        ? effective.appliedAt() : target.appliedAt().toString());
        // B3：原窗口到期时，没有执行证据但仍在执行宽限内，不能提前终结。
        if (OutcomePlan.EXECUTION_PLANNED_ONLY.equals(execution.state())
                || OutcomePlan.EXECUTION_NOT_EXECUTED.equals(execution.state())) {
            LocalDate deadline = parseDate(effective.executionDeadline());
            if (deadline == null) deadline = end.plusDays(EXECUTION_GRACE_DAYS);
            LocalDate lifecycleDate = target == null ? null
                    : (target.currentScheduledDate() != null
                    ? target.currentScheduledDate() : target.scheduledDate());
            if (lifecycleDate != null) {
                LocalDate scheduledDeadline = lifecycleDate.plusDays(EXECUTION_GRACE_DAYS);
                if (scheduledDeadline.isAfter(deadline)) deadline = scheduledDeadline;
                if (lifecycleDate.isAfter(today)) {
                    deadline = lifecycleDate.plusDays(EXECUTION_GRACE_DAYS);
                }
            }
            if (today.isBefore(deadline)) {
                // 原窗口已到期但仍在执行宽限/日程推迟内：统一为 POSTPONED（等待），
                // 不是 NOT_EXECUTED 终态；到截止日才终结。
                String waitingState = OutcomePlan.EXECUTION_POSTPONED;
                OutcomePlan waitingPlan = withExecution.withExecution(waitingState)
                        .withExecutionDeadline(deadline.toString());
                return pending.withResult(OutcomeEvaluation.WAITING, null, null,
                        DataCompleteness.INSUFFICIENT.name(),
                        "执行可能仍在等待（截止 " + deadline + "），不提前终结干预；"
                                + execution.detail(),
                        append(append(pending.limitations(), "EXECUTION_POSSIBLE"),
                                "WAITING_FOR_EXECUTION"), waitingPlan);
            }
        }
        // C1：第一次真实执行后，从真实执行时间重建干预观察窗口。
        if (execution.executedDate() != null && !execution.executedAt().isBlank()
                && effective.executedAt().isBlank()
                && (OutcomePlan.EXECUTION_EXECUTED.equals(execution.state())
                || OutcomePlan.EXECUTION_DELAYED.equals(execution.state())
                || OutcomePlan.EXECUTION_PARTIALLY_EXECUTED.equals(execution.state()))) {
            long windowDays = java.time.temporal.ChronoUnit.DAYS.between(start, end);
            if (windowDays <= 0) windowDays = AdaptivePolicy.DEFAULT_EVALUATION_WINDOW_DAYS;
            LocalDate newStart = execution.executedDate();
            LocalDate newEnd = newStart.plusDays(windowDays);
            String executedIso = execution.executedAt();
            OutcomePlan rescheduled = withExecution.fromFirstExecution(executedIso,
                    newStart.toString(), newEnd.toString());
            if (newEnd.isAfter(today)) {
                return pending.withResult(OutcomeEvaluation.WAITING, null, null,
                        DataCompleteness.INSUFFICIENT.name(),
                        "已找到首次真实执行（" + newStart + "），干预观察窗口重建到 "
                                + newEnd + "，窗口结束前不评价效果。",
                        append(pending.limitations(), "WAITING_AFTER_FIRST_EXECUTION"),
                        rescheduled);
            }
            withExecution = rescheduled;
            if (fullDataset != null) {
                dataset = fullDataset.window(newStart, newEnd);
            }
        }
        MetricObservation metric = dataset == null ? null : analysis.observation(dataset,
                pending.expectedMetric(), effective.expectedScope(), schedule, today);
        OutcomeEvaluator.Observation observation = metric == null
                ? new OutcomeEvaluator.Observation(null,
                        GoalMetricCatalog.unitOf(pending.expectedMetric()), 0,
                        DataCompleteness.INSUFFICIENT.name(),
                        dataset == null ? "" : dataset.datasetVersion(), List.of())
                : new OutcomeEvaluator.Observation(metric.value(), metric.unit(),
                        metric.sampleCount(), metric.completeness().name(),
                        dataset.datasetVersion(), evidenceRefs(metric));
        OutcomeEvaluator.Result result = OutcomeEvaluator.evaluate(withExecution,
                pending.expectedMetric(), pending.expectedDirection(), observation, execution,
                pending.confounders(), today);
        List<String> limitations = new ArrayList<>(pending.limitations());
        if (legacyScopeFallback && !limitations.contains("LEGACY_SCOPE_FALLBACK")) {
            limitations.add("LEGACY_SCOPE_FALLBACK");
        }
        for (String limitation : result.limitations()) {
            if (!limitations.contains(limitation)) limitations.add(limitation);
        }
        OutcomePlan evaluatedPlan = withExecution.evaluated(
                dataset == null ? "" : dataset.datasetVersion(), result.observedAt(), result.evidenceRefs());
        return pending.withResult(result.status(), result.observedValue(), result.observedAt(),
                result.completeness(), result.conclusion(), limitations, evaluatedPlan)
                .withMetrics(result.interventionDelta(), result.goalAchievement());
    }

    /** 手动记录一次结果：与自动到期共用同一 OutcomeEvaluator，不再走另一套简化判定。 */
    public OutcomeEvaluation recordOutcome(String decisionId, Double observedValue, String observedAt,
                                           List<String> confounders) {
        return recordOutcome(decisionId, observedValue, observedAt, confounders,
                "MANUAL", 1, observedValue == null
                        ? DataCompleteness.INSUFFICIENT.name() : DataCompleteness.PARTIAL.name());
    }

    public OutcomeEvaluation recordOutcome(String decisionId, Double observedValue, String observedAt,
                                           List<String> confounders, String source,
                                           int sampleCount, String completeness) {
        return recordOutcomeAt(decisionId, observedValue, observedAt, null, confounders,
                source, sampleCount, completeness);
    }

    /** 手动观测显式来源/样本口径；样本数绝不复用有效训练组数。 */
    public OutcomeEvaluation recordOutcomeAt(String decisionId, Double observedValue,
                                              String observedAt, LocalDate evaluatedOverride,
                                              List<String> confounders, String source,
                                              int sampleCount, String completeness) {
        DecisionEvent decision = storage.decision(decisionId)
                .orElseThrow(() -> new IllegalArgumentException("决策不存在: " + decisionId));
        if (!decision.isIntervention()) {
            throw new IllegalArgumentException("只有干预决策（PROPOSE_CHANGE）才产生结果评价；"
                    + decision.action() + " 不伪造干预效果");
        }
        OutcomeEvaluation existing = storage.outcomes(decisionId).stream().findFirst().orElse(null);
        OutcomePlan plan = existing == null ? planFromDecision(decision) : existing.plan();
        TrainingPlan trainingPlan = planForDecision(decision);
        LocalDate start = parseDate(plan.observedWindowStart());
        LocalDate end = parseDate(plan.observedWindowEnd());
        AnalysisDataset fullDataset = trainingPlan == null ? null : analysis.dataset(trainingPlan);
        AnalysisDataset dataset = fullDataset == null || start == null || end == null
                ? null : fullDataset.window(start, end);
        ProposalExecutionTarget.Target target = ProposalExecutionTarget.resolve(decision.id());
        OutcomeEvaluator.Execution execution = OutcomeEvaluator.execution(
                latestProposalState(decision.id()), fullDataset, plan, target);
        LocalDate manualAt = evaluatedOverride != null ? evaluatedOverride : parseDate(observedAt);
        if (manualAt == null) manualAt = LocalDate.now();
        validateManualObservation(observedAt, observedValue, source, sampleCount, completeness,
                decision, target);
        if (execution.executedDate() != null && !execution.executedAt().isBlank()
                && plan.executedAt().isBlank()
                && (OutcomePlan.EXECUTION_EXECUTED.equals(execution.state())
                || OutcomePlan.EXECUTION_DELAYED.equals(execution.state())
                || OutcomePlan.EXECUTION_PARTIALLY_EXECUTED.equals(execution.state()))) {
            long windowDays = start == null || end == null ? 28
                    : java.time.temporal.ChronoUnit.DAYS.between(start, end);
            if (windowDays <= 0) windowDays = AdaptivePolicy.DEFAULT_EVALUATION_WINDOW_DAYS;
            LocalDate newEnd = execution.executedDate().plusDays(windowDays);
            plan = plan.fromFirstExecution(execution.executedAt(),
                    execution.executedDate().toString(), newEnd.toString());
            if (newEnd.isAfter(manualAt)) {
                OutcomeEvaluation waiting = new OutcomeEvaluation(
                        existing == null ? "outcome:" + UUID.randomUUID() : existing.id(),
                        decision.profileId(), decision.id(), decision.goalId(),
                        decision.basis().metricId(), decision.basis().suggestedDirection(),
                        plan.expectedTargetValue(), plan.observedWindowStart(),
                        plan.observedWindowEnd(), null, null, OutcomeEvaluation.WAITING,
                        confounders == null ? List.of() : confounders,
                        DataCompleteness.INSUFFICIENT.name(),
                        "已找到首次真实执行（" + execution.executedDate()
                                + "），观察窗口重建到 " + newEnd + "，窗口结束前不评价效果。",
                        append(List.of(), "WAITING_AFTER_FIRST_EXECUTION"), Instant.now().toString(),
                        plan.withExecution(execution.state()), null, "UNKNOWN", "MANUAL");
                storage.saveOutcome(waiting);
                return waiting;
            }
        }
        // C3：手动观测的样本数由调用方声明，绝不复用“有效训练组数”当指标样本数。
        int sampleCountSafe = Math.max(0, sampleCount);
        String completenessSafe = observedValue == null
                ? DataCompleteness.INSUFFICIENT.name()
                : (completeness == null || completeness.isBlank()
                ? DataCompleteness.PARTIAL.name() : completeness);
        OutcomeEvaluator.Observation observation = new OutcomeEvaluator.Observation(
                observedValue, GoalMetricCatalog.unitOf(decision.basis().metricId()), sampleCountSafe,
                completenessSafe, dataset == null ? "" : dataset.datasetVersion(),
                execution.evidenceRefs(), source == null ? "MANUAL" : source, observedAt);
        LocalDate evaluatedAt = manualAt;
        OutcomeEvaluator.Result result = OutcomeEvaluator.evaluate(plan,
                decision.basis().metricId(), decision.basis().suggestedDirection(), observation,
                execution, confounders, evaluatedAt);
        List<String> limitations = new ArrayList<>();
        for (String limitation : result.limitations()) {
            if (!limitations.contains(limitation)) limitations.add(limitation);
        }
        OutcomePlan evaluatedPlan = plan.withExecution(execution.state())
                .withAppliedAt(target == null || target.appliedAt() == null
                        ? plan.appliedAt() : target.appliedAt().toString())
                .evaluated(dataset == null ? "" : dataset.datasetVersion(), result.observedAt(),
                        result.evidenceRefs());
        String id = existing == null ? "outcome:" + UUID.randomUUID() : existing.id();
        OutcomeEvaluation evaluation = new OutcomeEvaluation(id, decision.profileId(),
                decision.id(), decision.goalId(), decision.basis().metricId(),
                decision.basis().suggestedDirection(), plan.expectedTargetValue(),
                plan.observedWindowStart(), plan.observedWindowEnd(), result.observedValue(),
                result.observedAt(), result.status(), confounders == null ? List.of() : confounders,
                result.completeness(), result.conclusion(), limitations,
                Instant.now().toString(), evaluatedPlan, result.interventionDelta(),
                result.goalAchievement(), source == null ? "MANUAL" : source);
        storage.saveOutcome(evaluation);
        return evaluation;
    }

    /** 手动回填时按决策记录的计划名加载本体+训练会话，用于实际执行证据。 */
    private TrainingPlan planForDecision(DecisionEvent decision) {
        Map<String, Object> suggestion = loadSuggestion(decision);
        String planName = suggestion == null ? null : SimpleJson.string(suggestion, "planName");
        if ((planName == null || planName.isBlank()) && decision.proposedChangeJson() != null) {
            try {
                planName = SimpleJson.string(SimpleJson.asObject(
                        SimpleJson.parse(decision.proposedChangeJson())), "planName");
            } catch (RuntimeException ignored) {
            }
        }
        if (planName == null || planName.isBlank()) return null;
        try {
            TrainingPlan plan = new DatabaseTrainingPlanStorage().loadPlanDefinition(planName.trim());
            if (plan != null) {
                new TrainingSessionStorage().loadAllSessions(plan);
            }
            return plan;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** 兼容 3.3-B 旧签名：完整性不足或没有目标快照时只能是 INSUFFICIENT。 */
    public OutcomeEvaluation recordOutcome(String decisionId, String expectedMetric,
                                           String expectedDirection, Double observedValue,
                                           String observedAt, List<String> confounders,
                                           String completeness) {
        OutcomeEvaluation value = recordOutcome(decisionId, observedValue, observedAt, confounders);
        if (completeness != null && "INSUFFICIENT".equalsIgnoreCase(completeness)
                && !OutcomeEvaluation.INSUFFICIENT.equals(value.status())) {
            OutcomeEvaluation downgraded = value.withResult(OutcomeEvaluation.INSUFFICIENT,
                    value.observedValue(), value.observedAt(), DataCompleteness.INSUFFICIENT.name(),
                    "调用方声明数据不足，不能标记达成。", value.limitations(), value.plan());
            storage.saveOutcome(downgraded);
            return downgraded;
        }
        return value;
    }

    // ------------------------------------------------------------------
    // 内部
    // ------------------------------------------------------------------

    private static Map<String, Object> loadSuggestion(DecisionEvent decision) {
        if (decision == null || decision.proposedChangeJson() == null
                || decision.proposedChangeJson().isBlank()) {
            return null;
        }
        try {
            Map<String, Object> proposed = SimpleJson.asObject(
                    SimpleJson.parse(decision.proposedChangeJson()));
            Object raw = proposed.get("loadSuggestion");
            if (!(raw instanceof Map<?, ?>)) {
                return null;
            }
            return SimpleJson.asObject(raw);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private void saveOutcomePlan(DecisionEvent event, GoalState goal, AdaptivePolicy policy,
                                 MetricObservation observation, PersonalBaseline baseline,
                                 AnalysisDataset dataset, LocalDate today) {
        LocalDate end = today.plusDays(policy.evaluationWindowDays());
        OutcomePlan plan = new OutcomePlan(goal.revision(), goal.targetValue(),
                goal.targetRangeLow(), goal.targetRangeHigh(), goal.minChange(baseline == null
                ? null : baseline.value()), baseline == null ? null : baseline.value(),
                dataset.datasetVersion(), OutcomePlan.EXECUTION_NOT_EXECUTED,
                today.toString(), end.toString(), null,
                observation == null ? List.of() : evidenceRefs(observation), policy.version(),
                goal.targetScope(), event.createdAt(), "", "",
                end.plusDays(EXECUTION_GRACE_DAYS).toString());
        double magnitude = Math.abs(goal.targetValue() == null || observation == null
                || observation.value() == null ? 0 : goal.targetValue() - observation.value());
        OutcomeEvaluation outcome = new OutcomeEvaluation("outcome:" + UUID.randomUUID(),
                goal.profileId(), event.id(), goal.id(), event.basis().metricId(),
                event.basis().suggestedDirection(), magnitude, today.toString(), end.toString(),
                null, null, OutcomeEvaluation.WAITING, List.of(), DataCompleteness.INSUFFICIENT.name(),
                "等待观察窗口结束；未执行/数据不足/混杂因素时不会标记达成。",
                List.of("WAITING_FOR_WINDOW", "EXECUTION_EVIDENCE_REQUIRED"),
                Instant.now().toString(), plan);
        storage.saveOutcome(outcome);
    }

    private OutcomePlan planFromDecision(DecisionEvent decision) {
        GoalState goal = storage.goal(decision.goalId()).orElse(null);
        AdaptivePolicy policy = goal == null ? null
                : storage.activePolicy(goal.profileId(), goal.goalType()).orElse(null);
        LocalDate start = null;
        LocalDate end = null;
        try {
            start = LocalDate.parse(decision.createdAt().substring(0, 10));
            end = start.plusDays(policy == null
                    ? AdaptivePolicy.DEFAULT_EVALUATION_WINDOW_DAYS : policy.evaluationWindowDays());
        } catch (RuntimeException ignored) {
            // 时间无法解析时窗口未知，评估会返回 INSUFFICIENT。
        }
        Double target = goal == null ? null : goal.targetValue();
        Double minChange = goal == null ? null : goal.minChange(decision.basis().baselineValue());
        return new OutcomePlan(decision.basis().goalRevision(), target,
                goal == null ? null : goal.targetRangeLow(), goal == null ? null : goal.targetRangeHigh(),
                minChange, decision.basis().baselineValue(),
                decision.basis().datasetVersion(), OutcomePlan.EXECUTION_UNKNOWN,
                start == null ? null : start.toString(), end == null ? null : end.toString(),
                null, decision.basis().evidenceRefs(), decision.policyVersion(),
                decision.basis().metricScope(), decision.createdAt(), "", "",
                end == null ? null : end.plusDays(EXECUTION_GRACE_DAYS).toString());
    }

    private static String compare(OutcomeEvaluation outcome, double observed) {
        return compareRaw(outcome.plan(), outcome.expectedDirection(), observed);
    }

    private static String compareRaw(OutcomePlan plan, String direction, Double observed) {
        if (plan == null || observed == null) {
            return OutcomeEvaluation.INSUFFICIENT;
        }
        String dir = direction == null ? "" : direction.trim().toUpperCase(Locale.ROOT);
        if ("MAINTAIN".equals(dir)) {
            Double low = plan.expectedRangeLow();
            Double high = plan.expectedRangeHigh();
            if (low == null || high == null) {
                return OutcomeEvaluation.INSUFFICIENT;
            }
            return observed >= low && observed <= high
                    ? OutcomeEvaluation.MET : OutcomeEvaluation.NOT_MET;
        }
        Double baseline = plan.baselineValue();
        Double target = plan.expectedTargetValue();
        if (target != null) {
            if ("DOWN".equals(dir) ? observed <= target : observed >= target) {
                return OutcomeEvaluation.MET;
            }
        }
        if (baseline == null) {
            return OutcomeEvaluation.INSUFFICIENT;
        }
        double min = plan.minMeaningfulChange() == null || plan.minMeaningfulChange() <= 0
                ? Math.max(0.01, Math.abs(baseline) * 0.01) : plan.minMeaningfulChange();
        double delta = "DOWN".equals(dir) ? baseline - observed : observed - baseline;
        if (delta >= min) return OutcomeEvaluation.MET;
        if (delta > 0) return OutcomeEvaluation.PARTIALLY_MET;
        return OutcomeEvaluation.NOT_MET;
    }

    private String latestProposalState(String decisionId) {
        List<String> states = storage.proposalStates(decisionId);
        if (states.isEmpty()) return "";
        if (states.stream().anyMatch("APPLIED"::equals)) return "APPLIED";
        if (states.stream().anyMatch("AWAITING_CONFIRMATION"::equals)) {
            return "AWAITING_CONFIRMATION";
        }
        if (states.stream().anyMatch("CONFLICT"::equals)) return "CONFLICT";
        if (states.stream().anyMatch("REJECTED"::equals)) return "REJECTED";
        return states.get(0);
    }

    private String executionStateOf(String decisionId) {
        List<String> states = storage.proposalStates(decisionId);
        if (states.isEmpty()) {
            return OutcomePlan.EXECUTION_NOT_EXECUTED;
        }
        if (states.stream().anyMatch("APPLIED"::equals)) {
            return OutcomePlan.EXECUTION_APPLIED;
        }
        if (states.stream().anyMatch("AWAITING_CONFIRMATION"::equals)) {
            return OutcomePlan.EXECUTION_NOT_EXECUTED;
        }
        return OutcomePlan.EXECUTION_REJECTED;
    }

    private void updatePendingOutcomeExecution(String decisionId, String execution) {
        String appliedAt = OutcomePlan.EXECUTION_APPLIED.equals(execution)
                ? Instant.now().toString() : null;
        for (OutcomeEvaluation outcome : storage.outcomes(decisionId)) {
            if (outcome.waiting()) {
                OutcomePlan plan = outcome.plan().withExecution(execution);
                if (appliedAt != null && plan.appliedAt().isBlank()) {
                    plan = plan.withAppliedAt(appliedAt);
                }
                storage.saveOutcome(outcome.withResult(outcome.status(), outcome.observedValue(),
                        outcome.observedAt(), outcome.completeness(), outcome.conclusion(),
                        outcome.limitations(), plan));
            }
        }
    }

    private void updateAchievement(GoalState goal, String achievement, LocalDate today) {
        if (achievement == null || achievement.equals(goal.achievementState())) {
            return;
        }
        storage.saveGoal(goal.withAchievement(achievement, today.toString()));
    }

    private String achievementOf(GoalState goal, Double current, Double baseline, LocalDate today) {
        if (goal == null || current == null) {
            return GoalState.ACHIEVEMENT_NOT_STARTED;
        }
        if (goal.maintain()) {
            // 维持目标是持续过程：只有到达目标期末且仍在维持带内才算 ACHIEVED，
            // 不能把“今天在带内”当成与 UP 目标等价的达成。
            Double low = goal.bandLow();
            Double high = goal.bandHigh();
            if (low == null || high == null) {
                return GoalState.ACHIEVEMENT_IN_PROGRESS;
            }
            boolean within = current >= low && current <= high;
            return within && horizonEnded(goal, today)
                    ? GoalState.ACHIEVEMENT_ACHIEVED : GoalState.ACHIEVEMENT_IN_PROGRESS;
        }
        double min = goal.minChange(baseline);
        if (GoalState.DIRECTION_DOWN.equals(goal.targetDirection())) {
            if (goal.targetValue() != null && current <= goal.targetValue()) {
                return GoalState.ACHIEVEMENT_ACHIEVED;
            }
            if (goal.targetValue() == null && baseline != null && baseline - current >= min) {
                return GoalState.ACHIEVEMENT_ACHIEVED;
            }
            if (baseline != null && current - baseline > min) {
                return GoalState.ACHIEVEMENT_MISSED;
            }
            return baseline == null ? GoalState.ACHIEVEMENT_IN_PROGRESS
                    : GoalState.ACHIEVEMENT_IN_PROGRESS;
        }
        if (goal.targetValue() != null && current >= goal.targetValue()) {
            return GoalState.ACHIEVEMENT_ACHIEVED;
        }
        if (goal.targetValue() == null && baseline != null && current - baseline >= min) {
            return GoalState.ACHIEVEMENT_ACHIEVED;
        }
        if (baseline != null && baseline - current > min) {
            return GoalState.ACHIEVEMENT_MISSED;
        }
        return GoalState.ACHIEVEMENT_IN_PROGRESS;
    }

    private static boolean horizonEnded(GoalState goal, LocalDate today) {
        if (goal == null || goal.createdAt() == null || today == null) {
            return false;
        }
        try {
            LocalDate start = LocalDate.parse(goal.createdAt().substring(0, 10));
            return !today.isBefore(start.plusWeeks(goal.horizonWeeks()));
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private static List<String> goalPainFlags(GoalState goal) {
        if (goal == null || goal.constraintsJson() == null || goal.constraintsJson().isBlank()) {
            return List.of();
        }
        try {
            Map<String, Object> constraints = SimpleJson.asObject(SimpleJson.parse(goal.constraintsJson()));
            List<String> flags = new ArrayList<>();
            for (Object item : SimpleJson.asArray(constraints.get("painFlags"))) {
                if (item != null) flags.add(String.valueOf(item));
            }
            return flags;
        } catch (RuntimeException ignored) {
            return List.of();
        }
    }

    private Double distanceToTarget(GoalState goal, Double current) {
        if (goal == null || current == null) return null;
        if (goal.maintain()) {
            Double low = goal.bandLow();
            Double high = goal.bandHigh();
            if (low == null || high == null) return null;
            if (current < low) return low - current;
            if (current > high) return current - high;
            return 0.0;
        }
        if (goal.targetValue() == null) return null;
        return goal.targetValue() - current;
    }

    private ConfidenceLevel confidenceOf(MetricObservation observation, PersonalBaseline baseline) {
        if (observation == null || observation.value() == null) {
            return ConfidenceLevel.LOW;
        }
        ConfidenceLevel confidence = switch (observation.completeness()) {
            case FULL -> ConfidenceLevel.HIGH;
            case PARTIAL -> ConfidenceLevel.MODERATE;
            default -> ConfidenceLevel.LOW;
        };
        if (baseline == null || baseline.value() == null
                || "INSUFFICIENT".equalsIgnoreCase(baseline.completeness())) {
            confidence = ConfidenceLevel.lowerOf(confidence, ConfidenceLevel.MODERATE);
        }
        if (observation.sampleCount() < 3) {
            confidence = ConfidenceLevel.lowerOf(confidence, ConfidenceLevel.MODERATE);
        }
        if (observation.qualityFlags().stream().anyMatch(flag -> flag.contains("UNKNOWN")
                || flag.contains("EXCLUDED") || flag.contains("MISMATCH"))) {
            confidence = ConfidenceLevel.lowerOf(confidence, ConfidenceLevel.MODERATE);
        }
        return confidence;
    }

    private MutationGate mutationGate(GoalState goal, AdaptivePolicy policy, AnalysisDataset dataset,
                                      ConfidenceLevel confidence) {
        if (!policy.enabled()) {
            return new MutationGate(false, ACTION_REVIEW, List.of("POLICY_DISABLED"),
                    "自适应策略已禁用，只允许复查。");
        }
        if (!policy.allows(ACTION_PROPOSE)) {
            return new MutationGate(false, ACTION_REVIEW, List.of("ACTION_NOT_ALLOWED_BY_POLICY"),
                    "策略白名单不允许生成调整提案。");
        }
        AdaptivePolicy.Guardrails guardrails = policy.guardrails();
        if (!guardrails.valid()) {
            return new MutationGate(false, ACTION_REVIEW, List.of("GUARDRAIL_MALFORMED"),
                    "策略护栏 JSON 损坏，拒绝生成变化提案（fail-closed）。");
        }
        if (guardrails.requireActiveGoal() && !goal.active()) {
            return new MutationGate(false, ACTION_REVIEW, List.of("GOAL_NOT_ACTIVE"),
                    "目标非 ACTIVE，拒绝生成变化提案。");
        }
        if (guardrails.hasPainFlags(goalPainFlags(goal))) {
            return new MutationGate(false, ACTION_REVIEW, List.of("PAIN_FLAG_PRESENT"),
                    "目标约束中存在疼痛/伤病旗标，策略降级为人工复查。");
        }
        if (dataset.counts().effectiveSessions() < guardrails.minEffectiveSessionsForChange()) {
            return new MutationGate(false, ACTION_COLLECT, List.of("INSUFFICIENT_SESSIONS_FOR_CHANGE"),
                    "有效训练次数未达到策略护栏要求的 "
                            + guardrails.minEffectiveSessionsForChange() + " 次。");
        }
        if (!confidence.atLeast(policy.minConfidence())) {
            return new MutationGate(false, ACTION_HOLD, List.of("CONFIDENCE_BELOW_POLICY"),
                    "决策置信 " + confidence.name() + " 低于策略要求 " + policy.minConfidence().name()
                            + "，先保持观察。");
        }
        if (policy.maxChangePerCycle() <= 0) {
            return new MutationGate(false, ACTION_REVIEW, List.of("CHANGE_LIMIT_ZERO"),
                    "策略变化上限为 0，禁止自动变化。");
        }
        return new MutationGate(true, ACTION_PROPOSE, List.of(), "");
    }

    private PriorOutcomeGate priorOutcomeGate(GoalState goal, AdaptivePolicy policy) {
        List<OutcomeEvaluation> terminal = new ArrayList<>();
        for (OutcomeEvaluation outcome : storage.outcomesForGoal(goal.profileId(), goal.id(), 10)) {
            if (outcome.terminal()) {
                terminal.add(outcome);
                if (terminal.size() >= 3) break;
            }
        }
        if (terminal.isEmpty()) {
            return PriorOutcomeGate.none();
        }
        int maxMisses = policy.guardrails().valid()
                ? policy.guardrails().maxConsecutiveMisses() : 2;
        int consecutive = 0;
        for (OutcomeEvaluation outcome : terminal) {
            if (outcome.negative() || OutcomeEvaluation.NOT_EXECUTED.equals(outcome.status())) {
                consecutive++;
            } else {
                break;
            }
        }
        if (consecutive >= maxMisses) {
            return new PriorOutcomeGate(true, List.of("PRIOR_OUTCOMES_UNFAVORABLE",
                    "MANUAL_REVIEW_REQUIRED"),
                    "最近连续 " + consecutive + " 次结果未达预期/混杂/未执行，策略降级为人工复查。");
        }
        if (terminal.get(0).negative()) {
            return new PriorOutcomeGate(true, List.of("PRIOR_OUTCOME_NOT_MET"),
                    "上一次干预结果未达预期，不自动增负荷；先人工复查执行与测量。");
        }
        return PriorOutcomeGate.none();
    }

    private boolean cooldownActive(GoalState goal, AdaptivePolicy policy, LocalDate today) {
        if (policy.minCooldownDays() <= 0) return false;
        for (DecisionEvent event : storage.decisionsByAction(goal.profileId(), ACTION_CONFIRM, 10)) {
            if (event.goalId() == null || !event.goalId().equals(goal.id())) {
                continue;
            }
            if (!event.reasonCodes().contains("PROPOSAL_ACCEPTED")) {
                continue;
            }
            try {
                Instant created = Instant.parse(event.createdAt());
                long days = java.time.temporal.ChronoUnit.DAYS.between(
                        created.atZone(java.time.ZoneId.systemDefault()).toLocalDate(), today);
                if (days >= 0 && days < policy.minCooldownDays()) {
                    return true;
                }
            } catch (DateTimeParseException ignored) {
                return true;
            }
        }
        return false;
    }

    private DecisionEvent requireIntervention(String decisionId) {
        DecisionEvent decision = storage.decision(decisionId)
                .orElseThrow(() -> new IllegalArgumentException("决策不存在: " + decisionId));
        if (!decision.isIntervention()) {
            throw new IllegalArgumentException("只有 PROPOSE_CHANGE 决策才能创建计划提案；当前动作 "
                    + decision.action());
        }
        if (decision.basis().goalRevision() == null) {
            throw new IllegalArgumentException("决策缺少目标版本，不能作为提案专业依据");
        }
        GoalState goal = storage.goal(decision.goalId()).orElse(null);
        if (goal == null || !goal.active()) {
            throw new IllegalArgumentException("决策关联目标不存在或非 ACTIVE，不能创建提案");
        }
        if (goal.revision() != decision.basis().goalRevision()) {
            throw new IllegalArgumentException("目标版本已变化（当前 revision=" + goal.revision()
                    + "，决策 revision=" + decision.basis().goalRevision() + "），请重新评估");
        }
        try {
            Instant created = Instant.parse(decision.createdAt());
            if (Duration.between(created, Instant.now()).toDays() > DECISION_MAX_AGE_DAYS) {
                throw new IllegalArgumentException("决策已过期（超过 " + DECISION_MAX_AGE_DAYS
                        + " 天），请重新评估");
            }
        } catch (DateTimeParseException ignored) {
            // 时间无法解析时按过期处理更安全
            throw new IllegalArgumentException("决策时间无法校验，拒绝创建提案");
        }
        return decision;
    }

    private void requireProposalBelongsToDecision(ProposalService service, String decisionId,
                                                  String proposalId) {
        boolean linked = service.proposalsForDecision(decisionId).stream()
                .anyMatch(view -> proposalId.equals(view.id()));
        if (!linked) {
            throw new IllegalArgumentException("提案不属于该决策: " + proposalId);
        }
    }

    private boolean isProposalAlreadyConfirmed(DecisionEvent decision, String proposalId) {
        for (DecisionEvent event : storage.decisions(decision.profileId(), decision.goalId(), 50)) {
            if (ACTION_CONFIRM.equals(event.action())
                    && event.proposedChangeJson().contains(proposalId)) {
                return true;
            }
        }
        return false;
    }

    private String latestProposalId(String decisionId) {
        for (DecisionEvent event : storage.decisions(storageDecisionProfile(decisionId),
                storageDecisionGoal(decisionId), 50)) {
            String id = extractProposalId(event.proposedChangeJson());
            if (id != null && (ACTION_PROPOSE.equals(event.action())
                    || ACTION_CONFIRM.equals(event.action()))) {
                return id;
            }
        }
        return null;
    }

    private String storageDecisionProfile(String decisionId) {
        return storage.decision(decisionId).map(DecisionEvent::profileId).orElse("default");
    }

    private String storageDecisionGoal(String decisionId) {
        return storage.decision(decisionId).map(DecisionEvent::goalId).orElse("");
    }

    private static String extractProposalId(String json) {
        if (json == null) return null;
        int index = json.indexOf("\"proposalId\"");
        if (index < 0) return null;
        int colon = json.indexOf(':', index);
        int quote = json.indexOf('"', colon + 1);
        int end = quote < 0 ? -1 : json.indexOf('"', quote + 1);
        return quote < 0 || end < 0 ? null : json.substring(quote + 1, end);
    }

    private static String metricIdOf(GoalState goal) {
        if (goal.targetMetricId() == null || goal.targetMetricId().isBlank()) {
            return GoalMetricCatalog.defaultMetric(goal.goalType());
        }
        return goal.targetMetricId().trim();
    }

    private static boolean metricScopeIsExercise(String metricId, String scope) {
        return (metricId.startsWith("strength_") || "effective_volume_kg".equals(metricId)
                || "effective_sets".equals(metricId)) && scope != null && !scope.isBlank();
    }

    private static AnalysisTask taskFor(String goalType) {
        return switch (goalType == null ? "" : goalType) {
            case "RECOVERY" -> AnalysisTask.FATIGUE;
            case "CONSISTENCY" -> AnalysisTask.WEEKLY;
            default -> AnalysisTask.PROGRESS;
        };
    }

    private static List<String> evidenceRefs(MetricObservation observation) {
        List<String> refs = new ArrayList<>();
        if (observation == null) return refs;
        observation.evidence().stream().limit(100)
                .forEach(ref -> refs.add(ref.type() + ":" + ref.id()));
        return refs;
    }

    private static List<String> append(List<String> values, String value) {
        List<String> result = new ArrayList<>(values == null ? List.of() : values);
        if (!result.contains(value)) result.add(value);
        return result;
    }

    private static String statusText(String status) {
        return switch (status) {
            case OutcomeEvaluation.MET -> "达到预期（基于手动观测，需排除混杂因素）。";
            case OutcomeEvaluation.PARTIALLY_MET -> "部分达到预期（方向正确但低于最小有意义变化）。";
            case OutcomeEvaluation.NOT_MET -> "未达到预期。";
            default -> "数据不足，无法判断。";
        };
    }

    /** B4：手动观测必须有合法时间、来源、数值和样本口径；未来观测不能被当成已观察。 */
    private static void validateManualObservation(String observedAt, Double value, String source,
                                                   int sampleCount, String completeness,
                                                   DecisionEvent decision,
                                                   ProposalExecutionTarget.Target target) {
        if (observedAt == null || observedAt.isBlank()) {
            throw new IllegalArgumentException("[OBSERVATION_TIME_REQUIRED] 观察时间不能为空");
        }
        java.time.Instant observed = parseObservedInstant(observedAt);
        if (observed == null) {
            throw new IllegalArgumentException("[OBSERVATION_TIME_INVALID] 观察时间格式非法：" + observedAt);
        }
        java.time.Instant decisionAt = parseInstant(decision.createdAt());
        if (decisionAt != null && observed.isBefore(decisionAt)) {
            throw new IllegalArgumentException("[OBSERVATION_BEFORE_DECISION] 观察时间早于决策时间");
        }
        java.time.Instant appliedAt = target == null ? null : target.appliedAt();
        if (appliedAt != null && observed.isBefore(appliedAt)) {
            throw new IllegalArgumentException("[OBSERVATION_BEFORE_APPLIED] 观察时间早于提案应用时间");
        }
        if (observed.isAfter(java.time.Instant.now().plusSeconds(86_400))) {
            throw new IllegalArgumentException("[OBSERVATION_FUTURE] 观察时间不能晚于当前时间一天以上");
        }
        String normalizedSource = source == null ? "" : source.trim().toUpperCase(Locale.ROOT);
        if (!java.util.Set.of("MANUAL", "DEVICE", "PHYSICIAN", "AUTOMATIC").contains(normalizedSource)) {
            throw new IllegalArgumentException("[OBSERVATION_SOURCE_INVALID] 未知观测来源：" + source);
        }
        if (value != null && !Double.isFinite(value)) {
            throw new IllegalArgumentException("[OBSERVATION_VALUE_INVALID] 观测值必须是有限数值");
        }
        if (value != null && value < 0) {
            throw new IllegalArgumentException("[OBSERVATION_VALUE_INVALID] 观测值不能为负");
        }
        if (sampleCount < 0) {
            throw new IllegalArgumentException("[OBSERVATION_SAMPLES_INVALID] 样本数不能为负");
        }
        if (completeness != null && !completeness.isBlank()) {
            String comp = completeness.trim().toUpperCase(Locale.ROOT);
            if (!java.util.Set.of("FULL", "PARTIAL", "INSUFFICIENT").contains(comp)) {
                throw new IllegalArgumentException("[OBSERVATION_COMPLETENESS_INVALID] 完整度非法：" + completeness);
            }
        }
    }

    private static java.time.Instant parseObservedInstant(String value) {
        if (value == null || value.isBlank()) return null;
        String text = value.trim();
        try {
            return java.time.Instant.parse(text);
        } catch (RuntimeException ignored) {
        }
        try {
            // 日期型手动记录按当天结束校验，避免把“当天白天”误判为早于当天应用。
            return LocalDate.parse(text).atTime(23, 59).atZone(java.time.ZoneId.systemDefault())
                    .toInstant();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static java.time.Instant parseInstant(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return java.time.Instant.parse(value.trim());
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static LocalDate parseDate(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return LocalDate.parse(value);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static double round(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private static boolean gateTypeOrMetricSame(GoalState left, GoalState right) {
        return left.goalType().equals(right.goalType())
                && left.targetMetricId().equals(right.targetMetricId())
                && left.targetDirection().equals(right.targetDirection());
    }

    private void validateGoal(GoalState goal) {
        if (goal == null) throw new IllegalArgumentException("目标不能为空");
        if (goal.targetMetricId().isBlank()) {
            throw new IllegalArgumentException("目标必须绑定指标");
        }
        GoalMetricCatalog.MetricOption option = GoalMetricCatalog.forGoalType(goal.goalType()).stream()
                .filter(item -> item.metricId().equals(goal.targetMetricId()))
                .findFirst()
                .orElse(null);
        if (option == null) {
            throw new IllegalArgumentException("目标指标 " + goal.targetMetricId()
                    + " 不允许用于 " + goal.goalType() + "；可用指标："
                    + GoalMetricCatalog.forGoalType(goal.goalType()).stream()
                    .map(GoalMetricCatalog.MetricOption::metricId).toList());
        }
        if (!option.directions().contains(goal.targetDirection())) {
            throw new IllegalArgumentException("目标方向 " + goal.targetDirection()
                    + " 不适用于指标 " + goal.targetMetricId() + "（可用方向："
                    + option.directions() + "）");
        }
        if (goal.maintain()) {
            boolean hasBand = goal.targetRangeLow() != null || goal.targetRangeHigh() != null;
            if (!hasBand && goal.targetValue() == null) {
                throw new IllegalArgumentException("MAINTAIN 目标必须提供目标范围或目标值");
            }
        } else if (goal.targetValue() == null && goal.minMeaningfulChange() == null) {
            throw new IllegalArgumentException("UP/DOWN 目标必须提供目标数值或最小有意义变化");
        }
        if (goal.horizonWeeks() > 104) {
            throw new IllegalArgumentException("目标周期不能超过 104 周");
        }
    }

    private record PriorOutcomeGate(boolean blocked, List<String> reasonCodes, String rationale) {
        static PriorOutcomeGate none() {
            return new PriorOutcomeGate(false, List.of(), "");
        }
    }

    private record MutationGate(boolean allowed, String downgradeAction, List<String> reasonCodes,
                                String rationale) {
    }
}
