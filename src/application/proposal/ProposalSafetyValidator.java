package application.proposal;

import intelligence.RecommendationParameter;
import storage.Database;
import storage.StorageException;
import util.SimpleJson;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 自适应提案安全校验（3.3 硬化 D1-D3）：只读 SQL，绝不写业务表。
 *
 * <p>校验顺序与 {@code docs/3.3_Hardening_实现契约.md} §4.3 一致：决策存在且可提案、
 * 目标 ACTIVE 且 revision 三方一致（目标 goal_version / 决策 goal_revision / 提案 basis）、
 * 决策不超过 14 天、证据可追溯、同一决策没有活动提案（REVERSAL 除外）、
 * 策略启用且允许 PROPOSE_CHANGE、护栏 JSON 可解析、置信达标、变化幅度与建议方向匹配。</p>
 *
 * <p>fail-closed：护栏/白名单 JSON 损坏、置信未知、目标版本缺失都按拒绝处理；
 * 校验器自身存储异常抛 {@link StorageException}，不假装通过。</p>
 */
public final class ProposalSafetyValidator {

    public static final int MAX_DECISION_AGE_DAYS = 14;

    public static final String ACTION_PROPOSE = "PROPOSE_CHANGE";
    public static final String ORIGIN_REVERSAL = "REVERSAL";

    public static final String NOT_FOUND = "NOT_FOUND";
    public static final String DECISION_NOT_PROPOSABLE = "DECISION_NOT_PROPOSABLE";
    public static final String STALE_DECISION = "STALE_DECISION";
    public static final String GOAL_NOT_ACTIVE = "GOAL_NOT_ACTIVE";
    public static final String GOAL_REVISION_STALE = "GOAL_REVISION_STALE";
    public static final String EVIDENCE_MISSING = "EVIDENCE_MISSING";
    public static final String DUPLICATE_ACTIVE_PROPOSAL = "DUPLICATE_ACTIVE_PROPOSAL";
    public static final String POLICY_DISALLOWS_CHANGE = "POLICY_DISALLOWS_CHANGE";
    public static final String CONFIDENCE_TOO_LOW = "CONFIDENCE_TOO_LOW";
    public static final String GUARDRAIL_MALFORMED = "GUARDRAIL_MALFORMED";
    public static final String CHANGE_LIMIT_EXCEEDED = "CHANGE_LIMIT_EXCEEDED";
    public static final String DIRECTION_MISMATCH = "DIRECTION_MISMATCH";
    public static final String PAIN_FLAG_PRESENT = "PAIN_FLAG_PRESENT";
    public static final String RECOMMENDATION_NOT_ACTIVE = "RECOMMENDATION_NOT_ACTIVE";
    public static final String RECOMMENDATION_EXPIRED = "RECOMMENDATION_EXPIRED";
    public static final String RECOMMENDATION_SUBJECT_MISMATCH = "RECOMMENDATION_SUBJECT_MISMATCH";
    public static final String LOAD_SUGGESTION_MISSING = "LOAD_SUGGESTION_MISSING";
    public static final String LOAD_SUGGESTION_MISMATCH = "LOAD_SUGGESTION_MISMATCH";
    public static final String TARGET_SCOPE_MISMATCH = "TARGET_SCOPE_MISMATCH";
    public static final String LOAD_OUT_OF_RANGE = "LOAD_OUT_OF_RANGE";
    public static final String RECOMMENDATION_PARAMETER_MISSING = "RECOMMENDATION_PARAMETER_MISSING";
    public static final String RECOMMENDATION_PARAMETER_MISMATCH = "RECOMMENDATION_PARAMETER_MISMATCH";

    private static final String STATE_AWAITING = "AWAITING_CONFIRMATION";
    private static final String STATE_APPLIED = "APPLIED";

    /** 校验结论；reasonCode 是稳定大写下划线码，message 给用户/日志看。 */
    public record GateResult(boolean allowed, String reasonCode, String message) {
        public static GateResult allow() {
            return new GateResult(true, "", "");
        }

        public static GateResult reject(String reasonCode, String message) {
            return new GateResult(false, reasonCode == null ? "" : reasonCode, message == null ? "" : message);
        }
    }

