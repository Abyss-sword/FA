package application;

import application.proposal.ProposalSafetyValidator;
import intelligence.JsonText;
import intelligence.Recommendation;
import intelligence.RecommendationStatus;
import storage.AuditStorage;
import storage.Database;
import storage.ProposalStorage;
import storage.StorageException;
import util.AppLog;
import util.SimpleJson;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * M2 提案服务（AG-02 的 M2 前置）：创建「日程重量调整」提案、用户确认后单事务应用、拒绝不写业务数据。
 *
 * <p>状态机：AWAITING_CONFIRMATION → APPLIED / REJECTED / CONFLICT。
 * 应用时校验 planned_workout.revision，更新未来日程处方（prescription_json 与 planned_workout_exercise），
 * 递增 revision，写 audit_event，并把关联建议标记 ACCEPTED；全部在同一 SQLite 事务内完成。
 * 历史会话/已完成训练不在本服务写路径内。</p>
 *
 * <p>3.3 硬化（D1-D5）：带 {@link ProposalBasis} 的提案关联自适应决策/目标/证据，
 * 创建前经 {@link ProposalSafetyValidator} 只读校验；{@link #apply(String)} 返回结构化
 * {@link ApplyOutcome}，只有真正 APPLIED 才写 APPLY_PROPOSAL 审计；{@link #createReversal}
 * 生成独立待确认的反向提案，业务日程在用户确认前不变。</p>
 */
public final class ProposalService {

    public static final String KIND_SCHEDULE_WEIGHT = "SCHEDULE_WEIGHT_ADJUST";

    public static final String ORIGIN_ADAPTIVE_DECISION = "ADAPTIVE_DECISION";
    public static final String ORIGIN_REVERSAL = "REVERSAL";
    public static final String ORIGIN_RECOMMENDATION = "RECOMMENDATION";
    public static final String ORIGIN_LEGACY = "LEGACY";

    private static final Set<String> ORIGINS = Set.of(
            ORIGIN_ADAPTIVE_DECISION, ORIGIN_REVERSAL, ORIGIN_RECOMMENDATION, ORIGIN_LEGACY);

    private final ProposalStorage proposalStorage = new ProposalStorage();
    private final AuditStorage auditStorage = new AuditStorage();
    private final ProposalSafetyValidator safetyValidator = new ProposalSafetyValidator();

    /** 日程重量调整参数（写入 payload_json，保持 3.3 之前的字段结构，不掺入归属信息）。 */
    public record ScheduleAdjustment(String workoutUuid, String exerciseName, double fromWeightKg,
                                     double toWeightKg, long expectedRevision, String recommendationId) {
        public ScheduleAdjustment {
            if (workoutUuid == null || workoutUuid.isBlank()) {
                throw new IllegalArgumentException("workoutUuid 不能为空");
            }
            if (exerciseName == null || exerciseName.isBlank()) {
                throw new IllegalArgumentException("exerciseName 不能为空");
            }
            if (!Double.isFinite(fromWeightKg) || !Double.isFinite(toWeightKg)) {
                throw new IllegalArgumentException("重量必须是有限数值");
            }
            if (fromWeightKg < 0 || toWeightKg <= 0) {
                throw new IllegalArgumentException("重量必须非负且目标重量大于 0");
            }
        }

        public String toJson() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("kind", KIND_SCHEDULE_WEIGHT);
            map.put("workoutUuid", workoutUuid);
            map.put("exerciseName", exerciseName);
            map.put("fromWeightKg", fromWeightKg);
            map.put("toWeightKg", toWeightKg);
            map.put("expectedRevision", expectedRevision);
            map.put("recommendationId", recommendationId);
            return JsonLite.write(map);
        }

        public static ScheduleAdjustment fromJson(String json) {
            Map<String, Object> map = SimpleJson.asObject(SimpleJson.parse(json));
            String recommendationId = SimpleJson.string(map, "recommendationId");
            return new ScheduleAdjustment(SimpleJson.string(map, "workoutUuid"),
                    SimpleJson.string(map, "exerciseName"),
                    SimpleJson.number(map, "fromWeightKg", 0),
                    SimpleJson.number(map, "toWeightKg", 0),
                    (long) SimpleJson.number(map, "expectedRevision", 0),
                    recommendationId == null || recommendationId.isBlank() ? null : recommendationId);
        }
    }

    /**
     * 提案依据（3.3 硬化 D1-D3）：关联决策/建议、目标 revision、证据、策略版本与来源。
     *
     * <p>每一条新提案都必须有专业依据：自适应决策路径用 {@link #adaptive}，
     * 建议/Agent 路径用 {@link #recommendation}（校验器会回读 recommendation 行）。
     * 不再存在“无依据直接创建提案”的兼容旁路；旧 LEGACY 行只用于读历史。</p>
     */
    public record ProposalBasis(String decisionId, String goalId, int goalRevision,
                                List<String> evidenceRefs, String policyVersion, String rationale,
                                String origin, String parentProposalId) {
        public ProposalBasis {
            decisionId = trimToNull(decisionId);
            goalId = trimToNull(goalId);
            goalRevision = Math.max(0, goalRevision);
            evidenceRefs = evidenceRefs == null ? List.of() : evidenceRefs.stream()
                    .filter(item -> item != null && !item.isBlank())
                    .map(String::trim)
                    .toList();
            policyVersion = policyVersion == null ? "" : policyVersion.trim();
            rationale = rationale == null ? "" : rationale.trim();
            origin = normalizeOrigin(origin, decisionId);
            parentProposalId = trimToNull(parentProposalId);
        }

        /**
         * 建议/Agent 路径依据：必须绑定一条真实的 recommendation 行（含证据/有效期/主题）。
         * origin=RECOMMENDATION，不再使用历史 LEGACY 旁路。
         */
        public static ProposalBasis recommendation(String recommendationId) {
            String id = trimToNull(recommendationId);
            return new ProposalBasis(null, null, 0,
                    id == null ? List.of() : List.of("recommendation:" + id),
                    "", "专业建议路径", ORIGIN_RECOMMENDATION, null);
        }

        /** 兼容旧调用命名；语义等同 {@link #recommendation(String)}，不再跳过校验。 */
        @Deprecated
        public static ProposalBasis legacy(String recommendationId) {
            return recommendation(recommendationId);
        }

        /** 自适应路径依据：必须带决策与目标 revision（校验器会验证一致性）。 */
        public static ProposalBasis adaptive(String decisionId, String goalId, int goalRevision,
                                             List<String> evidenceRefs, String policyVersion,
                                             String rationale) {
            return new ProposalBasis(decisionId, goalId, goalRevision, evidenceRefs,
                    policyVersion, rationale, ORIGIN_ADAPTIVE_DECISION, null);
        }

        /** 旧调用兼容；新提案不允许再以 LEGACY 创建。 */
        public boolean legacy() {
            return ORIGIN_LEGACY.equals(origin);
        }

        /** 从证据引用中取 recommendation id；没有返回 null。 */
        public String recommendationId() {
            for (String ref : evidenceRefs) {
                if (ref != null && ref.startsWith("recommendation:")) {
                    String id = ref.substring("recommendation:".length()).trim();
                    if (!id.isBlank()) {
                        return id;
                    }
                }
            }
            return null;
        }

        /** 证据引用序列化为 JSON 数组写入 action_proposal.evidence_json。 */
        public String evidenceJson() {
            return JsonText.stringArray(evidenceRefs);
        }
    }

    /** 提案视图（UI 预览与测试使用）；形状保持不变，basis 只落库新列。 */
    public record ProposalView(String id, String state, String kind, ScheduleAdjustment payload,
                               String payloadHash, String recommendationId) {
    }

    /** 应用结果（兼容 3.3 之前的确认接口）。 */
    public record AcceptResult(String proposalId, String workoutUuid, long newRevision) {
    }

    /** 应用状态：只有 APPLIED 才代表本次调用真正写入了业务数据。 */
    public enum ApplyStatus {
        APPLIED,
        ALREADY_APPLIED,
        CONFLICT,
        NOT_FOUND,
        REJECTED,
        FAILED
    }

    /**
     * 结构化应用结果：UI/Agent 按 status 区分成功、幂等、冲突与失败。
     *
     * <p>{@code evidenceState} 只描述幂等路径能否验证历史依据：
     * 有应用时固化的不可变处方快照为 VERIFIED；缺失时 UNVERIFIED，绝不用当前日程补造。</p>
     */
    public record ApplyOutcome(String proposalId, ApplyStatus status, String message, Long newRevision,
                               String evidenceState) {
        public ApplyOutcome {
            evidenceState = evidenceState == null ? "" : evidenceState;
        }

        /** 兼容旧四参构造：非幂等路径没有额外证据状态。 */
        public ApplyOutcome(String proposalId, ApplyStatus status, String message, Long newRevision) {
            this(proposalId, status, message, newRevision, "");
        }
    }

    /** UI 日程选择器用：未来日程（不暴露内部主键，只给稳定 uuid）。 */
    public record WorkoutChoice(String workoutUuid, String date, String name, int revision,
                                List<ExerciseChoice> exercises, String planName) {
        /** 兼容旧构造：计划名未知。 */
        public WorkoutChoice(String workoutUuid, String date, String name, int revision,
                             List<ExerciseChoice> exercises) {
            this(workoutUuid, date, name, revision, exercises, "");
        }

        public WorkoutChoice {
            exercises = exercises == null ? List.of() : List.copyOf(exercises);
            planName = planName == null ? "" : planName;
        }
    }

    /** UI 动作选择器用：当前重量/组数/次数。 */
    public record ExerciseChoice(String exerciseName, double currentWeightKg, int plannedSets, int reps) {
    }

    private record WorkoutRow(long id, String uuid, long revision, String planName, String date,
                              String prescriptionJson) {
    }

    private record ScheduledRow(long id, String uuid, String planName, LocalDate date, String name,
                                int revision, String prescriptionJson) {
    }

    /**
     * 创建等待用户确认的提案（不写业务数据）。
     *
     * <p>3.3 硬化后本方法也必须带专业建议依据：{@code recommendationId} 指向一条真实
     * ACTIVE recommendation（含证据/有效期/动作主题），不再有无依据旁路。</p>
     *
     * @return 提案 id
     * @throws DomainError INVALID（缺少 recommendationId）/ NOT_FOUND（日程不存在）/
     *                     CONFLICT（revision 或当前重量已变化）/ INVALID（建议依据不成立）
     */
    public String createScheduleWeightAdjustment(ScheduleAdjustment adjustment) {
        if (adjustment == null) {
            throw new DomainError(DomainError.Code.INVALID, "提案参数不能为空");
        }
        // 先让日程/revision/当前重量证据校验优先，再在下面统一校验专业依据：
        // 错误重量仍是 CONFLICT；日程正确但缺少 recommendation 才是 INVALID[EVIDENCE_MISSING]。
        return createScheduleWeightAdjustment(adjustment,
                ProposalBasis.recommendation(adjustment.recommendationId()));
    }

    /**
     * 创建等待用户确认的提案，并落库决策/目标/证据/策略/来源。
     *
     * <p>所有来源都先只读校验：ADAPTIVE_DECISION/REVERSAL 回读 decision/goal/policy，
     * RECOMMENDATION 回读 recommendation 行；LEGACY 被明确拒绝。校验失败抛带稳定 reasonCode 的
     * {@link DomainError}，不留下半成品提案。</p>
     *
     * @return 提案 id
     */
    public String createScheduleWeightAdjustment(ScheduleAdjustment adjustment, ProposalBasis basis) {
        if (adjustment == null) {
            throw new DomainError(DomainError.Code.INVALID, "提案参数不能为空");
        }
        ProposalBasis effective = basis == null
                ? ProposalBasis.recommendation(adjustment.recommendationId()) : basis;
        final WorkoutRow[] rowHolder = new WorkoutRow[1];
        final Double[] weightHolder = new Double[1];
        Database.inTransaction(connection -> {
            rowHolder[0] = loadWorkout(connection, adjustment.workoutUuid());
            if (rowHolder[0] != null) {
                weightHolder[0] = loadExerciseWeight(connection, rowHolder[0].id(),
                        adjustment.exerciseName(), rowHolder[0].prescriptionJson());
            }
            return null;
        }, "读取日程失败");
        WorkoutRow workout = rowHolder[0];
        if (workout == null) {
            throw new DomainError(DomainError.Code.NOT_FOUND, "日程不存在：" + adjustment.workoutUuid());
        }
        if (workout.revision() != adjustment.expectedRevision()) {
            throw new DomainError(DomainError.Code.CONFLICT,
                    "日程已被修改（revision=" + workout.revision() + "）");
        }
        // 证据真实性：提案声称的"当前重量"必须与日程实际值一致，避免基于过期/错误证据创建提案。
        Double actualWeight = weightHolder[0];
        if (actualWeight == null) {
            throw new DomainError(DomainError.Code.CONFLICT,
                    "无法确认日程当前重量，不允许凭推测创建调整提案");
        }
        if (Math.abs(actualWeight - adjustment.fromWeightKg()) > 1e-6) {
            throw new DomainError(DomainError.Code.CONFLICT,
                    "提案依据的当前重量与日程不一致（日程 " + formatKg(actualWeight)
                            + " kg，提案 " + formatKg(adjustment.fromWeightKg()) + " kg）");
        }
        ProposalSafetyValidator.GateResult gate;
        if (ORIGIN_LEGACY.equals(effective.origin())) {
            throw new DomainError(DomainError.Code.INVALID,
                    "[EVIDENCE_MISSING] 旧版 LEGACY 提案无专业依据，已被禁止；请绑定 recommendation 或 decision");
        } else if (ORIGIN_RECOMMENDATION.equals(effective.origin())) {
            gate = safetyValidator.checkRecommendation(effective.recommendationId(),
                    adjustment.workoutUuid(), adjustment.exerciseName(),
                    adjustment.fromWeightKg(), adjustment.toWeightKg());
        } else {
            gate = safetyValidator.check(effective.decisionId(), effective.goalId(),
                    effective.goalRevision(), effective.evidenceRefs(), effective.policyVersion(),
                    effective.origin(), adjustment.fromWeightKg(), adjustment.toWeightKg(),
                    adjustment.workoutUuid(), adjustment.exerciseName());
        }
        if (!gate.allowed()) {
            throw safetyRejection(gate);
        }
        String payloadJson = adjustment.toJson();
        String id = UUID.randomUUID().toString();
        proposalStorage.save(new ProposalStorage.StoredProposal(id, null, KIND_SCHEDULE_WEIGHT,
                payloadJson, ProposalStorage.sha256(payloadJson), adjustment.expectedRevision(),
                ProposalStorage.STATE_AWAITING, Instant.now().toString(), null, null, null, null,
                effective.decisionId(), effective.goalId(),
                effective.goalRevision() > 0 ? effective.goalRevision() : null,
                effective.evidenceJson(), effective.policyVersion(), effective.origin(),
                effective.parentProposalId()));
        return id;
    }

    /**
     * 为已 APPLIED 的日程重量提案创建独立的反向提案（D5）：from=当前日程重量（重新读取），
     * to=原提案调整前重量，origin=REVERSAL、parentProposalId=原提案；业务日程不变，
     * 用户确认 apply 后才写回。
     *
     * @return 新提案 id（原提案不动）
     */
    public String createReversal(ProposalView original, long expectedRevision, ProposalBasis basis) {
        if (original == null || original.id() == null || original.id().isBlank()) {
            throw new DomainError(DomainError.Code.INVALID, "原提案不能为空");
        }
        if (basis == null) {
            throw new DomainError(DomainError.Code.INVALID, "反向提案必须关联决策依据");
        }
        ProposalStorage.StoredProposal source = proposalStorage.find(original.id())
                .orElseThrow(() -> new DomainError(DomainError.Code.NOT_FOUND,
                        "原提案不存在：" + original.id()));
        if (!ProposalStorage.STATE_APPLIED.equals(source.state())) {
            throw new DomainError(DomainError.Code.INVALID,
                    "只有已应用的提案可以创建反向提案（当前：" + source.state() + "）");
        }
        if (!KIND_SCHEDULE_WEIGHT.equals(source.kind())) {
            throw new DomainError(DomainError.Code.INVALID, "该类型提案不支持反向：" + source.kind());
        }
        ScheduleAdjustment originalPayload;
        try {
            originalPayload = ScheduleAdjustment.fromJson(source.payloadJson());
        } catch (RuntimeException e) {
            throw new DomainError(DomainError.Code.INVALID, "原提案载荷损坏，不能反向", e);
        }
        final WorkoutRow[] rowHolder = new WorkoutRow[1];
        final Double[] weightHolder = new Double[1];
        Database.inTransaction(connection -> {
            rowHolder[0] = loadWorkout(connection, originalPayload.workoutUuid());
            if (rowHolder[0] != null) {
                weightHolder[0] = loadExerciseWeight(connection, rowHolder[0].id(),
                        originalPayload.exerciseName(), rowHolder[0].prescriptionJson());
            }
            return null;
        }, "读取日程失败");
        WorkoutRow workout = rowHolder[0];
        if (workout == null) {
            throw new DomainError(DomainError.Code.NOT_FOUND,
                    "日程已被删除：" + originalPayload.workoutUuid());
        }
        if (workout.revision() != expectedRevision) {
            throw new DomainError(DomainError.Code.CONFLICT,
                    "日程已被修改（当前 revision=" + workout.revision()
                            + "，期望 " + expectedRevision + "）");
        }
        Double currentWeight = weightHolder[0];
        if (currentWeight == null) {
            throw new DomainError(DomainError.Code.CONFLICT,
                    "无法确认日程当前重量，不允许凭推测创建反向提案");
        }
        double targetWeight = originalPayload.fromWeightKg();
        if (Math.abs(currentWeight - targetWeight) <= 1e-6) {
            throw new DomainError(DomainError.Code.INVALID,
                    "当前重量已等于原提案调整前重量，无需反向");
        }
        ProposalBasis reversalBasis = new ProposalBasis(basis.decisionId(), basis.goalId(),
                basis.goalRevision(), basis.evidenceRefs(), basis.policyVersion(), basis.rationale(),
                ORIGIN_REVERSAL, source.id());
        ScheduleAdjustment reversal = new ScheduleAdjustment(originalPayload.workoutUuid(),
                originalPayload.exerciseName(), currentWeight, targetWeight, expectedRevision, null);
        return createScheduleWeightAdjustment(reversal, reversalBasis);
    }

    public Optional<ProposalView> view(String proposalId) {
        return proposalStorage.find(proposalId).map(this::toView);
    }

    public long revisionOf(String workoutUuid) {
        WorkoutRow row = queryWorkout(workoutUuid);
        if (row == null) {
            throw new DomainError(DomainError.Code.NOT_FOUND, "日程不存在：" + workoutUuid);
        }
        return row.revision();
    }

    /**
     * 用户确认并应用提案；兼容旧接口语义：冲突/不存在/不可应用抛 {@link DomainError}。
     * 幂等：已 APPLIED 的提案重复确认返回首次结果，不重复写审计。
     */
    public AcceptResult accept(String proposalId) {
        ApplyOutcome outcome = apply(proposalId);
        switch (outcome.status()) {
            case APPLIED, ALREADY_APPLIED -> {
                ProposalView view = view(proposalId).orElseThrow(
                        () -> new DomainError(DomainError.Code.NOT_FOUND, "提案不存在：" + proposalId));
                String workoutUuid = view.payload() == null ? "" : view.payload().workoutUuid();
                long revision = outcome.newRevision() == null ? 0L : outcome.newRevision();
                return new AcceptResult(proposalId, workoutUuid, revision);
            }
            case CONFLICT -> throw new DomainError(DomainError.Code.CONFLICT, outcome.message());
            case NOT_FOUND -> throw new DomainError(DomainError.Code.NOT_FOUND, outcome.message());
            case REJECTED -> throw new DomainError(DomainError.Code.INVALID, outcome.message());
            case FAILED -> throw new DomainError(DomainError.Code.INTERNAL, outcome.message());
            default -> throw new DomainError(DomainError.Code.INTERNAL, "未知应用状态：" + outcome.status());
        }
    }

    /**
     * 应用提案（3.3 硬化 D4）：单事务完成业务写入 + revision CAS + 状态 + 审计。
     *
     * <p>只有 APPLIED 才写 APPLY_PROPOSAL；ALREADY_APPLIED 幂等且不重复审计；
     * revision 冲突把提案标记 CONFLICT 并写 PROPOSAL_CONFLICT；NOT_FOUND/FAILED 不写成功审计。</p>
     */
    public ApplyOutcome apply(String proposalId) {
        if (proposalId == null || proposalId.isBlank()) {
            throw new DomainError(DomainError.Code.INVALID, "proposalId 不能为空");
        }
        try {
            return Database.inTransaction(connection -> applyInTransaction(connection, proposalId),
                    "应用提案失败：" + proposalId);
        } catch (ApplyRollback rollback) {
            // 事务已回滚，业务数据保持原样；返回结构化失败原因。
            return rollback.outcome();
        } catch (DomainError error) {
            throw error;
        } catch (RuntimeException error) {
            AppLog.error("应用提案失败：" + proposalId, error);
            return new ApplyOutcome(proposalId, ApplyStatus.FAILED,
                    "应用提案失败：" + (error.getMessage() == null
                            ? error.getClass().getSimpleName() : error.getMessage()), null);
        }
    }

    /** 用户拒绝提案：只改提案/建议状态并审计，不写计划、日程、训练数据。 */
    public void reject(String proposalId) {
        Database.inTransaction(connection -> {
            ProposalStorage.StoredProposal proposal = loadProposal(connection, proposalId);
            if (proposal == null) {
                throw new DomainError(DomainError.Code.NOT_FOUND, "提案不存在：" + proposalId);
            }
            if (ProposalStorage.STATE_REJECTED.equals(proposal.state())) {
                return null;
            }
            if (!ProposalStorage.STATE_AWAITING.equals(proposal.state())) {
                throw new DomainError(DomainError.Code.INVALID, "提案当前状态不可拒绝：" + proposal.state());
            }
            ScheduleAdjustment payload = ScheduleAdjustment.fromJson(proposal.payloadJson());
            transitionProposal(connection, proposalId, ProposalStorage.STATE_AWAITING,
                    ProposalStorage.STATE_REJECTED, "planned_workout", payload.workoutUuid(),
                    payload.toJson());
            if (payload.recommendationId() != null) {
                updateRecommendationStatus(connection, payload.recommendationId(),
                        RecommendationStatus.REJECTED);
            }
            appendAudit(connection, "REJECT_PROPOSAL", "planned_workout", payload.workoutUuid(),
                    payload.toJson(), null, proposalId);
            return null;
        }, "拒绝提案失败：" + proposalId);
    }

    /**
     * UI 日程选择器：读取 {@code planned_workout + planned_workout_exercise}，返回未来
     * PLANNED 日程的当前重量/revision/组数/次数；不暴露内部主键。
     */
    public List<WorkoutChoice> upcomingWorkouts(LocalDate from, int limit) {
        LocalDate start = from == null ? LocalDate.now() : from;
        int capped = Math.max(1, Math.min(limit, 200));
        List<WorkoutChoice> choices = new ArrayList<>();
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     "SELECT id, uuid, plan_name, workout_date, name, revision, prescription_json"
                             + " FROM planned_workout WHERE workout_date >= ?"
                             + " AND (state IS NULL OR state = 'PLANNED')"
                             + " ORDER BY workout_date, id LIMIT ?")) {
            ps.setDate(1, java.sql.Date.valueOf(start));
            ps.setInt(2, capped);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    choices.add(toChoice(connection, readScheduledRow(rs)));
                }
            }
        } catch (SQLException e) {
            throw new StorageException("读取未来日程失败", e);
        }
        return choices;
    }

    /** UI 按 uuid 读取单个日程（含当前重量/revision/组数/次数）。 */
    public Optional<WorkoutChoice> workout(String workoutUuid) {
        if (workoutUuid == null || workoutUuid.isBlank()) {
            return Optional.empty();
        }
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     "SELECT id, uuid, plan_name, workout_date, name, revision, prescription_json"
                             + " FROM planned_workout WHERE uuid = ?")) {
            ps.setString(1, workoutUuid.trim());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                return Optional.of(toChoice(connection, readScheduledRow(rs)));
            }
        } catch (SQLException e) {
            throw new StorageException("读取日程失败", e);
        }
    }

    /** 某决策当前待确认提案（UI 幂等提示用）。 */
    public Optional<ProposalView> activeProposalForDecision(String decisionId) {
        return proposalStorage.findActiveByDecision(decisionId).map(this::toView);
    }

    /** 某决策关联的全部提案（按创建时间倒序）。 */
    public List<ProposalView> proposalsForDecision(String decisionId) {
        List<ProposalView> result = new ArrayList<>();
        for (ProposalStorage.StoredProposal proposal : proposalStorage.findByDecision(decisionId, 50)) {
            result.add(toView(proposal));
        }
        return result;
    }

    private ApplyOutcome applyInTransaction(Connection connection, String proposalId) throws SQLException {
        ProposalStorage.StoredProposal proposal = loadProposal(connection, proposalId);
        if (proposal == null) {
            return new ApplyOutcome(proposalId, ApplyStatus.NOT_FOUND,
                    "提案不存在：" + proposalId, null);
        }
        ScheduleAdjustment payload;
        try {
            payload = ScheduleAdjustment.fromJson(proposal.payloadJson());
        } catch (RuntimeException e) {
            return new ApplyOutcome(proposalId, ApplyStatus.FAILED,
                    "提案载荷损坏，不能应用：" + e.getMessage(), null);
        }
        if (ProposalStorage.STATE_APPLIED.equals(proposal.state())) {
            WorkoutRow existing = loadWorkout(connection, payload.workoutUuid());
            long revision = existing == null ? payload.expectedRevision() + 1 : existing.revision();
            // 幂等路径只读取应用时固化的快照；绝不按当前日程/当前 revision 补造历史快照。
            boolean snapshotPresent = proposal.decisionId() != null
                    && !proposal.decisionId().isBlank()
                    && application.adaptive.PrescriptionSnapshot.Store
                    .find(proposal.decisionId()).isPresent();
            return new ApplyOutcome(proposalId, ApplyStatus.ALREADY_APPLIED,
                    snapshotPresent ? "提案已应用，返回首次结果"
                            : "提案已应用，但缺少不可变处方快照，执行证据为 UNVERIFIED",
                    revision, snapshotPresent ? "VERIFIED" : "UNVERIFIED");
        }
        if (ProposalStorage.STATE_CONFLICT.equals(proposal.state())) {
            return new ApplyOutcome(proposalId, ApplyStatus.CONFLICT,
                    "提案已被判定冲突，请重新生成", null);
        }
        if (!ProposalStorage.STATE_AWAITING.equals(proposal.state())) {
            return new ApplyOutcome(proposalId, ApplyStatus.REJECTED,
                    "提案状态不可应用：" + proposal.state(), null);
        }
        WorkoutRow workout = loadWorkout(connection, payload.workoutUuid());
        if (workout == null) {
            markConflict(connection, proposalId, payload, "{\"reason\":\"WORKOUT_DELETED\"}");
            return new ApplyOutcome(proposalId, ApplyStatus.NOT_FOUND,
                    "日程已被删除，提案已标记冲突", null);
        }
        if (workout.revision() != payload.expectedRevision()) {
            markConflict(connection, proposalId, payload,
                    "{\"currentRevision\":" + workout.revision()
                            + ",\"expectedRevision\":" + payload.expectedRevision() + "}");
            return new ApplyOutcome(proposalId, ApplyStatus.CONFLICT,
                    "日程已被修改（当前 revision=" + workout.revision() + "），请重新生成建议", null);
        }

        // 1) CAS 先占住 revision；后续任何失败都通过 ApplyRollback 回滚（不留下半更新处方）。
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE planned_workout SET revision = revision + 1 WHERE id = ? AND revision = ?")) {
            ps.setLong(1, workout.id());
            ps.setLong(2, payload.expectedRevision());
            if (ps.executeUpdate() != 1) {
                markConflict(connection, proposalId, payload, "{\"reason\":\"CAS_REVISION_FAILED\"}");
                return new ApplyOutcome(proposalId, ApplyStatus.CONFLICT,
                        "日程 revision 已变化，请重新生成建议", null);
            }
        }
        // 2) 更新未来日程处方的规整行（可能不存在：cycle 生成的日程只存 prescription_json）
        int updatedRows;
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE planned_workout_exercise SET weight = ? WHERE workout_id = ? AND name = ?")) {
            ps.setDouble(1, payload.toWeightKg());
            ps.setLong(2, workout.id());
            ps.setString(3, payload.exerciseName());
            updatedRows = ps.executeUpdate();
        }
        String patchedPrescription = patchPrescriptionWeight(workout.prescriptionJson(),
                payload.exerciseName(), payload.toWeightKg());
        if (updatedRows == 0 && patchedPrescription == null) {
            throw new ApplyRollback(new ApplyOutcome(proposalId, ApplyStatus.NOT_FOUND,
                    "日程中找不到动作：" + payload.exerciseName(), null));
        }
        if (patchedPrescription != null) {
            try (PreparedStatement ps = connection.prepareStatement(
                    "UPDATE planned_workout SET prescription_json = ? WHERE id = ?")) {
                ps.setString(1, patchedPrescription);
                ps.setLong(2, workout.id());
                ps.executeUpdate();
            }
        }
        long newRevision = payload.expectedRevision() + 1;
        // 3) 提案 APPLIED + 建议 ACCEPTED + 审计（只有走到这里才写 APPLY_PROPOSAL）
        transitionProposal(connection, proposalId, ProposalStorage.STATE_AWAITING,
                ProposalStorage.STATE_APPLIED, "planned_workout", payload.workoutUuid(),
                payload.toJson());
        if (payload.recommendationId() != null) {
            updateRecommendationStatus(connection, payload.recommendationId(), RecommendationStatus.ACCEPTED);
        }
        Map<String, Object> after = new LinkedHashMap<>();
        after.put("workoutUuid", payload.workoutUuid());
        after.put("exerciseName", payload.exerciseName());
        after.put("weightKg", payload.toWeightKg());
        after.put("revision", newRevision);
        after.put("origin", proposal.origin());
        after.put("decisionId", proposal.decisionId());
        after.put("parentProposalId", proposal.parentProposalId());
        appendAudit(connection, "APPLY_PROPOSAL", "planned_workout", payload.workoutUuid(),
                payload.toJson(), JsonLite.write(after), proposalId);
        // P1：处方快照与业务写入同一事务；缺少有效组数/次数时整个 apply 回滚。
        if (proposal.decisionId() != null && !proposal.decisionId().isBlank()) {
            application.adaptive.PrescriptionSnapshot.Store.freeze(connection,
                    proposal.decisionId(), proposalId, payload.workoutUuid(),
                    payload.exerciseName(), payload.toWeightKg(), newRevision);
        }
        return new ApplyOutcome(proposalId, ApplyStatus.APPLIED, "提案已应用", newRevision, "VERIFIED");
    }

    /** 冲突收尾：提案 AWAITING → CONFLICT + PROPOSAL_CONFLICT 审计（同一事务）。 */
    private static void markConflict(Connection connection, String proposalId,
                                     ScheduleAdjustment payload, String detailJson) throws SQLException {
        transitionProposal(connection, proposalId, ProposalStorage.STATE_AWAITING,
                ProposalStorage.STATE_CONFLICT, "planned_workout", payload.workoutUuid(),
                payload.toJson());
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("workoutUuid", payload.workoutUuid());
        before.put("expectedRevision", payload.expectedRevision());
        before.put("fromWeightKg", payload.fromWeightKg());
        before.put("toWeightKg", payload.toWeightKg());
        before.put("detail", detailJson);
        appendAudit(connection, "PROPOSAL_CONFLICT", "planned_workout", payload.workoutUuid(),
                JsonLite.write(before), payload.toJson(), proposalId);
    }

    private static DomainError safetyRejection(ProposalSafetyValidator.GateResult gate) {
        DomainError.Code code = switch (gate.reasonCode()) {
            case ProposalSafetyValidator.NOT_FOUND -> DomainError.Code.NOT_FOUND;
            case ProposalSafetyValidator.STALE_DECISION,
                 ProposalSafetyValidator.GOAL_REVISION_STALE,
                 ProposalSafetyValidator.DUPLICATE_ACTIVE_PROPOSAL -> DomainError.Code.CONFLICT;
            default -> DomainError.Code.INVALID;
        };
        return new DomainError(code, "提案未通过安全校验[" + gate.reasonCode() + "]：" + gate.message());
    }

    private ProposalView toView(ProposalStorage.StoredProposal proposal) {
        ScheduleAdjustment payload;
        try {
            payload = ScheduleAdjustment.fromJson(proposal.payloadJson());
        } catch (RuntimeException ex) {
            payload = null;
        }
        return new ProposalView(proposal.id(), proposal.state(), proposal.kind(), payload,
                proposal.payloadHash(), payload == null ? null : payload.recommendationId());
    }

    private WorkoutRow queryWorkout(String uuid) {
        final WorkoutRow[] holder = new WorkoutRow[1];
        Database.inTransaction(connection -> {
            holder[0] = loadWorkout(connection, uuid);
            return null;
        }, "读取日程失败");
        return holder[0];
    }

    private static ScheduledRow readScheduledRow(ResultSet rs) throws SQLException {
        java.sql.Date date = rs.getDate("workout_date");
        if (date == null) {
            throw new StorageException("日程日期为空");
        }
        return new ScheduledRow(rs.getLong("id"), rs.getString("uuid"),
                rs.getString("plan_name") == null ? "" : rs.getString("plan_name"),
                date.toLocalDate(), rs.getString("name") == null ? "" : rs.getString("name"),
                rs.getInt("revision"), rs.getString("prescription_json"));
    }

    private static WorkoutChoice toChoice(Connection connection, ScheduledRow row) throws SQLException {
        List<ExerciseChoice> exercises = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT name, sets, reps, weight FROM planned_workout_exercise"
                        + " WHERE workout_id = ? ORDER BY sort_order, id")) {
            ps.setLong(1, row.id());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String name = rs.getString("name");
                    if (name == null || name.isBlank()) {
                        continue;
                    }
                    double weight = rs.getDouble("weight");
                    Double fromPrescription = weight > 0 ? null
                            : firstPrescriptionWeight(row.prescriptionJson(), name);
                    double currentWeight = fromPrescription == null ? weight : fromPrescription;
                    exercises.add(new ExerciseChoice(name, currentWeight,
                            Math.max(0, rs.getInt("sets")), Math.max(0, rs.getInt("reps"))));
                }
            }
        }
        if (exercises.isEmpty()) {
            exercises = prescriptionChoices(row.prescriptionJson());
        }
        return new WorkoutChoice(row.uuid(), row.date().toString(), row.name(), row.revision(),
                List.copyOf(exercises), row.planName());
    }

    /** 只有 prescription_json（cycle 生成、无旧动作表镜像）时，从处方快照构造选择项。 */
    private static List<ExerciseChoice> prescriptionChoices(String prescriptionJson) {
        List<ExerciseChoice> choices = new ArrayList<>();
        if (prescriptionJson == null || prescriptionJson.isBlank()) {
            return choices;
        }
        try {
            Map<String, Object> root = SimpleJson.asObject(SimpleJson.parse(prescriptionJson));
            for (Object item : SimpleJson.asArray(root.get("exercises"))) {
                Map<String, Object> exercise = SimpleJson.asObject(item);
                String name = SimpleJson.string(exercise, "name");
                if (name == null || name.isBlank()) {
                    continue;
                }
                List<Object> plannedSets = SimpleJson.asArray(exercise.get("plannedSets"));
                double weight = 0;
                int reps = 0;
                if (!plannedSets.isEmpty() && plannedSets.get(0) instanceof Map<?, ?> raw) {
                    if (raw.get("weight") instanceof Number number) {
                        weight = number.doubleValue();
                    }
                    if (raw.get("reps") instanceof Number number) {
                        reps = number.intValue();
                    }
                }
                choices.add(new ExerciseChoice(name, weight, plannedSets.size(), Math.max(0, reps)));
            }
        } catch (RuntimeException ignored) {
            // 处方损坏时不编造动作/重量；返回已知部分（空列表）。
        }
        return choices;
    }

    /** 日程中该动作的当前重量：优先规整行，其次处方 JSON；都未知返回 null（不猜）。 */
    private static Double loadExerciseWeight(Connection connection, long workoutId, String exerciseName,
                                             String prescriptionJson) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT weight FROM planned_workout_exercise WHERE workout_id = ? AND name = ?"
                        + " ORDER BY id LIMIT 1")) {
            ps.setLong(1, workoutId);
            ps.setString(2, exerciseName);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    double rowWeight = rs.getDouble(1);
                    if (rowWeight > 0) {
                        return rowWeight;
                    }
                    Double prescriptionWeight = firstPrescriptionWeight(prescriptionJson, exerciseName);
                    return prescriptionWeight == null ? rowWeight : prescriptionWeight;
                }
            }
        }
        return firstPrescriptionWeight(prescriptionJson, exerciseName);
    }

    /** 从处方 JSON 读取该动作首组重量；找不到返回 null。 */
    static Double firstPrescriptionWeight(String prescriptionJson, String exerciseName) {
        if (prescriptionJson == null || prescriptionJson.isBlank()) {
            return null;
        }
        try {
            Map<String, Object> root = SimpleJson.asObject(SimpleJson.parse(prescriptionJson));
            for (Object item : SimpleJson.asArray(root.get("exercises"))) {
                Map<String, Object> exercise = SimpleJson.asObject(item);
                if (!exerciseName.equals(SimpleJson.string(exercise, "name"))) {
                    continue;
                }
                for (Object setItem : SimpleJson.asArray(exercise.get("plannedSets"))) {
                    if (setItem instanceof Map<?, ?> raw) {
                        Object value = raw.get("weight");
                        if (value instanceof Number number) {
                            return number.doubleValue();
                        }
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // 处方损坏时不编造当前重量
        }
        return null;
    }

    private static String formatKg(double kg) {
        String text = String.format(java.util.Locale.ROOT, "%.2f", kg);
        while (text.contains(".") && (text.endsWith("0") || text.endsWith("."))) {
            text = text.substring(0, text.length() - 1);
        }
        return text;
    }

    private static WorkoutRow loadWorkout(Connection connection, String uuid) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT id, uuid, revision, plan_name, workout_date, prescription_json" +
                        " FROM planned_workout WHERE uuid = ?")) {
            ps.setString(1, uuid);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new WorkoutRow(rs.getLong("id"), rs.getString("uuid"),
                        rs.getLong("revision"), rs.getString("plan_name"),
                        rs.getString("workout_date"), rs.getString("prescription_json"));
            }
        }
    }

    private static ProposalStorage.StoredProposal loadProposal(Connection connection, String id)
            throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT id, profile_id, kind, payload_json, payload_hash, expected_revision, state," +
                        " created_at, resolved_at, applied_entity, applied_entity_id, undo_ref," +
                        " decision_id, goal_id, goal_revision, evidence_json, policy_version, origin," +
                        " parent_proposal_id FROM action_proposal WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                long revision = rs.getLong("expected_revision");
                Long expected = rs.wasNull() ? null : revision;
                long goalRevision = rs.getLong("goal_revision");
                Integer goalRevisionValue = rs.wasNull() ? null : (int) goalRevision;
                String origin = rs.getString("origin");
                return new ProposalStorage.StoredProposal(rs.getString("id"), rs.getString("profile_id"),
                        rs.getString("kind"), rs.getString("payload_json"),
                        rs.getString("payload_hash"), expected, rs.getString("state"),
                        rs.getString("created_at"), rs.getString("resolved_at"),
                        rs.getString("applied_entity"), rs.getString("applied_entity_id"),
                        rs.getString("undo_ref"), rs.getString("decision_id"), rs.getString("goal_id"),
                        goalRevisionValue, rs.getString("evidence_json"),
                        rs.getString("policy_version"),
                        origin == null || origin.isBlank() ? ProposalStorage.ORIGIN_LEGACY : origin,
                        rs.getString("parent_proposal_id"));
            }
        }
    }

    private static void transitionProposal(Connection connection, String id, String expectedState,
                                            String newState, String entity, String entityId,
                                            String undoRef) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE action_proposal SET state = ?, resolved_at = ?, applied_entity = ?," +
                        " applied_entity_id = ?, undo_ref = ? WHERE id = ? AND state = ?")) {
            ps.setString(1, newState);
            ps.setString(2, Instant.now().toString());
            ps.setString(3, entity);
            ps.setString(4, entityId);
            ps.setString(5, undoRef);
            ps.setString(6, id);
            ps.setString(7, expectedState);
            if (ps.executeUpdate() != 1) {
                throw new DomainError(DomainError.Code.CONFLICT, "提案状态已被其它操作改变");
            }
        }
    }

    private static void updateRecommendationStatus(Connection connection, String recommendationId,
                                                   RecommendationStatus status) throws SQLException {
        String payloadJson = null;
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT payload_json FROM recommendation WHERE id = ?")) {
            ps.setString(1, recommendationId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    payloadJson = rs.getString("payload_json");
                }
            }
        }
        if (payloadJson == null) {
            return;
        }
        String updatedPayload = payloadJson;
        try {
            Recommendation recommendation = Recommendation.fromJson(payloadJson);
            updatedPayload = recommendation.withStatus(status).toJson();
        } catch (RuntimeException ignored) {
            // payload 损坏时只更新状态列
        }
        try (PreparedStatement ps = connection.prepareStatement(
                "UPDATE recommendation SET status = ?, payload_json = ? WHERE id = ?")) {
            ps.setString(1, status.name());
            ps.setString(2, updatedPayload);
            ps.setString(3, recommendationId);
            ps.executeUpdate();
        }
    }

    private static void appendAudit(Connection connection, String action, String entity, String entityId,
                                    String beforeJson, String afterJson, String proposalId)
            throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO audit_event(id, at, actor, action, entity, entity_id, before_json," +
                        " after_json, proposal_id, request_id) VALUES (?,?,?,?,?,?,?,?,?,?)")) {
            ps.setString(1, UUID.randomUUID().toString());
            ps.setString(2, Instant.now().toString());
            ps.setString(3, "user");
            ps.setString(4, action);
            ps.setString(5, entity);
            ps.setString(6, entityId);
            ps.setString(7, beforeJson);
            ps.setString(8, afterJson);
            ps.setString(9, proposalId);
            ps.setString(10, UUID.randomUUID().toString());
            ps.executeUpdate();
        }
    }

    /**
     * 在 prescription_json 中把指定动作的所有目标组重量改为新值；找不到动作/无法解析返回 null。
     * 只改未来日程快照，不触碰历史训练。
     */
    static String patchPrescriptionWeight(String prescriptionJson, String exerciseName, double newWeightKg) {
        if (prescriptionJson == null || prescriptionJson.isBlank()) {
            return null;
        }
        try {
            Map<String, Object> root = SimpleJson.asObject(SimpleJson.parse(prescriptionJson));
            List<Object> exercises = SimpleJson.asArray(root.get("exercises"));
            boolean patched = false;
            for (Object item : exercises) {
                Map<String, Object> exercise = SimpleJson.asObject(item);
                if (!exerciseName.equals(SimpleJson.string(exercise, "name"))) {
                    continue;
                }
                for (Object setItem : SimpleJson.asArray(exercise.get("plannedSets"))) {
                    if (setItem instanceof Map<?, ?> raw) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> set = (Map<String, Object>) raw;
                        set.put("weight", newWeightKg);
                        patched = true;
                    }
                }
            }
            if (!patched) {
                return null;
            }
            return JsonLite.write(root);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** 供 UI/测试读取最近提案（按状态）。 */
    public List<ProposalView> listByState(String state, int limit) {
        List<ProposalView> result = new ArrayList<>();
        for (ProposalStorage.StoredProposal proposal : proposalStorage.listByState(state, limit)) {
            result.add(toView(proposal));
        }
        return result;
    }

    /** 事务回滚载体：把结构化失败带出事务，同时保证业务写入全部撤销。 */
    private static final class ApplyRollback extends RuntimeException {
        private final ApplyOutcome outcome;

        private ApplyRollback(ApplyOutcome outcome) {
            super(outcome.message());
            this.outcome = outcome;
        }

        private ApplyOutcome outcome() {
            return outcome;
        }
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String normalizeOrigin(String origin, String decisionId) {
        String normalized = origin == null || origin.isBlank()
                ? (decisionId == null ? ORIGIN_LEGACY : ORIGIN_ADAPTIVE_DECISION)
                : origin.trim().toUpperCase(Locale.ROOT);
        if (!ORIGINS.contains(normalized)) {
            throw new IllegalArgumentException("非法的提案来源 origin：" + origin);
        }
        return normalized;
    }
}
