package storage;

import application.adaptive.AdaptivePolicy;
import application.adaptive.AdaptiveTaskRun;
import application.adaptive.DecisionBasis;
import application.adaptive.DecisionEvent;
import application.adaptive.GoalState;
import application.adaptive.OutcomeEvaluation;
import application.adaptive.OutcomePlan;
import application.adaptive.PersonalBaseline;
import intelligence.JsonText;
import util.SimpleJson;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 3.3 自适应闭环持久化：目标/基线/决策历史/结果/策略/任务运行 + 数据集快照元数据。
 *
 * <p>只读写本模块表；不写训练/日程业务表。决策执行由 AdaptiveDecisionService 受控追加，
 * 不自动修改计划。</p>
 */
public final class AdaptiveDecisionStorage {

    public static final String DEFAULT_PROFILE = Database.DEFAULT_PROFILE_ID;

    // ------------------------------------------------------------------
    // Goal State
    // ------------------------------------------------------------------

    public void saveGoal(GoalState goal) {
        if (goal == null) throw new IllegalArgumentException("goal 不能为空");
        Database.inTransaction(connection -> {
            try (PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO adaptive_goal(id, profile_id, goal_type, target_metric_id,
                        target_direction, target_scope, target_value, horizon_weeks, constraints_json,
                        priority, confidence, state, revision, created_at, updated_at,
                        target_unit, target_range_low, target_range_high, min_meaningful_change,
                        achievement_state, achieved_at, goal_version)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                    ON CONFLICT(id) DO UPDATE SET
                        goal_type=excluded.goal_type, target_metric_id=excluded.target_metric_id,
                        target_direction=excluded.target_direction, target_scope=excluded.target_scope,
                        target_value=excluded.target_value, horizon_weeks=excluded.horizon_weeks,
                        constraints_json=excluded.constraints_json, priority=excluded.priority,
                        confidence=excluded.confidence, state=excluded.state,
                        revision=excluded.revision, updated_at=excluded.updated_at,
                        target_unit=excluded.target_unit, target_range_low=excluded.target_range_low,
                        target_range_high=excluded.target_range_high,
                        min_meaningful_change=excluded.min_meaningful_change,
                        achievement_state=excluded.achievement_state, achieved_at=excluded.achieved_at,
                        goal_version=excluded.goal_version
                    """)) {
                int i = 1;
                ps.setString(i++, goal.id());
                ps.setString(i++, profile(goal.profileId()));
                ps.setString(i++, goal.goalType());
                ps.setString(i++, goal.targetMetricId());
                ps.setString(i++, goal.targetDirection());
                ps.setString(i++, goal.targetScope());
                setDouble(ps, i++, goal.targetValue());
                ps.setInt(i++, goal.horizonWeeks());
                ps.setString(i++, goal.constraintsJson());
                ps.setInt(i++, goal.priority());
                ps.setString(i++, goal.confidence());
                ps.setString(i++, goal.state());
                ps.setInt(i++, goal.revision());
                ps.setString(i++, goal.createdAt());
                ps.setString(i++, goal.updatedAt());
                ps.setString(i++, goal.targetUnit());
                setDouble(ps, i++, goal.targetRangeLow());
                setDouble(ps, i++, goal.targetRangeHigh());
                setDouble(ps, i++, goal.minMeaningfulChange());
                ps.setString(i++, goal.achievementState());
                ps.setString(i++, goal.achievedAt());
                ps.setInt(i, goal.revision());
                ps.executeUpdate();
            }
            return null;
        }, "保存目标状态失败");
    }

    public Optional<GoalState> activeGoal(String profileId) {
        return one("SELECT * FROM adaptive_goal WHERE profile_id=? AND state='ACTIVE'"
                + " ORDER BY updated_at DESC, rowid DESC LIMIT 1", profile(profileId), this::goal);
    }

    public Optional<GoalState> goal(String id) {
        return one("SELECT * FROM adaptive_goal WHERE id=?", id, this::goal);
    }

    public List<GoalState> goals(String profileId, int limit) {
        return many("SELECT * FROM adaptive_goal WHERE profile_id=? ORDER BY updated_at DESC LIMIT ?",
                profile(profileId), Math.max(1, Math.min(100, limit)), this::goal);
    }

    // ------------------------------------------------------------------
    // Personal Baseline
    // ------------------------------------------------------------------

    public void saveBaseline(PersonalBaseline baseline) {
        if (baseline == null) throw new IllegalArgumentException("baseline 不能为空");
        Database.inTransaction(connection -> {
            try (PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO personal_baseline(id, profile_id, exercise_id, metric_id, value, unit,
                        window_start, window_end, sample_count, effective_set_count, method,
                        algorithm_version, completeness, limitations_json, valid_until,
                        source_evidence_json, created_at, goal_id, goal_revision, dataset_version)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                    ON CONFLICT(id) DO UPDATE SET
                        value=excluded.value, unit=excluded.unit, window_start=excluded.window_start,
                        window_end=excluded.window_end, sample_count=excluded.sample_count,
                        effective_set_count=excluded.effective_set_count, method=excluded.method,
                        algorithm_version=excluded.algorithm_version, completeness=excluded.completeness,
                        limitations_json=excluded.limitations_json, valid_until=excluded.valid_until,
                        source_evidence_json=excluded.source_evidence_json, created_at=excluded.created_at,
                        goal_id=excluded.goal_id, goal_revision=excluded.goal_revision,
                        dataset_version=excluded.dataset_version
                    """)) {
                int i = 1;
                ps.setString(i++, baseline.id());
                ps.setString(i++, profile(baseline.profileId()));
                ps.setString(i++, baseline.exerciseId());
                ps.setString(i++, baseline.metricId());
                setDouble(ps, i++, baseline.value());
                ps.setString(i++, baseline.unit());
                ps.setString(i++, baseline.windowStart());
                ps.setString(i++, baseline.windowEnd());
                ps.setInt(i++, baseline.sampleCount());
                ps.setInt(i++, baseline.effectiveSetCount());
                ps.setString(i++, baseline.method());
                ps.setString(i++, baseline.algorithmVersion());
                ps.setString(i++, baseline.completeness());
                ps.setString(i++, jsonList(baseline.limitations()));
                ps.setString(i++, baseline.validUntil());
                ps.setString(i++, jsonList(baseline.sourceEvidence()));
                ps.setString(i++, baseline.createdAt());
                ps.setString(i++, baseline.goalId());
                setInt(ps, i++, baseline.goalRevision());
                ps.setString(i, baseline.datasetVersion());
                ps.executeUpdate();
            }
            return null;
        }, "保存个人基线失败");
    }

    public Optional<PersonalBaseline> latestBaseline(String profileId, String metricId, String exerciseId) {
        String scope = exerciseId == null ? "" : exerciseId;
        return one("SELECT * FROM personal_baseline WHERE profile_id=? AND metric_id=?"
                        + " AND (exercise_id=? OR exercise_id='') ORDER BY created_at DESC, rowid DESC LIMIT 1",
                profile(profileId), metricId, scope, this::baseline);
    }

    /** 优先取目标绑定的基线；没有时回退到同 profile/metric/scope 的最新基线。 */
    public Optional<PersonalBaseline> latestBaselineForGoal(GoalState goal) {
        if (goal == null) return Optional.empty();
        Optional<PersonalBaseline> bound = one("SELECT * FROM personal_baseline WHERE goal_id=?"
                + " ORDER BY created_at DESC, rowid DESC LIMIT 1", goal.id(), this::baseline);
        if (bound.isPresent()) return bound;
        String metric = goal.targetMetricId() == null || goal.targetMetricId().isBlank()
                ? "effective_volume_kg" : goal.targetMetricId();
        return latestBaseline(goal.profileId(), metric, goal.targetScope());
    }

    public Optional<PersonalBaseline> baseline(String id) {
        return one("SELECT * FROM personal_baseline WHERE id=?", id, this::baseline);
    }

    // ------------------------------------------------------------------
    // Adaptive Policy
    // ------------------------------------------------------------------

    public void savePolicy(AdaptivePolicy policy) {
        if (policy == null) throw new IllegalArgumentException("policy 不能为空");
        Database.inTransaction(connection -> {
            try (PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO adaptive_policy(id, profile_id, version, goal_type, allowed_actions_json,
                        guardrails_json, max_change_per_cycle, min_cooldown_days, required_confidence,
                        enabled, created_at, evaluation_window_days)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?,?)
                    ON CONFLICT(id) DO UPDATE SET
                        version=excluded.version, allowed_actions_json=excluded.allowed_actions_json,
                        guardrails_json=excluded.guardrails_json, max_change_per_cycle=excluded.max_change_per_cycle,
                        min_cooldown_days=excluded.min_cooldown_days,
                        required_confidence=excluded.required_confidence, enabled=excluded.enabled,
                        evaluation_window_days=excluded.evaluation_window_days
                    """)) {
                int i = 1;
                ps.setString(i++, policy.id());
                ps.setString(i++, profile(policy.profileId()));
                ps.setString(i++, policy.version());
                ps.setString(i++, policy.goalType());
                ps.setString(i++, jsonList(policy.allowedActions()));
                ps.setString(i++, policy.guardrailsJson());
                ps.setDouble(i++, policy.maxChangePerCycle());
                ps.setInt(i++, policy.minCooldownDays());
                ps.setString(i++, policy.requiredConfidence());
                ps.setInt(i++, policy.enabled() ? 1 : 0);
                ps.setString(i++, policy.createdAt());
                ps.setInt(i, policy.evaluationWindowDays());
                ps.executeUpdate();
            }
            return null;
        }, "保存自适应策略失败");
    }

    public Optional<AdaptivePolicy> activePolicy(String profileId, String goalType) {
        return one("SELECT * FROM adaptive_policy WHERE profile_id=? AND goal_type=? AND enabled=1"
                        + " ORDER BY created_at DESC, rowid DESC LIMIT 1", profile(profileId), goalType, this::policy);
    }

    public Optional<AdaptivePolicy> policy(String id) {
        return one("SELECT * FROM adaptive_policy WHERE id=?", id, this::policy);
    }

    // ------------------------------------------------------------------
    // Decision History
    // ------------------------------------------------------------------

    public void appendDecision(DecisionEvent event) {
        if (event == null) throw new IllegalArgumentException("decision 不能为空");
        Database.inTransaction(connection -> {
            try (PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO decision_event(id, profile_id, goal_id, baseline_id, finding_ids_json,
                        action, proposed_change_json, reason_codes_json, policy_version,
                        algorithm_version, actor, before_revision, after_revision, created_at,
                        metric_id, metric_value, metric_unit, metric_window, baseline_value,
                        dataset_version, confidence, rationale, evidence_json, goal_revision,
                        policy_params_json, suggested_direction, metric_scope)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                    """)) {
                DecisionBasis basis = event.basis();
                int i = 1;
                ps.setString(i++, event.id());
                ps.setString(i++, profile(event.profileId()));
                ps.setString(i++, event.goalId());
                ps.setString(i++, event.baselineId());
                ps.setString(i++, jsonList(event.findingIds()));
                ps.setString(i++, event.action());
                ps.setString(i++, event.proposedChangeJson());
                ps.setString(i++, jsonList(event.reasonCodes()));
                ps.setString(i++, event.policyVersion());
                ps.setString(i++, event.algorithmVersion());
                ps.setString(i++, event.actor());
                setInt(ps, i++, event.beforeRevision());
                setInt(ps, i++, event.afterRevision());
                ps.setString(i++, event.createdAt());
                ps.setString(i++, basis.metricId());
                setDouble(ps, i++, basis.metricValue());
                ps.setString(i++, basis.metricUnit());
                ps.setString(i++, basis.metricWindow());
                setDouble(ps, i++, basis.baselineValue());
                ps.setString(i++, basis.datasetVersion());
                ps.setString(i++, basis.confidence());
                ps.setString(i++, basis.rationale());
                ps.setString(i++, jsonList(basis.evidenceRefs()));
                setInt(ps, i++, basis.goalRevision());
                ps.setString(i++, basis.policyParamsJson());
                ps.setString(i++, basis.suggestedDirection());
                ps.setString(i, basis.metricScope());
                ps.executeUpdate();
            }
            return null;
        }, "追加决策历史失败");
    }

    public Optional<DecisionEvent> decision(String id) {
        return one("SELECT * FROM decision_event WHERE id=?", id, this::decision);
    }

    public List<DecisionEvent> decisions(String profileId, String goalId, int limit) {
        return many("SELECT * FROM decision_event WHERE profile_id=? AND goal_id=?"
                        + " ORDER BY created_at DESC, rowid DESC LIMIT ?",
                profile(profileId), goalId == null ? "" : goalId,
                Math.max(1, Math.min(200, limit)), this::decision);
    }

    public List<DecisionEvent> decisionsByAction(String profileId, String action, int limit) {
        return many("SELECT * FROM decision_event WHERE profile_id=? AND action=?"
                        + " ORDER BY created_at DESC, rowid DESC LIMIT ?",
                profile(profileId), action == null ? "" : action,
                Math.max(1, Math.min(200, limit)), this::decision);
    }

    public List<DecisionEvent> allDecisions(String profileId, int limit) {
        return many("SELECT * FROM decision_event WHERE profile_id=?"
                        + " ORDER BY created_at DESC, rowid DESC LIMIT ?",
                profile(profileId), Math.max(1, Math.min(200, limit)), this::decision);
    }

    /** 某个决策关联的提案状态（读取 action_proposal，不写业务表）。 */
    public List<String> proposalStates(String decisionId) {
        List<String> values = new ArrayList<>();
        if (decisionId == null || decisionId.isBlank()) return values;
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     "SELECT state FROM action_proposal WHERE decision_id=? ORDER BY created_at")) {
            ps.setString(1, decisionId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    values.add(rs.getString(1));
                }
            }
        } catch (SQLException e) {
            throw new StorageException("读取决策提案状态失败", e);
        }
        return values;
    }

    /** 某个目标下仍等待用户确认的提案数量（读取 action_proposal，不写业务表）。 */
    public int awaitingProposalCount(String goalId) {
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     "SELECT COUNT(*) FROM action_proposal p JOIN decision_event d ON d.id = p.decision_id"
                             + " WHERE d.goal_id=? AND p.state='AWAITING_CONFIRMATION'")) {
            ps.setString(1, goalId == null ? "" : goalId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        } catch (SQLException e) {
            throw new StorageException("读取等待确认提案失败", e);
        }
    }

    // ------------------------------------------------------------------
    // Outcome Evaluation
    // ------------------------------------------------------------------

    public void saveOutcome(OutcomeEvaluation outcome) {
        if (outcome == null) throw new IllegalArgumentException("outcome 不能为空");
        Database.inTransaction(connection -> {
            try (PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO outcome_evaluation(id, profile_id, decision_id, goal_id, expected_metric,
                        expected_direction, expected_magnitude, follow_up_start, follow_up_end,
                        observed_value, observed_at, status, confounders_json, completeness,
                        conclusion, limitations_json, created_at, goal_revision, expected_target_value,
                        expected_range_low, expected_range_high, min_meaningful_change, baseline_value,
                        dataset_version, execution_state, observed_window_start, observed_window_end,
                        evaluated_at, evidence_json, policy_version, expected_scope,
                        intervention_delta, goal_achievement, decision_at, applied_at,
                        executed_at, observation_source, execution_deadline)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                    ON CONFLICT(id) DO UPDATE SET
                        observed_value=excluded.observed_value, observed_at=excluded.observed_at,
                        status=excluded.status, confounders_json=excluded.confounders_json,
                        completeness=excluded.completeness, conclusion=excluded.conclusion,
                        limitations_json=excluded.limitations_json, goal_revision=excluded.goal_revision,
                        expected_target_value=excluded.expected_target_value,
                        expected_range_low=excluded.expected_range_low,
                        expected_range_high=excluded.expected_range_high,
                        min_meaningful_change=excluded.min_meaningful_change,
                        baseline_value=excluded.baseline_value, dataset_version=excluded.dataset_version,
                        execution_state=excluded.execution_state,
                        observed_window_start=excluded.observed_window_start,
                        observed_window_end=excluded.observed_window_end,
                        evaluated_at=excluded.evaluated_at, evidence_json=excluded.evidence_json,
                        policy_version=excluded.policy_version,
                        intervention_delta=excluded.intervention_delta,
                        goal_achievement=excluded.goal_achievement,
                        observation_source=excluded.observation_source,
                        decision_at=excluded.decision_at, applied_at=excluded.applied_at,
                        executed_at=excluded.executed_at,
                        execution_deadline=excluded.execution_deadline,
                        expected_scope=excluded.expected_scope
                    """)) {
                OutcomePlan plan = outcome.plan();
                int i = 1;
                ps.setString(i++, outcome.id());
                ps.setString(i++, profile(outcome.profileId()));
                ps.setString(i++, outcome.decisionId());
                ps.setString(i++, outcome.goalId());
                ps.setString(i++, outcome.expectedMetric());
                ps.setString(i++, outcome.expectedDirection());
                setDouble(ps, i++, outcome.expectedMagnitude());
                ps.setString(i++, outcome.followUpStart());
                ps.setString(i++, outcome.followUpEnd());
                setDouble(ps, i++, outcome.observedValue());
                ps.setString(i++, outcome.observedAt());
                ps.setString(i++, outcome.status());
                ps.setString(i++, jsonList(outcome.confounders()));
                ps.setString(i++, outcome.completeness());
                ps.setString(i++, outcome.conclusion());
                ps.setString(i++, jsonList(outcome.limitations()));
                ps.setString(i++, outcome.createdAt());
                setInt(ps, i++, plan.goalRevision());
                setDouble(ps, i++, plan.expectedTargetValue());
                setDouble(ps, i++, plan.expectedRangeLow());
                setDouble(ps, i++, plan.expectedRangeHigh());
                setDouble(ps, i++, plan.minMeaningfulChange());
                setDouble(ps, i++, plan.baselineValue());
                ps.setString(i++, plan.datasetVersion());
                ps.setString(i++, plan.executionState());
                ps.setString(i++, plan.observedWindowStart());
                ps.setString(i++, plan.observedWindowEnd());
                ps.setString(i++, plan.evaluatedAt());
                ps.setString(i++, jsonList(plan.evidenceRefs()));
                ps.setString(i++, plan.policyVersion());
                ps.setString(i++, plan.expectedScope());
                setDouble(ps, i++, outcome.interventionDelta());
                ps.setString(i++, outcome.goalAchievement());
                ps.setString(i++, plan.decisionAt());
                ps.setString(i++, plan.appliedAt());
                ps.setString(i++, plan.executedAt());
                ps.setString(i++, outcome.observationSource());
                ps.setString(i, plan.executionDeadline());
                ps.executeUpdate();
            }
            return null;
        }, "保存结果评估失败");
    }

    public Optional<OutcomeEvaluation> outcome(String id) {
        return one("SELECT * FROM outcome_evaluation WHERE id=?", id, this::outcome);
    }

    public List<OutcomeEvaluation> pendingOutcomes(String profileId) {
        return many("SELECT * FROM outcome_evaluation WHERE profile_id=? AND status='WAITING'"
                        + " ORDER BY created_at ASC, rowid ASC", profile(profileId), this::outcome);
    }

    public List<OutcomeEvaluation> outcomes(String decisionId) {
        return many("SELECT * FROM outcome_evaluation WHERE decision_id=?"
                        + " ORDER BY created_at DESC, rowid DESC", decisionId, this::outcome);
    }

    public List<OutcomeEvaluation> outcomesForGoal(String profileId, String goalId, int limit) {
        return many("SELECT * FROM outcome_evaluation WHERE profile_id=? AND goal_id=?"
                        + " ORDER BY created_at DESC, rowid DESC LIMIT ?",
                profile(profileId), goalId == null ? "" : goalId,
                Math.max(1, Math.min(100, limit)), this::outcome);
    }

    public List<OutcomeEvaluation> recentOutcomes(String profileId, int limit) {
        return many("SELECT * FROM outcome_evaluation WHERE profile_id=?"
                        + " ORDER BY created_at DESC, rowid DESC LIMIT ?",
                profile(profileId), Math.max(1, Math.min(100, limit)), this::outcome);
    }

    // ------------------------------------------------------------------
    // Lifecycle task runs
    // ------------------------------------------------------------------

    public void saveTaskRun(AdaptiveTaskRun run) {
        if (run == null || run.taskKey() == null || run.taskKey().isBlank()) {
            throw new IllegalArgumentException("taskKey 不能为空");
        }
        Database.inTransaction(connection -> {
            try (PreparedStatement ps = connection.prepareStatement("""
                    INSERT INTO adaptive_task_run(task_key, profile_id, status, attempts,
                        last_started_at, last_finished_at, last_success_at, last_error, detail_json)
                    VALUES (?,?,?,?,?,?,?,?,?)
                    ON CONFLICT(task_key) DO UPDATE SET
                        profile_id=excluded.profile_id, status=excluded.status, attempts=excluded.attempts,
                        last_started_at=excluded.last_started_at, last_finished_at=excluded.last_finished_at,
                        last_success_at=excluded.last_success_at, last_error=excluded.last_error,
                        detail_json=excluded.detail_json
                    """)) {
                int i = 1;
                ps.setString(i++, run.taskKey());
                ps.setString(i++, profile(run.profileId()));
                ps.setString(i++, run.status());
                ps.setInt(i++, run.attempts());
                ps.setString(i++, run.lastStartedAt());
                ps.setString(i++, run.lastFinishedAt());
                ps.setString(i++, run.lastSuccessAt());
                ps.setString(i++, run.lastError());
                ps.setString(i, run.detailJson());
                ps.executeUpdate();
            }
            return null;
        }, "保存生命周期任务记录失败");
    }

    public Optional<AdaptiveTaskRun> taskRun(String taskKey) {
        return one("SELECT * FROM adaptive_task_run WHERE task_key=?", taskKey, this::taskRun);
    }

    public List<AdaptiveTaskRun> taskRuns(String profileId) {
        return many("SELECT * FROM adaptive_task_run WHERE profile_id=? ORDER BY task_key",
                profile(profileId), this::taskRun);
    }

    // ------------------------------------------------------------------
    // 数据集快照元数据（完整载荷由 AnalysisDatasetSnapshotStorage 负责）
    // ------------------------------------------------------------------

    public void saveDatasetSnapshot(String planName, String planUuid, String datasetVersion,
                                    String signature, String countsJson, String metricsJson) {
        new AnalysisDatasetSnapshotStorage().save(planName, planUuid, datasetVersion, signature,
                countsJson, metricsJson);
    }

    // ------------------------------------------------------------------
    // 行映射
    // ------------------------------------------------------------------

    private GoalState goal(ResultSet rs) throws SQLException {
        int revision = rs.getInt("revision");
        int goalVersion = rs.getInt("goal_version");
        if (rs.wasNull() || goalVersion > 0) {
            revision = goalVersion > 0 ? goalVersion : revision;
        }
        return new GoalState(rs.getString("id"), rs.getString("profile_id"), rs.getString("goal_type"),
                rs.getString("target_metric_id"), rs.getString("target_direction"),
                rs.getString("target_scope"), doubleOrNull(rs, "target_value"),
                rs.getInt("horizon_weeks"), rs.getString("constraints_json"), rs.getInt("priority"),
                rs.getString("confidence"), rs.getString("state"), revision,
                rs.getString("created_at"), rs.getString("updated_at"),
                rs.getString("target_unit"), doubleOrNull(rs, "target_range_low"),
                doubleOrNull(rs, "target_range_high"), doubleOrNull(rs, "min_meaningful_change"),
                rs.getString("achievement_state"), rs.getString("achieved_at"));
    }

    private PersonalBaseline baseline(ResultSet rs) throws SQLException {
        return new PersonalBaseline(rs.getString("id"), rs.getString("profile_id"),
                rs.getString("exercise_id"), rs.getString("metric_id"), doubleOrNull(rs, "value"),
                rs.getString("unit"), rs.getString("window_start"), rs.getString("window_end"),
                rs.getInt("sample_count"), rs.getInt("effective_set_count"), rs.getString("method"),
                rs.getString("algorithm_version"), rs.getString("completeness"),
                list(rs.getString("limitations_json")), rs.getString("valid_until"),
                list(rs.getString("source_evidence_json")), rs.getString("created_at"),
                rs.getString("goal_id"), intOrNull(rs, "goal_revision"), rs.getString("dataset_version"));
    }

    private AdaptivePolicy policy(ResultSet rs) throws SQLException {
        return new AdaptivePolicy(rs.getString("id"), rs.getString("profile_id"), rs.getString("version"),
                rs.getString("goal_type"), list(rs.getString("allowed_actions_json")),
                rs.getString("guardrails_json"), rs.getDouble("max_change_per_cycle"),
                rs.getInt("min_cooldown_days"), rs.getString("required_confidence"),
                rs.getInt("enabled") != 0, rs.getString("created_at"),
                rs.getInt("evaluation_window_days"));
    }

    private DecisionEvent decision(ResultSet rs) throws SQLException {
        DecisionBasis basis = new DecisionBasis(rs.getString("metric_id"), doubleOrNull(rs, "metric_value"),
                rs.getString("metric_unit"), rs.getString("metric_window"),
                doubleOrNull(rs, "baseline_value"), rs.getString("dataset_version"),
                rs.getString("confidence"), rs.getString("rationale"),
                list(rs.getString("evidence_json")), intOrNull(rs, "goal_revision"),
                rs.getString("policy_params_json"), rs.getString("suggested_direction"),
                rs.getString("metric_scope"));
        return new DecisionEvent(rs.getString("id"), rs.getString("profile_id"),
                rs.getString("goal_id"), rs.getString("baseline_id"),
                list(rs.getString("finding_ids_json")), rs.getString("action"),
                rs.getString("proposed_change_json"), list(rs.getString("reason_codes_json")),
                rs.getString("policy_version"), rs.getString("algorithm_version"),
                rs.getString("actor"), intOrNull(rs, "before_revision"),
                intOrNull(rs, "after_revision"), rs.getString("created_at"), basis);
    }

    private OutcomeEvaluation outcome(ResultSet rs) throws SQLException {
        OutcomePlan plan = new OutcomePlan(intOrNull(rs, "goal_revision"),
                doubleOrNull(rs, "expected_target_value"), doubleOrNull(rs, "expected_range_low"),
                doubleOrNull(rs, "expected_range_high"), doubleOrNull(rs, "min_meaningful_change"),
                doubleOrNull(rs, "baseline_value"), rs.getString("dataset_version"),
                rs.getString("execution_state"), rs.getString("observed_window_start"),
                rs.getString("observed_window_end"), rs.getString("evaluated_at"),
                list(rs.getString("evidence_json")), rs.getString("policy_version"),
                rs.getString("expected_scope"), rs.getString("decision_at"),
                rs.getString("applied_at"), rs.getString("executed_at"),
                rs.getString("execution_deadline"));
        return new OutcomeEvaluation(rs.getString("id"), rs.getString("profile_id"),
                rs.getString("decision_id"), rs.getString("goal_id"), rs.getString("expected_metric"),
                rs.getString("expected_direction"), doubleOrNull(rs, "expected_magnitude"),
                rs.getString("follow_up_start"), rs.getString("follow_up_end"),
                doubleOrNull(rs, "observed_value"), rs.getString("observed_at"),
                rs.getString("status"), list(rs.getString("confounders_json")),
                rs.getString("completeness"), rs.getString("conclusion"),
                list(rs.getString("limitations_json")), rs.getString("created_at"), plan,
                doubleOrNull(rs, "intervention_delta"), rs.getString("goal_achievement"),
                rs.getString("observation_source"));
    }

    private AdaptiveTaskRun taskRun(ResultSet rs) throws SQLException {
        return new AdaptiveTaskRun(rs.getString("task_key"), rs.getString("profile_id"),
                rs.getString("status"), rs.getInt("attempts"), rs.getString("last_started_at"),
                rs.getString("last_finished_at"), rs.getString("last_success_at"),
                rs.getString("last_error"), rs.getString("detail_json"));
    }

    // ------------------------------------------------------------------
    // 查询辅助
    // ------------------------------------------------------------------

    private <T> Optional<T> one(String sql, String first, RowMapper<T> mapper) {
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, first);
            List<T> values = map(ps, mapper);
            return values.isEmpty() ? Optional.empty() : Optional.of(values.get(0));
        } catch (SQLException e) {
            throw new StorageException("读取自适应数据失败", e);
        }
    }

    private <T> Optional<T> one(String sql, String first, String second, RowMapper<T> mapper) {
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, first);
            ps.setString(2, second);
            List<T> values = map(ps, mapper);
            return values.isEmpty() ? Optional.empty() : Optional.of(values.get(0));
        } catch (SQLException e) {
            throw new StorageException("读取自适应数据失败", e);
        }
    }

    private <T> Optional<T> one(String sql, String first, String second, String third,
                               RowMapper<T> mapper) {
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, first);
            ps.setString(2, second);
            ps.setString(3, third);
            List<T> values = map(ps, mapper);
            return values.isEmpty() ? Optional.empty() : Optional.of(values.get(0));
        } catch (SQLException e) {
            throw new StorageException("读取自适应数据失败", e);
        }
    }

    private <T> List<T> many(String sql, String first, RowMapper<T> mapper) {
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, first);
            return map(ps, mapper);
        } catch (SQLException e) {
            throw new StorageException("读取自适应数据失败", e);
        }
    }

    private <T> List<T> many(String sql, String first, String second, RowMapper<T> mapper) {
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, first);
            ps.setString(2, second);
            return map(ps, mapper);
        } catch (SQLException e) {
            throw new StorageException("读取自适应数据失败", e);
        }
    }

    private <T> List<T> many(String sql, String first, int limit, RowMapper<T> mapper) {
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, first);
            ps.setInt(2, limit);
            return map(ps, mapper);
        } catch (SQLException e) {
            throw new StorageException("读取自适应数据失败", e);
        }
    }

    private <T> List<T> many(String sql, String first, String second, int limit, RowMapper<T> mapper) {
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, first);
            ps.setString(2, second);
            ps.setInt(3, limit);
            return map(ps, mapper);
        } catch (SQLException e) {
            throw new StorageException("读取自适应数据失败", e);
        }
    }

    private <T> List<T> map(PreparedStatement ps, RowMapper<T> mapper) throws SQLException {
        List<T> values = new ArrayList<>();
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                values.add(mapper.map(rs));
            }
        }
        return values;
    }

    private static String profile(String value) {
        return value == null || value.isBlank() ? DEFAULT_PROFILE : value;
    }

    private static String jsonList(List<String> values) {
        return JsonText.stringArray(values == null ? List.of() : values);
    }

    private static List<String> list(String json) {
        List<String> values = new ArrayList<>();
        if (json == null || json.isBlank()) return values;
        try {
            for (Object value : SimpleJson.asArray(SimpleJson.parse(json))) {
                if (value != null) values.add(String.valueOf(value));
            }
        } catch (RuntimeException ignored) {
            // 损坏的 JSON 按空处理，不伪造元素
        }
        return values;
    }

    private static void setDouble(PreparedStatement ps, int index, Double value) throws SQLException {
        if (value == null) ps.setNull(index, java.sql.Types.REAL);
        else ps.setDouble(index, value);
    }

    private static void setInt(PreparedStatement ps, int index, Integer value) throws SQLException {
        if (value == null) ps.setNull(index, java.sql.Types.INTEGER);
        else ps.setInt(index, value);
    }

    private static Double doubleOrNull(ResultSet rs, String column) throws SQLException {
        double value = rs.getDouble(column);
        return rs.wasNull() ? null : value;
    }

    private static Integer intOrNull(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }

    @FunctionalInterface
    private interface RowMapper<T> {
        T map(ResultSet rs) throws SQLException;
    }
}