    private record DecisionRow(String id, String profileId, String goalId, String action,
                               String confidence, String direction, Integer goalRevision,
                               String evidenceJson, String findingIdsJson, String baselineId,
                               String policyVersion, String createdAt, String proposedJson) {
    }

    private record GoalRow(String id, String profileId, String state, int goalVersion, String goalType,
                           String constraintsJson, String targetScope) {
    }

    /** 护栏里的具体数值限制（0 表示未设置该限制）。 */
    private record GuardrailLimits(double maxWeightIncreasePct, double maxWeightIncreaseKg,
                                   List<String> painFlags) {
        boolean hasPainFlag(List<String> flags) {
            if (flags == null || flags.isEmpty() || painFlags.isEmpty()) {
                return false;
            }
            for (String flag : flags) {
                if (flag != null && painFlags.contains(flag.trim().toLowerCase(Locale.ROOT))) {
                    return true;
                }
            }
            return false;
        }
    }

    private record PolicyRow(String id, String version, String goalType, String allowedActionsJson,
                             String guardrailsJson, double maxChangePerCycle,
                             String requiredConfidence) {
    }

    /**
     * 校验一次「日程重量调整」提案是否有资格创建。
     *
     * @param origin 提案来源；{@code REVERSAL} 跳过「同决策重复提案」「方向」「变化上限」，
     *               其他校验（决策/目标/revision/证据/策略/护栏/置信）照常执行
     */
    public GateResult check(String decisionId, String goalId, int goalRevision,
                            List<String> evidenceRefs, String policyVersion, String origin,
                            double fromWeightKg, double toWeightKg,
                            String workoutUuid, String exerciseName) {
        if (decisionId == null || decisionId.isBlank()) {
            return GateResult.reject(NOT_FOUND, "缺少决策 id，不能创建自适应提案");
        }
        boolean reversal = ORIGIN_REVERSAL.equals(normalize(origin));
        try (Connection connection = Database.getConnection()) {
            DecisionRow decision = loadDecision(connection, decisionId.trim());
            if (decision == null) {
                return GateResult.reject(NOT_FOUND, "决策不存在：" + decisionId);
            }
            if (!ACTION_PROPOSE.equals(normalize(decision.action()))) {
                return GateResult.reject(DECISION_NOT_PROPOSABLE,
                        "决策动作不是 " + ACTION_PROPOSE + "：" + decision.action());
            }
            if (decision.goalId() == null || decision.goalId().isBlank()
                    || !decision.goalId().equals(goalId == null ? "" : goalId.trim())) {
                return GateResult.reject(DECISION_NOT_PROPOSABLE, "决策与目标不匹配");
            }
            GoalRow goal = loadGoal(connection, decision.goalId());
            if (goal == null) {
                return GateResult.reject(NOT_FOUND, "目标不存在：" + decision.goalId());
            }
            if (!goal.profileId().equals(decision.profileId())) {
                return GateResult.reject(DECISION_NOT_PROPOSABLE, "决策与目标不属于同一 profile");
            }
            if (!"ACTIVE".equals(normalize(goal.state()))) {
                return GateResult.reject(GOAL_NOT_ACTIVE, "目标当前不是 ACTIVE：" + goal.state());
            }
            if (!revisionMatches(goal.goalVersion(), decision.goalRevision(), goalRevision)) {
                return GateResult.reject(GOAL_REVISION_STALE,
                        "目标 revision 已过期（目标 " + goal.goalVersion() + "，决策 "
                                + decision.goalRevision() + "，提案 " + goalRevision + "）");
            }
            if (!hasEvidence(evidenceRefs)) {
                return GateResult.reject(EVIDENCE_MISSING, "决策与提案都没有可追溯证据，拒绝创建提案");
            }
            if (isStale(decision.createdAt())) {
                return GateResult.reject(STALE_DECISION,
                        "决策创建已超过 " + MAX_DECISION_AGE_DAYS + " 天，请重新生成决策");
            }
            if (!reversal && hasActiveProposal(connection, decision.id())) {
                return GateResult.reject(DUPLICATE_ACTIVE_PROPOSAL,
                        "同一决策已有待确认/已应用的提案，请先处理旧提案");
            }
            String wantedVersion = policyVersion == null || policyVersion.isBlank()
                    ? decision.policyVersion() : policyVersion.trim();
            PolicyRow policy = loadPolicy(connection, decision.profileId(), goal.goalType(), wantedVersion);
            if (policy == null) {
                return GateResult.reject(POLICY_DISALLOWS_CHANGE,
                        "没有启用且版本匹配的自适应策略");
            }
            if (!allowsPropose(policy.allowedActionsJson())) {
                return GateResult.reject(POLICY_DISALLOWS_CHANGE,
                        "策略白名单不允许 " + ACTION_PROPOSE);
            }
            if (!guardrailsValid(policy.guardrailsJson())) {
                return GateResult.reject(GUARDRAIL_MALFORMED, "策略护栏 JSON 损坏，拒绝任何变化");
            }
            GuardrailLimits limits = guardrailLimits(policy.guardrailsJson());
            if (limits.hasPainFlag(goalPainFlags(goal.constraintsJson()))) {
                return GateResult.reject(PAIN_FLAG_PRESENT,
                        "目标约束存在疼痛/伤病旗标，策略拒绝自动变化");
            }
            if (!reversal) {
                double delta = Math.abs(toWeightKg - fromWeightKg);
                if (limits.maxWeightIncreaseKg() > 0 && delta > limits.maxWeightIncreaseKg() + 1e-9) {
                    return GateResult.reject(CHANGE_LIMIT_EXCEEDED,
                            "变化幅度 " + delta + " kg 超过护栏上限 "
                                    + limits.maxWeightIncreaseKg() + " kg");
                }
                if (limits.maxWeightIncreasePct() > 0 && fromWeightKg > 0
                        && delta / fromWeightKg > limits.maxWeightIncreasePct() / 100.0 + 1e-9) {
                    return GateResult.reject(CHANGE_LIMIT_EXCEEDED,
                            "变化比例超过护栏上限 " + limits.maxWeightIncreasePct() + "%");
                }
            }
            if (confidenceRank(decision.confidence()) < requiredRank(policy.requiredConfidence())) {
                return GateResult.reject(CONFIDENCE_TOO_LOW,
                        "决策置信 " + safe(decision.confidence()) + " 低于策略要求 "
                                + safe(policy.requiredConfidence()));
            }
            if (!reversal) {
                if (!(policy.maxChangePerCycle() > 0)) {
                    return GateResult.reject(POLICY_DISALLOWS_CHANGE,
                            "策略 max_change_per_cycle<=0，视为禁止变化");
                }
                if (!withinChangeLimit(fromWeightKg, toWeightKg, policy.maxChangePerCycle())) {
                    return GateResult.reject(CHANGE_LIMIT_EXCEEDED,
                            "变化幅度超过策略上限 " + policy.maxChangePerCycle());
                }
                if (!directionMatches(decision.direction(), fromWeightKg, toWeightKg)) {
                    return GateResult.reject(DIRECTION_MISMATCH,
                            "提案方向与决策建议方向不一致（" + safe(decision.direction()) + "）");
                }
                GateResult binding = checkLoadSuggestion(connection, decision, goal,
                        workoutUuid, exerciseName, fromWeightKg, toWeightKg);
                if (!binding.allowed()) {
                    return binding;
                }
            }
            return GateResult.allow();
        } catch (SQLException e) {
            throw new StorageException("提案安全校验读取失败", e);
        }
    }

    /**
     * P0-2/P0-3：提案必须绑定决策时的专业负荷建议——目标动作、日程、允许范围一致。
     * 决策 JSON 缺少可执行建议时 fail-closed，旧决策不能生成新提案。
     */
    private static GateResult checkLoadSuggestion(Connection connection, DecisionRow decision,
                                                   GoalRow goal, String workoutUuid,
                                                   String exerciseName, double fromWeightKg,
                                                   double toWeightKg) throws SQLException {
        Map<String, Object> proposed;
        try {
            proposed = SimpleJson.asObject(SimpleJson.parse(decision.proposedJson()));
        } catch (RuntimeException e) {
            return GateResult.reject(LOAD_SUGGESTION_MISSING,
                    "决策正文损坏，无法核对专业负荷建议");
        }
        Object raw = proposed.get("loadSuggestion");
        if (!(raw instanceof Map<?, ?>)) {
            return GateResult.reject(LOAD_SUGGESTION_MISSING,
                    "决策没有专业负荷建议（loadSuggestion），不能生成提案");
        }
        Map<String, Object> suggestion = SimpleJson.asObject(raw);
        if (!"ACTIONABLE".equals(normalize(SimpleJson.string(suggestion, "status")))) {
            return GateResult.reject(LOAD_SUGGESTION_MISSING,
                    "决策负荷建议不可执行：" + safe(SimpleJson.string(suggestion, "status")));
        }
        String targetScope = goal.targetScope() == null ? "" : goal.targetScope().trim();
        if (targetScope.isBlank() || !targetScope.equalsIgnoreCase(safe(exerciseName))) {
            return GateResult.reject(TARGET_SCOPE_MISMATCH,
                    "提案动作必须绑定目标动作：目标=" + safe(targetScope)
                            + "，提案=" + safe(exerciseName));
        }
        String suggestedExercise = SimpleJson.string(suggestion, "exerciseName");
        if (suggestedExercise == null || !suggestedExercise.equalsIgnoreCase(safe(exerciseName))) {
            return GateResult.reject(LOAD_SUGGESTION_MISMATCH,
                    "提案动作与决策负荷建议不一致");
        }
        String suggestedWorkout = SimpleJson.string(suggestion, "workoutUuid");
        if (suggestedWorkout == null || !suggestedWorkout.equals(safe(workoutUuid))) {
            return GateResult.reject(LOAD_SUGGESTION_MISMATCH,
                    "提案日程与决策负荷建议不一致");
        }
        String suggestedPlan = SimpleJson.string(suggestion, "planName");
        if (suggestedPlan != null && !suggestedPlan.isBlank()) {
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT plan_name FROM planned_workout WHERE uuid = ?")) {
                ps.setString(1, safe(workoutUuid));
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next() || !suggestedPlan.equals(rs.getString(1))) {
                        return GateResult.reject(LOAD_SUGGESTION_MISMATCH,
                                "提案日程不属于决策计划");
                    }
                }
            }
        }
        double from = SimpleJson.number(suggestion, "fromWeightKg", Double.NaN);
        double min = SimpleJson.number(suggestion, "allowedMinWeightKg", Double.NaN);
        double max = SimpleJson.number(suggestion, "allowedMaxWeightKg", Double.NaN);
        if (!Double.isFinite(from) || !Double.isFinite(min) || !Double.isFinite(max) || min > max) {
            return GateResult.reject(LOAD_SUGGESTION_MISSING,
                    "决策负荷建议缺少有效允许范围");
        }
        if (Math.abs(from - fromWeightKg) > 1e-6) {
            return GateResult.reject(LOAD_SUGGESTION_MISMATCH,
                    "提案当前重量与决策建议不一致");
        }
        if (toWeightKg < min - 1e-9 || toWeightKg > max + 1e-9) {
            return GateResult.reject(LOAD_OUT_OF_RANGE,
                    "提案目标 " + toWeightKg + " kg 不在建议允许范围 ["
                            + min + ", " + max + "] kg 内");
        }
        return GateResult.allow();
    }

    /**
     * 非自适应路径（建议/Agent）的专业依据校验：必须回读到真实 recommendation 行。
     *
     * <p>要求：建议存在且 ACTIVE/未过期、证据非空、subjectId 与「日程 uuid|动作名」一致。
     * 这样任何“随便拿最新事件/任意参数”创建的提案都会被拒绝。</p>
     */
    public GateResult checkRecommendation(String recommendationId, String workoutUuid,
                                          String exerciseName, double fromWeightKg,
                                          double toWeightKg) {
        if (recommendationId == null || recommendationId.isBlank()) {
            return GateResult.reject(EVIDENCE_MISSING,
                    "提案缺少 recommendationId，不允许无专业依据创建调整处方");
        }
        if (workoutUuid == null || workoutUuid.isBlank()
                || exerciseName == null || exerciseName.isBlank()) {
            return GateResult.reject(DECISION_NOT_PROPOSABLE, "提案缺少日程/动作，无法核对建议主题");
        }
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     "SELECT status, payload_json FROM recommendation WHERE id = ?")) {
            ps.setString(1, recommendationId.trim());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return GateResult.reject(NOT_FOUND, "专业建议不存在：" + recommendationId);
                }
                String status = normalize(rs.getString("status"));
                if (!"ACTIVE".equals(status)) {
                    return GateResult.reject(RECOMMENDATION_NOT_ACTIVE,
                            "专业建议状态不是 ACTIVE：" + status);
                }
                Map<String, Object> payload;
                try {
                    payload = SimpleJson.asObject(SimpleJson.parse(rs.getString("payload_json")));
                } catch (RuntimeException e) {
                    return GateResult.reject(EVIDENCE_MISSING, "专业建议载荷损坏，不能作为提案依据");
                }
                String expiresAt = SimpleJson.string(payload, "expiresAt");
                if (expiresAt != null && !expiresAt.isBlank()) {
                    try {
                        if (Instant.parse(expiresAt.trim()).isBefore(Instant.now())) {
                            return GateResult.reject(RECOMMENDATION_EXPIRED,
                                    "专业建议已过期：" + expiresAt);
                        }
                    } catch (DateTimeParseException e) {
                        return GateResult.reject(EVIDENCE_MISSING,
                                "专业建议有效期无法解析，按不可依据处理");
                    }
                }
                List<String> evidence = new ArrayList<>();
                for (Object item : SimpleJson.asArray(payload.get("evidenceRefs"))) {
                    if (item != null && !String.valueOf(item).isBlank()) {
                        evidence.add(String.valueOf(item));
                    }
                }
                if (evidence.isEmpty()) {
                    return GateResult.reject(EVIDENCE_MISSING,
                            "专业建议没有可追溯证据，不能作为提案依据");
                }
                String subject = SimpleJson.string(payload, "subjectId");
                String expectedSubject = workoutUuid.trim() + "|" + exerciseName.trim();
                if (subject == null || !expectedSubject.equals(subject.trim())) {
                    return GateResult.reject(RECOMMENDATION_SUBJECT_MISMATCH,
                            "专业建议主题与提案日程/动作不一致（建议 " + safe(subject)
                                    + "，提案 " + expectedSubject + "）");
                }
                if (fromWeightKg <= 0 || toWeightKg <= 0) {
                    return GateResult.reject(DECISION_NOT_PROPOSABLE, "重量必须为正数");
                }
                RecommendationParameter parameter;
                try {
                    Object rawParameter = payload.get("parameter");
                    parameter = rawParameter instanceof Map<?, ?>
                            ? RecommendationParameter.fromMap(SimpleJson.asObject(rawParameter))
                            : null;
                } catch (RuntimeException e) {
                    parameter = null;
                }
                if (parameter == null) {
                    return GateResult.reject(RECOMMENDATION_PARAMETER_MISSING,
                            "专业建议缺少具体参数/允许范围，必须重新生成");
                }
                if (!parameter.exerciseName().equalsIgnoreCase(exerciseName.trim())) {
                    return GateResult.reject(RECOMMENDATION_PARAMETER_MISMATCH,
                            "专业建议参数动作与提案不一致");
                }
                if (Math.abs(parameter.fromWeightKg() - fromWeightKg) > 1e-6) {
                    return GateResult.reject(RECOMMENDATION_PARAMETER_MISMATCH,
                            "专业建议当前重量与提案不一致");
                }
                if (!parameter.contains(toWeightKg)) {
                    return GateResult.reject(LOAD_OUT_OF_RANGE,
                            "提案目标 " + toWeightKg + " kg 不在建议允许范围 ["
                                    + parameter.minWeightKg() + ", " + parameter.maxWeightKg()
                                    + "] kg 内");
                }
                return GateResult.allow();
            }
        } catch (SQLException e) {
            throw new StorageException("建议提案安全校验读取失败", e);
        }
    }

    private static DecisionRow loadDecision(Connection connection, String id) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT id, profile_id, goal_id, action, confidence, suggested_direction,"
                        + " goal_revision, evidence_json, finding_ids_json, baseline_id,"
                        + " policy_version, created_at, proposed_change_json"
                        + " FROM decision_event WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                int revision = rs.getInt("goal_revision");
                return new DecisionRow(rs.getString("id"), rs.getString("profile_id"),
                        rs.getString("goal_id"), rs.getString("action"),
                        rs.getString("confidence"), rs.getString("suggested_direction"),
                        rs.wasNull() ? null : revision,
                        rs.getString("evidence_json"), rs.getString("finding_ids_json"),
                        rs.getString("baseline_id"), rs.getString("policy_version"),
                        rs.getString("created_at"), rs.getString("proposed_change_json"));
            }
        }
    }

    private static GoalRow loadGoal(Connection connection, String id) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT id, profile_id, state, goal_version, revision, goal_type, constraints_json,"
                        + " target_scope FROM adaptive_goal WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                int goalVersion = rs.getInt("goal_version");
                if (rs.wasNull() || goalVersion < 1) {
                    goalVersion = rs.getInt("revision");
                }
                return new GoalRow(rs.getString("id"), rs.getString("profile_id"),
                        rs.getString("state"), goalVersion, rs.getString("goal_type"),
                        rs.getString("constraints_json"), rs.getString("target_scope"));
            }
        }
    }

    private static PolicyRow loadPolicy(Connection connection, String profileId, String goalType,
                                        String version) throws SQLException {
        boolean byVersion = version != null && !version.isBlank();
        String sql = "SELECT id, version, goal_type, allowed_actions_json, guardrails_json,"
                + " max_change_per_cycle, required_confidence FROM adaptive_policy"
                + " WHERE profile_id = ? AND goal_type = ? AND enabled = 1"
                + (byVersion ? " AND version = ?" : "")
                + " ORDER BY created_at DESC LIMIT 1";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            int i = 1;
            ps.setString(i++, profileId == null ? "" : profileId);
            ps.setString(i++, goalType == null ? "" : goalType.trim().toUpperCase(Locale.ROOT));
            if (byVersion) {
                ps.setString(i, version);
            }
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new PolicyRow(rs.getString("id"), rs.getString("version"),
                        rs.getString("goal_type"), rs.getString("allowed_actions_json"),
                        rs.getString("guardrails_json"), rs.getDouble("max_change_per_cycle"),
                        rs.getString("required_confidence"));
            }
        }
    }

    private static boolean hasActiveProposal(Connection connection, String decisionId) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT COUNT(*) FROM action_proposal WHERE decision_id = ? AND state IN (?, ?)")) {
            ps.setString(1, decisionId);
            ps.setString(2, STATE_AWAITING);
            ps.setString(3, STATE_APPLIED);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getInt(1) > 0;
            }
        }
    }

    private static boolean revisionMatches(int goalVersion, Integer decisionRevision, int basisRevision) {
        return goalVersion > 0 && decisionRevision != null && decisionRevision == goalVersion
                && basisRevision == goalVersion;
    }

    /**
     * 提案必须携带显式证据引用（D1）。不再用“决策里可能存在的基线/证据”兜底：
     * 反向提案等所有非 legacy 路径都要把当时证据显式带进 basis，避免空证据提案。
     */
    private static boolean hasEvidence(List<String> evidenceRefs) {
        return evidenceRefs != null
                && evidenceRefs.stream().anyMatch(item -> item != null && !item.isBlank());
    }

    private static boolean jsonArrayHasItems(String json) {
        if (json == null || json.isBlank()) {
            return false;
        }
        try {
            return !SimpleJson.asArray(SimpleJson.parse(json)).isEmpty();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean isStale(String createdAt) {
        if (createdAt == null || createdAt.isBlank()) {
            return true;
        }
        try {
            Instant created = Instant.parse(createdAt.trim());
            return created.isBefore(Instant.now().minus(Duration.ofDays(MAX_DECISION_AGE_DAYS)));
        } catch (DateTimeParseException e) {
            return true;
        }
    }

    /** 解析护栏数值限制；损坏由 guardrailsValid 先行拒绝。 */
    private static GuardrailLimits guardrailLimits(String guardrailsJson) {
        try {
            Map<String, Object> map = SimpleJson.asObject(SimpleJson.parse(guardrailsJson));
            double maxPct = SimpleJson.number(map, "maxWeightIncreasePct", 0);
            double maxKg = SimpleJson.number(map, "maxWeightIncreaseKg", 0);
            List<String> painFlags = new ArrayList<>();
            for (Object item : SimpleJson.asArray(map.get("painFlags"))) {
                if (item != null && !String.valueOf(item).isBlank()) {
                    painFlags.add(String.valueOf(item).trim().toLowerCase(Locale.ROOT));
                }
            }
            return new GuardrailLimits(Math.max(0, maxPct), Math.max(0, maxKg), List.copyOf(painFlags));
        } catch (RuntimeException e) {
            return new GuardrailLimits(0, 0, List.of());
        }
    }

    private static List<String> goalPainFlags(String constraintsJson) {
        if (constraintsJson == null || constraintsJson.isBlank()) {
            return List.of();
        }
        try {
            Map<String, Object> map = SimpleJson.asObject(SimpleJson.parse(constraintsJson));
            List<String> flags = new ArrayList<>();
            for (Object item : SimpleJson.asArray(map.get("painFlags"))) {
                if (item != null) {
                    flags.add(String.valueOf(item).trim().toLowerCase(Locale.ROOT));
                }
            }
            return flags;
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    private static boolean allowsPropose(String allowedActionsJson) {
        try {
            for (Object item : SimpleJson.asArray(SimpleJson.parse(allowedActionsJson))) {
                if (item != null && ACTION_PROPOSE.equals(normalize(String.valueOf(item)))) {
                    return true;
                }
            }
        } catch (RuntimeException e) {
            return false;
        }
        return false;
    }

    private static boolean guardrailsValid(String guardrailsJson) {
        if (guardrailsJson == null || guardrailsJson.isBlank()) {
            return false;
        }
        try {
            Object parsed = SimpleJson.parse(guardrailsJson);
            return parsed instanceof Map<?, ?>;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean withinChangeLimit(double fromWeightKg, double toWeightKg, double maxChange) {
        if (!Double.isFinite(fromWeightKg) || !Double.isFinite(toWeightKg) || maxChange <= 0) {
            return false;
        }
        if (fromWeightKg <= 0) {
            // 自重/未知基线无法计算相对变化；只有完全不变才不需要比例校验（方向校验仍会拒绝）。
            return Math.abs(toWeightKg - fromWeightKg) <= 1e-9;
        }
        return Math.abs(toWeightKg - fromWeightKg) / fromWeightKg <= maxChange + 1e-9;
    }

    private static boolean directionMatches(String suggestedDirection, double fromWeightKg, double toWeightKg) {
        String direction = normalize(suggestedDirection);
        if ("UP".equals(direction)) {
            return toWeightKg > fromWeightKg;
        }
        if ("DOWN".equals(direction)) {
            return toWeightKg < fromWeightKg;
        }
        return false;
    }

    /** 置信档：LOW(1) < MODERATE(2) < HIGH(3)；未知按 LOW，别名按契约映射。 */
    public static int confidenceRank(String value) {
        return switch (normalize(value)) {
            case "HIGH" -> 3;
            case "MODERATE", "STEADY" -> 2;
            case "LOW", "NONE", "UNKNOWN", "PARTIAL" -> 1;
            default -> 1;
        };
    }

    /** 策略要求置信未知时按 HIGH 处理（fail-closed）。 */
    private static int requiredRank(String value) {
        String normalized = normalize(value);
        return switch (normalized) {
            case "HIGH" -> 3;
            case "MODERATE", "STEADY" -> 2;
            case "LOW", "NONE", "UNKNOWN", "PARTIAL" -> 1;
            default -> 3;
        };
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
    }

    private static String safe(String value) {
        return value == null || value.isBlank() ? "UNKNOWN" : value.trim();
    }
}
