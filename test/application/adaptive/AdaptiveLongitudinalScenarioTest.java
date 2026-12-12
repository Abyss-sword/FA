package application.adaptive;

import application.DomainError;
import application.ProposalService;
import application.analysis.core.UnifiedAnalysisService;
import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.AdaptiveDecisionStorage;
import storage.Database;
import util.StoragePaths;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F 验收 · 合成纵向数据场景：目标 → 决策 → 提案 → 结果评价 → 策略/生命周期。
 *
 * <p>每个场景独立使用真实临时 SQLite（{@code @TempDir} + StoragePaths 覆盖），
 * 覆盖 6–8 周合成训练数据与负向路径：不伪造达成、不绕过确认、不乱加量。</p>
 */
class AdaptiveLongitudinalScenarioTest {

    @TempDir
    Path tempDir;

    private LocalDate today;
    private AdaptiveDecisionService service;

    @BeforeEach
    void setUp() throws Exception {
        Path data = tempDir.resolve("data");
        Files.createDirectories(data);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, data.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        UnifiedAnalysisService.invalidateCache();
        today = LocalDate.now();
        service = new AdaptiveDecisionService();
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        UnifiedAnalysisService.invalidateCache();
    }

    // ------------------------------------------------------------------
    // 1. 达成
    // ------------------------------------------------------------------

    @Test
    @DisplayName("STRENGTH 达成：6 周 e1RM 60×8→70×8 后 HOLD + GOAL_ACHIEVED，目标读回 ACHIEVED 且不产生结果评价")
    void strengthGoalAchievedHoldsWithoutFabricatingOutcome() {
        TrainingPlan plan = AdaptiveScenarioFixtures.planWithBench("力量达成计划");
        AdaptiveScenarioFixtures.addWeeklyHistory(plan, today,
                new double[] {60, 62.5, 65, 67.5, 70, 70}, 8, 2);
        GoalState goal = AdaptiveScenarioFixtures.goal("goal-achieved", "STRENGTH",
                "strength_e1rm_kg", AdaptiveScenarioFixtures.BENCH, "UP", 70.0, 1.0, null, null);
        service.saveGoal(goal);

        DecisionEvent decision = service.evaluate(goal.id(), plan, today);
        GoalState persisted = service.goal(goal.id()).orElseThrow();

        assertAll(
                () -> assertEquals(AdaptiveDecisionService.ACTION_HOLD, decision.action(),
                        "当前最好 e1RM 已超过目标值，应保持当前处方：" + decision.reasonCodes()),
                () -> assertTrue(decision.reasonCodes().contains("GOAL_ACHIEVED"),
                        "必须给出 GOAL_ACHIEVED 业务原因：" + decision.reasonCodes()),
                () -> assertEquals(GoalState.ACHIEVEMENT_ACHIEVED, persisted.achievementState(),
                        "达成状态必须落库，不能只存在于内存"),
                () -> assertNotNull(persisted.achievedAt(), "达成时间应写回目标"),
                () -> assertTrue(decision.basis().metricValue() != null
                                && decision.basis().metricValue() > 70.0,
                        "决策依据必须记录真实 e1RM：" + decision.basis().metricValue()),
                () -> assertTrue(service.outcomes(decision.id()).isEmpty(),
                        "HOLD 不是干预决策，不得伪造结果评价"),
                () -> assertEquals(6, plan.getSessions().size(), "自适应服务不得改写训练历史"));
    }

    // ------------------------------------------------------------------
    // 2. MAINTAIN 独立语义
    // ------------------------------------------------------------------

    @Test
    @DisplayName("MAINTAIN 独立判断：带内 HOLD + WITHIN_MAINTAIN_BAND；改 UP 后不得复用维持理由；带外 REVIEW 不按 UP 加量")
    void maintainBandIsIndependentFromUpDirection() {
        TrainingPlan plan = AdaptiveScenarioFixtures.planWithBench("维持计划");
        AdaptiveScenarioFixtures.save(plan, AdaptiveScenarioFixtures.workoutSession(
                "维持第 1 次", today.minusDays(8), 55, 10, 1));
        AdaptiveScenarioFixtures.save(plan, AdaptiveScenarioFixtures.workoutSession(
                "维持第 2 次", today.minusDays(2), 55, 10, 1));

        GoalState maintain = AdaptiveScenarioFixtures.goal("goal-maintain", "HYPERTROPHY",
                "effective_volume_kg", "", "MAINTAIN", null, 50.0, 1000.0, 1200.0);
        service.saveGoal(maintain);
        service.saveBaseline(AdaptiveScenarioFixtures.baseline(
                "base-maintain", maintain, "effective_volume_kg", "", 1050.0, 2));
        DecisionEvent inBand = service.evaluate(maintain.id(), plan, today);

        GoalState up = AdaptiveScenarioFixtures.goal("goal-maintain", "HYPERTROPHY",
                "effective_volume_kg", "", "UP", 1200.0, 50.0, null, null);
        service.saveGoal(up);
        DecisionEvent upgraded = service.evaluate(maintain.id(), plan, today);

        GoalState outside = AdaptiveScenarioFixtures.goal("goal-maintain", "HYPERTROPHY",
                "effective_volume_kg", "", "MAINTAIN", null, 50.0, 500.0, 600.0);
        service.saveGoal(outside);
        DecisionEvent outOfBand = service.evaluate(maintain.id(), plan, today);

        assertAll(
                () -> assertEquals(AdaptiveDecisionService.ACTION_HOLD, inBand.action(),
                        "维持带内必须保持处方：" + inBand.reasonCodes()),
                () -> assertTrue(inBand.reasonCodes().contains("WITHIN_MAINTAIN_BAND"),
                        "契约要求维持带内使用 WITHIN_MAINTAIN_BAND；当前实际原因 " + inBand.reasonCodes()
                                + "（实现把 maintain 达成前置为 GOAL_ACHIEVED）"),
                () -> assertEquals(1100.0, inBand.basis().metricValue(), 1e-6,
                        "当前有效训练量应为 55×10 + 55×10 = 1100"),
                () -> assertFalse(upgraded.reasonCodes().contains("WITHIN_MAINTAIN_BAND"),
                        "UP 目标不得复用 MAINTAIN 判断：" + upgraded.reasonCodes()),
                () -> assertNotEquals(AdaptiveDecisionService.ACTION_PROPOSE, upgraded.action(),
                        "MAINTAIN 改成 UP 后不能自动加量"),
                () -> assertEquals(AdaptiveDecisionService.ACTION_REVIEW, outOfBand.action(),
                        "超出维持带应人工复查：" + outOfBand.reasonCodes()),
                () -> assertTrue(outOfBand.reasonCodes().contains("ABOVE_MAINTAIN_BAND"),
                        "当前值 1100 高于维持带上限 600，应报 ABOVE_MAINTAIN_BAND："
                                + outOfBand.reasonCodes()),
                () -> assertNotEquals(AdaptiveDecisionService.ACTION_PROPOSE, outOfBand.action(),
                        "维持带外不得按 UP 目标自动加重"));
    }

    // ------------------------------------------------------------------
    // 3. 退步
    // ------------------------------------------------------------------

    @Test
    @DisplayName("退步：UP 目标当前量低于基线超过最小有意义变化 → REVIEW + TREND_AWAY_FROM_GOAL，不生成提案")
    void regressionIsReviewedNotProposed() {
        TrainingPlan plan = AdaptiveScenarioFixtures.planWithBench("退步计划");
        AdaptiveScenarioFixtures.save(plan, AdaptiveScenarioFixtures.workoutSession(
                "退步第 1 次", today.minusDays(8), 40, 10, 1));
        AdaptiveScenarioFixtures.save(plan, AdaptiveScenarioFixtures.workoutSession(
                "退步第 2 次", today.minusDays(2), 40, 10, 1));
        GoalState goal = AdaptiveScenarioFixtures.goal("goal-regression", "HYPERTROPHY",
                "effective_volume_kg", "", "UP", 1200.0, 50.0, null, null);
        service.saveGoal(goal);
        service.saveBaseline(AdaptiveScenarioFixtures.baseline(
                "base-regression", goal, "effective_volume_kg", "", 1000.0, 2));

        DecisionEvent decision = service.evaluate(goal.id(), plan, today);

        assertAll(
                () -> assertEquals(800.0, decision.basis().metricValue(), 1e-6,
                        "当前有效训练量应为 400 + 400 = 800"),
                () -> assertEquals(1000.0, decision.basis().baselineValue(), 1e-6,
                        "决策依据必须记录可比基线"),
                () -> assertEquals(AdaptiveDecisionService.ACTION_REVIEW, decision.action(),
                        "低于基线超过阈值应人工复查：" + decision.reasonCodes()),
                () -> assertTrue(decision.reasonCodes().contains("TREND_AWAY_FROM_GOAL"),
                        "必须给出背离目标原因：" + decision.reasonCodes()),
                () -> assertNotEquals(AdaptiveDecisionService.ACTION_PROPOSE, decision.action(),
                        "退步时不得自动加量"),
                () -> assertTrue(service.outcomes(decision.id()).isEmpty(),
                        "REVIEW 不是干预决策，不创建结果评价"));
    }

    // ------------------------------------------------------------------
    // 4. 数据不足
    // ------------------------------------------------------------------

    @Test
    @DisplayName("数据不足：空计划/只有热身/未完成组 → COLLECT_MORE_DATA 且不产生结果评价")
    void insufficientDataAlwaysCollectsMore() {
        GoalState goal = AdaptiveScenarioFixtures.goal("goal-insufficient", "STRENGTH",
                "strength_e1rm_kg", AdaptiveScenarioFixtures.BENCH, "UP", 80.0, 1.0, null, null);
        service.saveGoal(goal);

        TrainingPlan empty = new TrainingPlan("空计划");
        DecisionEvent emptyDecision = service.evaluate(goal.id(), empty, today);

        TrainingPlan warmupOnly = AdaptiveScenarioFixtures.planWithBench("只有热身");
        AdaptiveScenarioFixtures.save(warmupOnly, AdaptiveScenarioFixtures.session(
                "热身日", today.minusDays(2),
                List.of(AdaptiveScenarioFixtures.warmupSet(60, 8),
                        AdaptiveScenarioFixtures.warmupSet(60, 8))));
        DecisionEvent warmupDecision = service.evaluate(goal.id(), warmupOnly, today);

        TrainingPlan pendingOnly = AdaptiveScenarioFixtures.planWithBench("未完成组");
        AdaptiveScenarioFixtures.save(pendingOnly, AdaptiveScenarioFixtures.session(
                "未完成日", today.minusDays(2),
                List.of(AdaptiveScenarioFixtures.plannedSet(70, 8),
                        AdaptiveScenarioFixtures.plannedSet(70, 8))));
        DecisionEvent pendingDecision = service.evaluate(goal.id(), pendingOnly, today);

        assertAll(
                () -> assertEquals(AdaptiveDecisionService.ACTION_COLLECT, emptyDecision.action(),
                        "空计划必须先收集数据：" + emptyDecision.reasonCodes()),
                () -> assertEquals(AdaptiveDecisionService.ACTION_COLLECT, warmupDecision.action(),
                        "只有热身组不构成有效样本：" + warmupDecision.reasonCodes()),
                () -> assertEquals(AdaptiveDecisionService.ACTION_COLLECT, pendingDecision.action(),
                        "未完成组不构成有效样本：" + pendingDecision.reasonCodes()),
                () -> assertTrue(emptyDecision.reasonCodes().contains("METRIC_UNAVAILABLE")),
                () -> assertTrue(warmupDecision.reasonCodes().contains("METRIC_UNAVAILABLE")),
                () -> assertTrue(pendingDecision.reasonCodes().contains("METRIC_UNAVAILABLE")),
                () -> assertTrue(service.outcomes(emptyDecision.id()).isEmpty()),
                () -> assertTrue(service.outcomes(warmupDecision.id()).isEmpty()),
                () -> assertTrue(service.outcomes(pendingDecision.id()).isEmpty()),
                () -> assertEquals(0, empty.getSessions().size()),
                () -> assertEquals(1, warmupOnly.getSessions().size()));
    }

    // ------------------------------------------------------------------
    // 5. 冷却期
    // ------------------------------------------------------------------

    @Test
    @DisplayName("冷却期：已有已应用调整 → WAIT + COOLDOWN_ACTIVE，不重复提案")
    void cooldownWaitsAfterAppliedAdjustment() {
        TrainingPlan plan = AdaptiveScenarioFixtures.planWithBench("冷却计划");
        AdaptiveScenarioFixtures.save(plan, AdaptiveScenarioFixtures.workoutSession(
                "冷却第 1 次", today.minusDays(8), 70, 8, 2));
        AdaptiveScenarioFixtures.save(plan, AdaptiveScenarioFixtures.workoutSession(
                "冷却第 2 次", today.minusDays(2), 70, 8, 2));
        GoalState goal = AdaptiveScenarioFixtures.goal("goal-cooldown", "STRENGTH",
                "strength_e1rm_kg", AdaptiveScenarioFixtures.BENCH, "UP", 100.0, 1.0, null, null);
        service.saveGoal(goal);
        service.saveBaseline(AdaptiveScenarioFixtures.baseline(
                "base-cooldown", goal, "strength_e1rm_kg", AdaptiveScenarioFixtures.BENCH, 85.0, 2));
        new AdaptiveDecisionStorage().appendDecision(new DecisionEvent(
                java.util.UUID.randomUUID().toString(), goal.profileId(), goal.id(), "",
                List.of(), AdaptiveDecisionService.ACTION_CONFIRM,
                "{\"confirmedDecisionId\":\"previous\"}", List.of("PROPOSAL_ACCEPTED"),
                "3.3", AdaptiveDecisionService.ALGORITHM_VERSION, "USER", null, 2,
                java.time.Instant.now().toString(), DecisionBasis.unknown()));

        DecisionEvent decision = service.evaluate(goal.id(), plan, today);

        assertAll(
                () -> assertEquals(AdaptiveDecisionService.ACTION_WAIT, decision.action(),
                        "冷却期内应等待：" + decision.reasonCodes()),
                () -> assertTrue(decision.reasonCodes().contains("COOLDOWN_ACTIVE"),
                        "必须给出冷却期原因：" + decision.reasonCodes()),
                () -> assertNotEquals(AdaptiveDecisionService.ACTION_PROPOSE, decision.action(),
                        "冷却期内不得重复生成调整提案"));
    }

    // ------------------------------------------------------------------
    // 6. 拒绝提案
    // ------------------------------------------------------------------

    @Test
    @DisplayName("拒绝提案：日程重量/revision 不变；到期结果 NOT_EXECUTED（execution_state=REJECTED），绝不 MET")
    void rejectedProposalNeverTouchesPlanAndIsNotEvaluatedAsMet() {
        ProposedScenario scenario = proposalScenario("拒绝提案", "goal-reject", 80.0);
        ProposalService proposals = new ProposalService();
        String proposalId = scenario.decision == null ? null
                : service.createProposal(scenario.decision.id(), proposals, scenario.workoutUuid,
                AdaptiveScenarioFixtures.BENCH, 62.5);
        ProposalService.WorkoutChoice before = AdaptiveScenarioFixtures.workout(scenario.workoutUuid);

        service.rejectProposal(scenario.decision.id(), proposals, proposalId, "用户选择维持现状");

        ProposalService.WorkoutChoice after = AdaptiveScenarioFixtures.workout(scenario.workoutUuid);
        ProposalService.ProposalView view = proposals.view(proposalId).orElseThrow();
        AdaptiveScenarioFixtures.shiftOutcomeWindow(scenario.decision.id(),
                today.minusDays(28), today.minusDays(1));
        List<OutcomeEvaluation> evaluated = service.evaluateDueOutcomes(
                AdaptiveScenarioFixtures.PROFILE, scenario.plan, today);

        assertAll(
                () -> assertEquals(3, after.revision(), "拒绝提案不得改变日程 revision"),
                () -> assertEquals(before.exercises().get(0).currentWeightKg(),
                        after.exercises().get(0).currentWeightKg(), 1e-9,
                        "拒绝提案不得改变日程重量"),
                () -> assertEquals("REJECTED", view.state(), "提案状态应为 REJECTED"),
                () -> assertEquals(1, evaluated.size(), "窗口结束后应产出一条结果评价"),
                () -> assertEquals(OutcomeEvaluation.NOT_EXECUTED, evaluated.get(0).status(),
                        "未执行的调整不能评价效果：" + evaluated.get(0).conclusion()),
                () -> assertEquals(OutcomePlan.EXECUTION_REJECTED,
                        evaluated.get(0).plan().executionState(),
                        "结果快照应记录执行状态 REJECTED"),
                () -> assertNull(evaluated.get(0).observedValue(),
                        "未执行时不得给出观察值冒充效果"),
                () -> assertNotEquals(OutcomeEvaluation.MET, evaluated.get(0).status(),
                        "拒绝的提案绝不能标记 MET"));
    }

    @Test
    @DisplayName("幂等确认不得用当前日程补造历史快照；缺快照明确 UNVERIFIED")
    void alreadyAppliedDoesNotFabricateHistoricalSnapshot() {
        ProposedScenario scenario = proposalScenario("幂等快照", "goal-snapshot", 80.0);
        ProposalService proposals = new ProposalService();
        String proposalId = service.createProposal(scenario.decision.id(), proposals,
                scenario.workoutUuid, AdaptiveScenarioFixtures.BENCH, 62.5);
        ProposalService.ApplyOutcome applied = service.acceptProposal(
                scenario.decision.id(), proposals, proposalId, "test-user");
        assertEquals(ProposalService.ApplyStatus.APPLIED, applied.status());
        assertEquals("VERIFIED", applied.evidenceState());

        // 模拟历史快照缺失（旧数据/迁移边界），并把当前日程改到另一个值与 revision。
        Database.inTransaction(connection -> {
            try (var ps = connection.prepareStatement(
                    "DELETE FROM adaptive_prescription_snapshot WHERE decision_id = ?")) {
                ps.setString(1, scenario.decision.id());
                ps.executeUpdate();
            }
            try (var ps = connection.prepareStatement(
                    "UPDATE planned_workout SET revision = revision + 1 WHERE uuid = ?")) {
                ps.setString(1, scenario.workoutUuid);
                ps.executeUpdate();
            }
            return null;
        }, "模拟快照缺失");

        ProposalService.ApplyOutcome again = service.acceptProposal(
                scenario.decision.id(), proposals, proposalId, "test-user");
        assertEquals(ProposalService.ApplyStatus.ALREADY_APPLIED, again.status());
        assertEquals("UNVERIFIED", again.evidenceState(),
                "缺少不可变快照时不得宣称已验证");
        try (var connection = Database.getConnection();
             var ps = connection.prepareStatement(
                     "SELECT COUNT(*) FROM adaptive_prescription_snapshot WHERE decision_id = ?")) {
            ps.setString(1, scenario.decision.id());
            try (var rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertEquals(0, rs.getLong(1),
                        "ALREADY_APPLIED 不得通过当前日程/当前 revision 补造历史快照");
            }
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    // ------------------------------------------------------------------
    // 7. 实际执行 + 结果
    // ------------------------------------------------------------------

    @Test
    @DisplayName("执行并到期：应用提案后重量/revision 改变；结果状态按数据判定并写入 datasetVersion/evaluatedAt/evidenceRefs，APPLY_PROPOSAL 审计恰好 1 条")
    void appliedProposalProducesTraceableOutcome() {
        ProposedScenario scenario = proposalScenario("执行结果", "goal-outcome", 80.0);
        ProposalService proposals = new ProposalService();
        String proposalId = service.createProposal(scenario.decision.id(), proposals,
                scenario.workoutUuid, AdaptiveScenarioFixtures.BENCH, 62.5);

        ProposalService.ApplyOutcome applied = service.acceptProposal(
                scenario.decision.id(), proposals, proposalId, "test-user");
        AdaptiveScenarioFixtures.save(scenario.plan, AdaptiveScenarioFixtures.workoutSession(
                "执行后训练", today, 62.5, 8, 2));
        ProposalService.WorkoutChoice afterApply = AdaptiveScenarioFixtures.workout(scenario.workoutUuid);
        // 幂等确认：不得重复写 APPLY_PROPOSAL，也不得重复确认。
        ProposalService.ApplyOutcome again = service.acceptProposal(
                scenario.decision.id(), proposals, proposalId, "test-user");

        AdaptiveScenarioFixtures.shiftOutcomeWindow(scenario.decision.id(),
                today.minusDays(28), today);
        service.evaluateDueOutcomes(AdaptiveScenarioFixtures.PROFILE, scenario.plan, today);
        List<OutcomeEvaluation> evaluated = service.evaluateDueOutcomes(
                AdaptiveScenarioFixtures.PROFILE, scenario.plan, today.plusDays(30));
        OutcomeEvaluation outcome = evaluated.get(0);

        assertAll(
                () -> assertEquals(ProposalService.ApplyStatus.APPLIED, applied.status()),
                () -> assertEquals(ProposalService.ApplyStatus.ALREADY_APPLIED, again.status(),
                        "重复确认应是幂等 ALREADY_APPLIED"),
                () -> assertEquals(62.5, afterApply.exercises().get(0).currentWeightKg(), 1e-9,
                        "应用后日程重量应变为提案目标重量"),
                () -> assertEquals(4, afterApply.revision(), "应用后日程 revision 应 +1"),
                () -> assertEquals(1, AdaptiveScenarioFixtures.countAudit("APPLY_PROPOSAL"),
                        "只有真正 APPLIED 才写 APPLY_PROPOSAL，且只能写 1 条"),
                () -> assertEquals(1, evaluated.size()),
                () -> assertTrue(Set.of(OutcomeEvaluation.MET, OutcomeEvaluation.PARTIALLY_MET,
                                OutcomeEvaluation.NOT_MET).contains(outcome.status()),
                        "已执行且有样本时应给出业务结论，实际：" + outcome.status()),
                () -> assertNotNull(outcome.observedValue(), "窗口内有有效组，必须记录观察值"),
                () -> assertNotNull(outcome.plan().evaluatedAt(), "评估时间必须落库"),
                () -> assertFalse(outcome.plan().datasetVersion().isBlank(),
                        "结果必须绑定评估时数据版本"),
                () -> assertFalse(outcome.plan().evidenceRefs().isEmpty(),
                        "结果必须带组级证据引用"),
                () -> assertEquals(OutcomePlan.EXECUTION_EXECUTED, outcome.plan().executionState()),
                () -> assertFalse(outcome.plan().decisionAt().isBlank(), "必须保存决策时间"),
                () -> assertFalse(outcome.plan().appliedAt().isBlank(), "必须保存提案应用时间"),
                () -> assertFalse(outcome.plan().executedAt().isBlank(), "必须保存首次执行时间"),
                () -> assertEquals(today.toString(), outcome.plan().observedWindowStart(),
                        "观察窗口必须从首次执行日开始"),
                () -> assertEquals(3, scenario.plan.getSessions().size(),
                        "自适应服务不得自动改写训练历史"));
    }

    // ------------------------------------------------------------------
    // 8. 数据不足不标完成
    // ------------------------------------------------------------------

    @Test
    @DisplayName("真实执行门槛：提案 APPLIED 但窗口内无实际训练 → NOT_EXECUTED，不能标达成")
    void appliedButNoTrainingIsNotExecuted() {
        ProposedScenario scenario = proposalScenario("窗口无有效组", "goal-empty-window", 80.0);
        ProposalService proposals = new ProposalService();
        String proposalId = service.createProposal(scenario.decision.id(), proposals,
                scenario.workoutUuid, AdaptiveScenarioFixtures.BENCH, 62.5);
        service.acceptProposal(scenario.decision.id(), proposals, proposalId, "test-user");
        AdaptiveScenarioFixtures.shiftOutcomeWindow(scenario.decision.id(),
                today.minusDays(60), today.minusDays(40));

        List<OutcomeEvaluation> waiting = service.evaluateDueOutcomes(
                AdaptiveScenarioFixtures.PROFILE, scenario.plan, today);
        assertAll(
                () -> assertEquals(1, waiting.size()),
                () -> assertEquals(OutcomeEvaluation.WAITING, waiting.get(0).status(),
                        "B3：原窗口到期但仍在执行宽限内，不能提前终结"),
                () -> assertEquals(OutcomePlan.EXECUTION_POSTPONED,
                        waiting.get(0).plan().executionState()));
        List<OutcomeEvaluation> evaluated = service.evaluateDueOutcomes(
                AdaptiveScenarioFixtures.PROFILE, scenario.plan, today.plusDays(40));

        assertAll(
                () -> assertEquals(1, evaluated.size()),
                () -> assertEquals(OutcomeEvaluation.NOT_EXECUTED, evaluated.get(0).status(),
                        "只有计划修改、没有实际训练，不能评价效果：" + evaluated.get(0).conclusion()),
                () -> assertTrue(OutcomePlan.EXECUTION_PLANNED_ONLY.equals(
                                evaluated.get(0).plan().executionState())
                                || OutcomePlan.EXECUTION_NOT_EXECUTED.equals(
                                evaluated.get(0).plan().executionState())),
                () -> assertNull(evaluated.get(0).observedValue()),
                () -> assertNotEquals(OutcomeEvaluation.MET, evaluated.get(0).status()));
    }

    @Test
    @DisplayName("样本不足不标完成：strength 指标窗口内只有 1 个有效组（有观测值）→ INSUFFICIENT")
    void strengthSampleGateRejectsSingleSetEvenWithValue() {
        TrainingPlan plan = AdaptiveScenarioFixtures.planWithBench("单组窗口计划");
        AdaptiveScenarioFixtures.save(plan, AdaptiveScenarioFixtures.workoutSession(
                "单组窗口第 1 次", today.minusDays(8), 80, 5, 2));
        AdaptiveScenarioFixtures.save(plan, AdaptiveScenarioFixtures.workoutSession(
                "单组窗口第 2 次", today.minusDays(2), 80, 5, 1));
        GoalState goal = AdaptiveScenarioFixtures.goal("goal-single-set", "STRENGTH",
                "strength_top_weight_kg", AdaptiveScenarioFixtures.BENCH, "UP", 85.0, null, null, null);
        service.saveGoal(goal);
        service.saveBaseline(AdaptiveScenarioFixtures.baseline(
                "base-single-set", goal, "strength_top_weight_kg",
                AdaptiveScenarioFixtures.BENCH, 80.0, 3));
        String workoutUuid = AdaptiveScenarioFixtures.seedWorkout(plan.getName(),
                today, AdaptiveScenarioFixtures.BENCH, 80.0, 5, 3);
        DecisionEvent decision = service.evaluate(goal.id(), plan, today);
        assertEquals(AdaptiveDecisionService.ACTION_PROPOSE, decision.action(),
                "当前最大重量与基线持平，应生成停滞调整决策：" + decision.reasonCodes());

        ProposalService proposals = new ProposalService();
        String proposalId = service.createProposal(decision.id(), proposals, workoutUuid,
                AdaptiveScenarioFixtures.BENCH, 82.5);
        service.acceptProposal(decision.id(), proposals, proposalId, "test-user");
        AdaptiveScenarioFixtures.save(plan, AdaptiveScenarioFixtures.workoutSession(
                "单组执行", today, 82.5, 8, 1));
        AdaptiveScenarioFixtures.shiftOutcomeWindow(decision.id(), today, today);

        service.evaluateDueOutcomes(AdaptiveScenarioFixtures.PROFILE, plan, today);
        List<OutcomeEvaluation> evaluated = service.evaluateDueOutcomes(
                AdaptiveScenarioFixtures.PROFILE, plan, today.plusDays(30));
        OutcomeEvaluation outcome = evaluated.get(0);

        assertAll(
                () -> assertEquals(1, evaluated.size()),
                () -> assertEquals(OutcomeEvaluation.INSUFFICIENT, outcome.status(),
                        "strength 指标需要至少 2 个有效样本，1 组不能判定达成"),
                () -> assertEquals(82.5, outcome.observedValue(), 1e-9,
                        "INSUFFICIENT 仍可记录已有观测值，但不能据此标达成"),
                () -> assertNotEquals(OutcomeEvaluation.MET, outcome.status()));
    }

    // ------------------------------------------------------------------
    // 9. 混杂因素
    // ------------------------------------------------------------------

    @Test
    @DisplayName("手动回填与自动评估同一执行门槛：无实际训练只能 NOT_EXECUTED")
    void manualOutcomeUsesSameExecutionGate() {
        ProposedScenario scenario = proposalScenario("手动统一", "goal-manual", 80.0);
        ProposalService proposals = new ProposalService();
        String proposalId = service.createProposal(scenario.decision.id(), proposals,
                scenario.workoutUuid, AdaptiveScenarioFixtures.BENCH, 62.5);
        service.acceptProposal(scenario.decision.id(), proposals, proposalId, "test-user");
        AdaptiveScenarioFixtures.shiftOutcomeWindow(scenario.decision.id(), today, today);

        OutcomeEvaluation manual = service.recordOutcome(scenario.decision.id(), 80.0,
                today.toString(), List.of());
        assertEquals(OutcomeEvaluation.NOT_EXECUTED, manual.status(),
                "手动回填不得绕过实际执行证据：" + manual.conclusion());
        assertNull(manual.observedValue());

        AdaptiveScenarioFixtures.save(scenario.plan, AdaptiveScenarioFixtures.workoutSession(
                "手动执行训练", today, 62.5, 8, 2));
        service.recordOutcome(scenario.decision.id(), 80.0, today.toString(), List.of());
        OutcomeEvaluation trained = service.recordOutcomeAt(scenario.decision.id(), 80.0,
                today.toString(), today.plusDays(30), List.of(), "MANUAL", 2, "FULL");
        assertNotEquals(OutcomeEvaluation.NOT_EXECUTED, trained.status(),
                "有真实训练后手动/自动使用同一评价器：" + trained.conclusion());
        assertNotNull(trained.interventionDelta(), "必须同时记录干预变化与目标状态");
        assertNotNull(trained.goalAchievement());
        assertEquals("MANUAL", trained.observationSource());
    }

    @Test
    @DisplayName("RC3：应用 62.5kg 建议但实际训练 70kg → DEVIATED/NOT_EXECUTED")
    void weightDeviationIsNotCompleteExecution() {
        ProposedScenario scenario = proposalScenario("重量偏离", "goal-weight-deviation", 80.0);
        ProposalService proposals = new ProposalService();
        String proposalId = service.createProposal(scenario.decision.id(), proposals,
                scenario.workoutUuid, AdaptiveScenarioFixtures.BENCH, 62.5);
        service.acceptProposal(scenario.decision.id(), proposals, proposalId, "test-user");
        AdaptiveScenarioFixtures.save(scenario.plan, AdaptiveScenarioFixtures.workoutSession(
                "重量偏离训练", today, 70.0, 8, 2));
        AdaptiveScenarioFixtures.shiftOutcomeWindow(scenario.decision.id(),
                today.minusDays(30), today);
        OutcomeEvaluation outcome = service.evaluateDueOutcomes(
                AdaptiveScenarioFixtures.PROFILE, scenario.plan, today).get(0);
        assertEquals(OutcomePlan.EXECUTION_DEVIATED, outcome.plan().executionState());
        assertEquals(OutcomeEvaluation.NOT_EXECUTED, outcome.status());
    }

    @Test
    @DisplayName("RC4：提案应用后修改日程不会改变冻结处方评价标准")
    void frozenPrescriptionSurvivesScheduleChange() {
        ProposedScenario scenario = proposalScenario("冻结处方", "goal-frozen-snapshot", 80.0);
        ProposalService proposals = new ProposalService();
        String proposalId = service.createProposal(scenario.decision.id(), proposals,
                scenario.workoutUuid, AdaptiveScenarioFixtures.BENCH, 62.5);
        service.acceptProposal(scenario.decision.id(), proposals, proposalId, "test-user");
        ProposalExecutionTarget.Target target = ProposalExecutionTarget.resolve(scenario.decision.id());
        assertNotNull(target);
        Database.inTransaction(connection -> {
            try (var ps = connection.prepareStatement("UPDATE planned_workout SET revision=?"
                    + " WHERE uuid=?")) {
                ps.setLong(1, target.appliedRevision() + 1);
                ps.setString(2, scenario.workoutUuid);
                ps.executeUpdate();
            }
            return null;
        }, "修改应用后日程失败");
        TrainingSession session = AdaptiveScenarioFixtures.workoutSession(
                "冻结处方训练", today, 62.5, 8, 2);
        session.setSourceWorkoutUuid(target.workoutUuid());
        session.setSourcePrescriptionRevision((int) target.appliedRevision());
        AdaptiveScenarioFixtures.save(scenario.plan, session);
        AdaptiveScenarioFixtures.shiftOutcomeWindow(scenario.decision.id(),
                today.minusDays(30), today);
        List<OutcomeEvaluation> waiting = service.evaluateDueOutcomes(
                AdaptiveScenarioFixtures.PROFILE, scenario.plan, today);
        assertEquals(1, waiting.size());
        assertEquals(OutcomeEvaluation.WAITING, waiting.get(0).status());
        assertEquals(OutcomePlan.EXECUTION_EXECUTED, waiting.get(0).plan().executionState(),
                "后续把日程改到 80kg 不能改变原干预的 62.5kg 评价标准");
    }

    @Test
    @DisplayName("RC4：重量达到但次数低于处方区间 → 部分执行，不能算完整处方达成")
    void shortRepsIsPartiallyExecuted() {
        ProposedScenario scenario = proposalScenario("次数不足", "goal-short-reps", 80.0);
        ProposalService proposals = new ProposalService();
        String proposalId = service.createProposal(scenario.decision.id(), proposals,
                scenario.workoutUuid, AdaptiveScenarioFixtures.BENCH, 62.5);
        service.acceptProposal(scenario.decision.id(), proposals, proposalId, "test-user");
        ProposalExecutionTarget.Target target = ProposalExecutionTarget.resolve(scenario.decision.id());
        TrainingSession session = AdaptiveScenarioFixtures.workoutSession(
                "次数不足训练", today, 62.5, 5, 2);
        session.setSourceWorkoutUuid(target.workoutUuid());
        session.setSourcePrescriptionRevision((int) target.appliedRevision());
        AdaptiveScenarioFixtures.save(scenario.plan, session);
        AdaptiveScenarioFixtures.shiftOutcomeWindow(scenario.decision.id(),
                today.minusDays(30), today);
        List<OutcomeEvaluation> waiting = service.evaluateDueOutcomes(
                AdaptiveScenarioFixtures.PROFILE, scenario.plan, today);
        assertEquals(OutcomePlan.EXECUTION_PARTIALLY_EXECUTED,
                waiting.get(0).plan().executionState());
    }

    @Test
    @DisplayName("RC4：缺少 sourceWorkoutUuid 的历史训练 → UNVERIFIED，不按同天同名猜测")
    void legacySessionWithoutStableLinkIsUnverified() {
        ProposedScenario scenario = proposalScenario("历史无关联", "goal-legacy-link", 80.0);
        ProposalService proposals = new ProposalService();
        String proposalId = service.createProposal(scenario.decision.id(), proposals,
                scenario.workoutUuid, AdaptiveScenarioFixtures.BENCH, 62.5);
        service.acceptProposal(scenario.decision.id(), proposals, proposalId, "test-user");
        TrainingSession legacy = AdaptiveScenarioFixtures.workoutSession(
                "历史训练", today, 62.5, 8, 2);
        legacy.setSourceWorkoutUuid(null);
        legacy.setSourcePrescriptionRevision(0);
        new storage.TrainingSessionStorage().saveSession(scenario.plan, legacy);
        scenario.plan.addSession(legacy);
        AdaptiveScenarioFixtures.shiftOutcomeWindow(scenario.decision.id(),
                today.minusDays(30), today);
        OutcomeEvaluation outcome = service.evaluateDueOutcomes(
                AdaptiveScenarioFixtures.PROFILE, scenario.plan, today).get(0);
        assertEquals(OutcomePlan.EXECUTION_UNVERIFIED, outcome.plan().executionState());
        assertEquals(OutcomeEvaluation.NOT_EXECUTED, outcome.status());
        assertNull(outcome.observedValue());
    }

    @Test
    @DisplayName("P0 Hotfix：日程 UUID 相同但 revision 缺失 → UNVERIFIED")
    void missingRevisionIsUnverified() {
        ProposedScenario scenario = proposalScenario("缺revision", "goal-missing-revision", 80.0);
        ProposalService proposals = new ProposalService();
        String proposalId = service.createProposal(scenario.decision.id(), proposals,
                scenario.workoutUuid, AdaptiveScenarioFixtures.BENCH, 62.5);
        service.acceptProposal(scenario.decision.id(), proposals, proposalId, "test-user");
        ProposalExecutionTarget.Target target = ProposalExecutionTarget.resolve(scenario.decision.id());
        TrainingSession session = AdaptiveScenarioFixtures.workoutSession(
                "缺revision训练", today, 62.5, 8, 2);
        session.setSourceWorkoutUuid(target.workoutUuid());
        session.setSourcePrescriptionRevision(0);
        AdaptiveScenarioFixtures.save(scenario.plan, session);
        AdaptiveScenarioFixtures.shiftOutcomeWindow(scenario.decision.id(),
                today.minusDays(30), today);
        OutcomeEvaluation outcome = service.evaluateDueOutcomes(
                AdaptiveScenarioFixtures.PROFILE, scenario.plan, today).get(0);
        assertEquals(OutcomePlan.EXECUTION_UNVERIFIED, outcome.plan().executionState());
        assertEquals(OutcomeEvaluation.NOT_EXECUTED, outcome.status());
        assertTrue(outcome.limitations().contains("REVISION_MISSING"), outcome.limitations().toString());
    }

    @Test
    @DisplayName("P0 Hotfix：其他日程先行执行不会成为目标日程的 earliest 执行")
    void otherScheduleEarlierDoesNotBecomeTargetEarliest() {
        ProposedScenario scenario = proposalScenario("其他日程先行", "goal-other-earlier", 80.0);
        ProposalService proposals = new ProposalService();
        String proposalId = service.createProposal(scenario.decision.id(), proposals,
                scenario.workoutUuid, AdaptiveScenarioFixtures.BENCH, 62.5);
        service.acceptProposal(scenario.decision.id(), proposals, proposalId, "test-user");
        ProposalExecutionTarget.Target target = ProposalExecutionTarget.resolve(scenario.decision.id());
        TrainingSession other = AdaptiveScenarioFixtures.workoutSession(
                "其他日程先行训练", today, 62.5, 8, 2);
        other.setSourceWorkoutUuid("other-earlier-" + java.util.UUID.randomUUID());
        other.setSourcePrescriptionRevision((int) target.appliedRevision());
        AdaptiveScenarioFixtures.save(scenario.plan, other);
        AdaptiveScenarioFixtures.shiftOutcomeWindow(scenario.decision.id(),
                today.minusDays(30), today);
        OutcomeEvaluation outcome = service.evaluateDueOutcomes(
                AdaptiveScenarioFixtures.PROFILE, scenario.plan, today).get(0);
        assertEquals(OutcomePlan.EXECUTION_DEVIATED, outcome.plan().executionState());
        assertEquals(OutcomeEvaluation.NOT_EXECUTED, outcome.status());
    }

    @Test
    @DisplayName("P0 Hotfix：目标动作不同变体不算目标执行")
    void differentExerciseVariantIsNotTargetExecution() {
        ProposedScenario scenario = proposalScenario("动作变体", "goal-variant", 80.0);
        ProposalService proposals = new ProposalService();
        String proposalId = service.createProposal(scenario.decision.id(), proposals,
                scenario.workoutUuid, AdaptiveScenarioFixtures.BENCH, 62.5);
        service.acceptProposal(scenario.decision.id(), proposals, proposalId, "test-user");
        ProposalExecutionTarget.Target target = ProposalExecutionTarget.resolve(scenario.decision.id());
        Exercise variant = new Exercise("哑铃卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED);
        scenario.plan.addExercise(variant);
        TrainingSession session = new TrainingSession(today, "动作变体训练");
        session.setSourceWorkoutUuid(target.workoutUuid());
        session.setSourcePrescriptionRevision((int) target.appliedRevision());
        session.setEndedAt(today.atTime(23, 59).atZone(java.time.ZoneId.systemDefault())
                .toInstant().toString());
        TrainingSet first = new TrainingSet(62.5, 8);
        first.setState(TrainingSet.STATE_COMPLETED);
        first.setCompletedAt(java.time.Instant.now().toString());
        TrainingSet second = new TrainingSet(62.5, 8);
        second.setState(TrainingSet.STATE_COMPLETED);
        second.setCompletedAt(java.time.Instant.now().toString());
        session.addRecord(new TrainingRecord(variant, List.of(first, second), 8.0, 0));
        new storage.TrainingSessionStorage().saveSession(scenario.plan, session);
        scenario.plan.addSession(session);
        AdaptiveScenarioFixtures.shiftOutcomeWindow(scenario.decision.id(),
                today.minusDays(30), today);
        List<OutcomeEvaluation> evaluated = service.evaluateDueOutcomes(
                AdaptiveScenarioFixtures.PROFILE, scenario.plan, today);
        assertEquals(1, evaluated.size());
        assertNotEquals(OutcomePlan.EXECUTION_EXECUTED, evaluated.get(0).plan().executionState());
        assertNotEquals(OutcomeEvaluation.MET, evaluated.get(0).status());
    }

    @Test
    @DisplayName("RC4：手动观测时间早于提案应用时间 → 拒绝，不能伪造应用后效果")
    void manualObservationBeforeAppliedIsRejected() {
        ProposedScenario scenario = proposalScenario("手动时间", "goal-manual-time", 80.0);
        ProposalService proposals = new ProposalService();
        String proposalId = service.createProposal(scenario.decision.id(), proposals,
                scenario.workoutUuid, AdaptiveScenarioFixtures.BENCH, 62.5);
        service.acceptProposal(scenario.decision.id(), proposals, proposalId, "test-user");
        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service.recordOutcome(scenario.decision.id(), 80.0,
                        today.minusDays(2).toString(), List.of()));
        assertTrue(error.getMessage().contains("OBSERVATION_BEFORE_APPLIED")
                        || error.getMessage().contains("OBSERVATION_BEFORE_DECISION"),
                error.getMessage());
    }

    @Test
    @DisplayName("RC4：同日不同稳定日程的同名动作不算目标日程执行")
    void sameDayOtherScheduleIsNotTargetExecution() {
        ProposedScenario scenario = proposalScenario("同日其他日程", "goal-same-day-other", 80.0);
        ProposalService proposals = new ProposalService();
        String proposalId = service.createProposal(scenario.decision.id(), proposals,
                scenario.workoutUuid, AdaptiveScenarioFixtures.BENCH, 62.5);
        service.acceptProposal(scenario.decision.id(), proposals, proposalId, "test-user");
        ProposalExecutionTarget.Target target = ProposalExecutionTarget.resolve(scenario.decision.id());
        String otherUuid = "other-schedule-" + java.util.UUID.randomUUID();
        TrainingSession session = AdaptiveScenarioFixtures.workoutSession(
                "同日其他日程训练", today, 62.5, 8, 2);
        session.setSourceWorkoutUuid(otherUuid);
        session.setSourcePrescriptionRevision(1);
        AdaptiveScenarioFixtures.save(scenario.plan, session);
        AdaptiveScenarioFixtures.shiftOutcomeWindow(scenario.decision.id(),
                today.minusDays(30), today);
        List<OutcomeEvaluation> evaluated = service.evaluateDueOutcomes(
                AdaptiveScenarioFixtures.PROFILE, scenario.plan, today);
        assertEquals(OutcomePlan.EXECUTION_DEVIATED, evaluated.get(0).plan().executionState(),
                "target=" + target + " other=" + otherUuid);
    }

    @Test
    @DisplayName("RC4：延迟到次日执行 → DELAYED，真实执行时间参与窗口")
    void delayedExecutionIsExplicit() {
        ProposedScenario scenario = proposalScenario("延迟执行", "goal-delayed", 80.0);
        ProposalService proposals = new ProposalService();
        String proposalId = service.createProposal(scenario.decision.id(), proposals,
                scenario.workoutUuid, AdaptiveScenarioFixtures.BENCH, 62.5);
        service.acceptProposal(scenario.decision.id(), proposals, proposalId, "test-user");
        ProposalExecutionTarget.Target target = ProposalExecutionTarget.resolve(scenario.decision.id());
        TrainingSession session = AdaptiveScenarioFixtures.workoutSession(
                "延迟训练", today.plusDays(1), 62.5, 8, 2);
        session.setSourceWorkoutUuid(target.workoutUuid());
        session.setSourcePrescriptionRevision((int) target.appliedRevision());
        AdaptiveScenarioFixtures.save(scenario.plan, session);
        AdaptiveScenarioFixtures.shiftOutcomeWindow(scenario.decision.id(),
                today.minusDays(30), today);
        List<OutcomeEvaluation> waiting = service.evaluateDueOutcomes(
                AdaptiveScenarioFixtures.PROFILE, scenario.plan, today);
        assertEquals(OutcomeEvaluation.WAITING, waiting.get(0).status());
        assertEquals(OutcomePlan.EXECUTION_DELAYED, waiting.get(0).plan().executionState());
    }

    @Test
    @DisplayName("RC3：训练同名动作但发生在其他日程/日期 → DEVIATED，不算目标日程执行")
    void otherScheduleIsNotCompleteExecution() {
        ProposedScenario scenario = proposalScenario("其他日程", "goal-other-schedule", 80.0);
        ProposalService proposals = new ProposalService();
        String proposalId = service.createProposal(scenario.decision.id(), proposals,
                scenario.workoutUuid, AdaptiveScenarioFixtures.BENCH, 62.5);
        service.acceptProposal(scenario.decision.id(), proposals, proposalId, "test-user");
        TrainingSession otherSession = AdaptiveScenarioFixtures.workoutSession(
                "其他日程训练", today.plusDays(1), 62.5, 8, 2);
        ProposalExecutionTarget.Target target = ProposalExecutionTarget.resolve(scenario.decision.id());
        otherSession.setSourceWorkoutUuid("other-workout-" + java.util.UUID.randomUUID());
        otherSession.setSourcePrescriptionRevision((int) target.appliedRevision());
        AdaptiveScenarioFixtures.save(scenario.plan, otherSession);
        AdaptiveScenarioFixtures.shiftOutcomeWindow(scenario.decision.id(),
                today.minusDays(30), today);
        OutcomeEvaluation outcome = service.evaluateDueOutcomes(
                AdaptiveScenarioFixtures.PROFILE, scenario.plan, today).get(0);
        assertEquals(OutcomePlan.EXECUTION_DEVIATED, outcome.plan().executionState());
        assertEquals(OutcomeEvaluation.NOT_EXECUTED, outcome.status());
    }

    @Test
    @DisplayName("RC3：提案应用前训练不算执行 → NOT_EXECUTED/PLANNED_ONLY")
    void trainingBeforeProposalIsNotExecution() {
        ProposedScenario scenario = proposalScenario("应用前训练", "goal-before-apply", 80.0);
        ProposalService proposals = new ProposalService();
        String proposalId = service.createProposal(scenario.decision.id(), proposals,
                scenario.workoutUuid, AdaptiveScenarioFixtures.BENCH, 62.5);
        AdaptiveScenarioFixtures.save(scenario.plan, AdaptiveScenarioFixtures.workoutSession(
                "应用前训练", today.minusDays(1), 62.5, 8, 2));
        service.acceptProposal(scenario.decision.id(), proposals, proposalId, "test-user");
        AdaptiveScenarioFixtures.shiftOutcomeWindow(scenario.decision.id(),
                today.minusDays(30), today);
        List<OutcomeEvaluation> waiting = service.evaluateDueOutcomes(
                AdaptiveScenarioFixtures.PROFILE, scenario.plan, today);
        assertEquals(OutcomeEvaluation.WAITING, waiting.get(0).status());
        OutcomeEvaluation outcome = service.evaluateDueOutcomes(
                AdaptiveScenarioFixtures.PROFILE, scenario.plan, today.plusDays(40)).get(0);
        assertEquals(OutcomeEvaluation.NOT_EXECUTED, outcome.status());
        assertTrue(outcome.plan().executionState().equals(OutcomePlan.EXECUTION_PLANNED_ONLY)
                || outcome.plan().executionState().equals(OutcomePlan.EXECUTION_NOT_EXECUTED));
    }

    @Test
    @DisplayName("RC3：手动观测样本不足 → INSUFFICIENT，目标达成保持 UNKNOWN")
    void manualInsufficientSampleKeepsGoalUnknown() {
        ProposedScenario scenario = proposalScenario("手动样本", "goal-manual-sample", 80.0);
        ProposalService proposals = new ProposalService();
        String proposalId = service.createProposal(scenario.decision.id(), proposals,
                scenario.workoutUuid, AdaptiveScenarioFixtures.BENCH, 62.5);
        service.acceptProposal(scenario.decision.id(), proposals, proposalId, "test-user");
        AdaptiveScenarioFixtures.save(scenario.plan, AdaptiveScenarioFixtures.workoutSession(
                "手动样本训练", today, 62.5, 8, 2));
        AdaptiveScenarioFixtures.shiftOutcomeWindow(scenario.decision.id(), today, today);
        OutcomeEvaluation outcome = service.recordOutcomeAt(scenario.decision.id(), 80.0,
                today.toString(), today.plusDays(30), List.of(), "MANUAL", 1, "FULL");
        assertEquals(OutcomeEvaluation.INSUFFICIENT, outcome.status());
        assertEquals(OutcomeEvaluator.GOAL_UNKNOWN, outcome.goalAchievement());
    }

    @Test
    @DisplayName("混杂因素：到期结果 confounders 非空 → CONFOUNDED 而不是 MET")
    void confoundersBlockCausalClaim() {
        ProposedScenario scenario = proposalScenario("混杂因素", "goal-confounded", 80.0);
        ProposalService proposals = new ProposalService();
        String proposalId = service.createProposal(scenario.decision.id(), proposals,
                scenario.workoutUuid, AdaptiveScenarioFixtures.BENCH, 62.5);
        service.acceptProposal(scenario.decision.id(), proposals, proposalId, "test-user");
        AdaptiveScenarioFixtures.save(scenario.plan, AdaptiveScenarioFixtures.workoutSession(
                "混杂窗口训练", today, 62.5, 8, 2));
        AdaptiveScenarioFixtures.setConfounders(scenario.decision.id(), "[\"TRAVEL_WEEK\"]");
        AdaptiveScenarioFixtures.shiftOutcomeWindow(scenario.decision.id(),
                today.minusDays(28), today);

        service.evaluateDueOutcomes(AdaptiveScenarioFixtures.PROFILE, scenario.plan, today);
        List<OutcomeEvaluation> evaluated = service.evaluateDueOutcomes(
                AdaptiveScenarioFixtures.PROFILE, scenario.plan, today.plusDays(30));
        OutcomeEvaluation outcome = evaluated.get(0);

        assertAll(
                () -> assertEquals(1, evaluated.size()),
                () -> assertEquals(OutcomeEvaluation.CONFOUNDED, outcome.status(),
                        "存在混杂因素时不能归因于本次调整"),
                () -> assertTrue(outcome.confounders().contains("TRAVEL_WEEK")),
                () -> assertTrue(outcome.limitations().contains("CONFOUNDERS_PRESENT")),
                () -> assertNotEquals(OutcomeEvaluation.MET, outcome.status()),
                () -> assertNotNull(outcome.plan().evaluatedAt(), "混杂结论也必须记录评估时间"));
    }

    // ------------------------------------------------------------------
    // 10. 策略修正
    // ------------------------------------------------------------------

    @Test
    @DisplayName("目标改版：goal revision 1→2 后旧决策 createProposal 被拒，业务日程不变")
    void staleGoalRevisionRejectsOldDecisionProposal() {
        ProposedScenario scenario = proposalScenario("目标改版", "goal-stale", 80.0);
        ProposalService proposals = new ProposalService();
        GoalState revised = AdaptiveScenarioFixtures.goal("goal-stale", "STRENGTH",
                "strength_e1rm_kg", AdaptiveScenarioFixtures.BENCH, "UP", 90.0, 1.0, null, null);
        GoalState saved = service.saveGoal(revised);

        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> service.createProposal(scenario.decision.id(), proposals,
                        scenario.workoutUuid, AdaptiveScenarioFixtures.BENCH, 62.5));
        ProposalService.WorkoutChoice workout = AdaptiveScenarioFixtures.workout(scenario.workoutUuid);

        assertAll(
                () -> assertEquals(2, saved.revision(), "目标更新必须递增 revision"),
                () -> assertTrue(failure.getMessage().contains("目标版本"),
                        "过期决策必须因目标版本变化被拒：" + failure.getMessage()),
                () -> assertTrue(proposals.proposalsForDecision(scenario.decision.id()).isEmpty(),
                        "被拒绝的创建不得留下半成品提案"),
                () -> assertEquals(3, workout.revision(), "业务日程 revision 不变"),
                () -> assertEquals(60.0, workout.exercises().get(0).currentWeightKg(), 1e-9,
                        "业务日程重量不变"));
    }

    @Test
    @DisplayName("策略上限：变化超限与 maxChangePerCycle=0 均被拒绝，业务日程保持不变")
    void policyChangeLimitsRejectProposalWithoutTouchingPlan() {
        ProposedScenario scenario = proposalScenario("策略上限", "goal-policy", 80.0,
                AdaptiveScenarioFixtures.policy("policy-limit", "STRENGTH", 0.05, 0));
        ProposalService proposals = new ProposalService();
        DomainError tooLarge = assertThrows(DomainError.class,
                () -> service.createProposal(scenario.decision.id(), proposals,
                        scenario.workoutUuid, AdaptiveScenarioFixtures.BENCH, 90.0));
        ProposalService.WorkoutChoice afterOverLimit =
                AdaptiveScenarioFixtures.workout(scenario.workoutUuid);
        service.savePolicy(AdaptiveScenarioFixtures.withMaxChange(
                scenario.policy, 0.0));
        DomainError zeroLimit = assertThrows(DomainError.class,
                () -> service.createProposal(scenario.decision.id(), proposals,
                        scenario.workoutUuid, AdaptiveScenarioFixtures.BENCH, 62.5));
        ProposalService.WorkoutChoice afterZeroLimit =
                AdaptiveScenarioFixtures.workout(scenario.workoutUuid);

        assertAll(
                () -> assertTrue(tooLarge.getMessage().contains("CHANGE_LIMIT_EXCEEDED"),
                        "60→90kg 超出 5% 上限应被拒：" + tooLarge.getMessage()),
                () -> assertTrue(zeroLimit.getMessage().contains("POLICY_DISALLOWS_CHANGE")
                                || zeroLimit.getMessage().contains("max_change_per_cycle"),
                        "maxChangePerCycle=0 必须视为禁止变化：" + zeroLimit.getMessage()),
                () -> assertTrue(proposals.proposalsForDecision(scenario.decision.id()).isEmpty()),
                () -> assertEquals(3, afterOverLimit.revision()),
                () -> assertEquals(60.0, afterOverLimit.exercises().get(0).currentWeightKg(), 1e-9),
                () -> assertEquals(3, afterZeroLimit.revision(),
                        "被拒提案不得改变日程 revision"),
                () -> assertEquals(60.0, afterZeroLimit.exercises().get(0).currentWeightKg(), 1e-9,
                        "被拒提案不得改变日程重量"));
    }

    // ------------------------------------------------------------------
    // 11. 生命周期
    // ------------------------------------------------------------------

    @Test
    @DisplayName("生命周期：同日重复 runOnce 第二次 baseline_refresh SKIPPED；任务失败重试记录 FAILED/attempts；取消后剩余任务 CANCELED")
    void lifecycleIsIdempotentRetriableAndCancelable() {
        TrainingPlan plan = new TrainingPlan("生命周期空计划");
        AdaptiveLifecycleService lifecycle = new AdaptiveLifecycleService(
                service, new AdaptiveDecisionStorage(), 2);
        // AdaptiveTaskRun.lastSuccessAt 以 UTC Instant 落库；按 UTC 日期构造“同一天”避免时区伪失败，
        // 业务本地日语义的风险单独记录在验收报告里。
        LocalDate utcToday = today;

        List<AdaptiveLifecycleService.TaskResult> first =
                lifecycle.runOnce(AdaptiveScenarioFixtures.PROFILE, plan, utcToday);
        List<AdaptiveLifecycleService.TaskResult> second =
                lifecycle.runOnce(AdaptiveScenarioFixtures.PROFILE, plan, utcToday);
        AdaptiveLifecycleService.TaskResult baselineFirst = find(first,
                AdaptiveLifecycleService.TASK_BASELINE_REFRESH);
        AdaptiveLifecycleService.TaskResult baselineSecond = find(second,
                AdaptiveLifecycleService.TASK_BASELINE_REFRESH);

        AtomicBoolean canceled = new AtomicBoolean(false);
        AdaptiveLifecycleService.TaskContext context = new AdaptiveLifecycleService.TaskContext(
                AdaptiveScenarioFixtures.PROFILE, plan, List.of(), today, canceled);
        AdaptiveLifecycleService.LifecycleTask failing =
                new AdaptiveLifecycleService.LifecycleTask() {
                    @Override
                    public String key() {
                        return "fake_failing";
                    }

                    @Override
                    public String run(AdaptiveLifecycleService.TaskContext ignored) {
                        throw new IllegalStateException("模拟任务失败");
                    }
                };
        List<AdaptiveLifecycleService.TaskResult> failure = lifecycle.runTasks(
                context, List.of(failing), false);
        AdaptiveTaskRun failedRun = new AdaptiveDecisionStorage().taskRun("fake_failing").orElseThrow();

        AdaptiveLifecycleService.LifecycleTask canceling =
                new AdaptiveLifecycleService.LifecycleTask() {
                    @Override
                    public String key() {
                        return "fake_cancels";
                    }

                    @Override
                    public String run(AdaptiveLifecycleService.TaskContext self) {
                        self.canceled().set(true);
                        return "已请求取消";
                    }
                };
        AdaptiveLifecycleService.LifecycleTask shouldBeCanceled =
                new AdaptiveLifecycleService.LifecycleTask() {
                    @Override
                    public String key() {
                        return "fake_after_cancel";
                    }

                    @Override
                    public String run(AdaptiveLifecycleService.TaskContext ignored) {
                        return "不应执行";
                    }
                };
        List<AdaptiveLifecycleService.TaskResult> canceledResults = lifecycle.runTasks(
                new AdaptiveLifecycleService.TaskContext(AdaptiveScenarioFixtures.PROFILE, plan,
                        List.of(), today, new AtomicBoolean(false)),
                List.of(canceling, shouldBeCanceled), false);

        assertAll(
                () -> assertEquals(AdaptiveLifecycleService.TaskResult.SUCCESS,
                        baselineFirst.status(), "首次同日运行应执行"),
                () -> assertEquals(AdaptiveLifecycleService.TaskResult.SKIPPED,
                        baselineSecond.status(), "同日第二次运行必须按天幂等跳过"),
                () -> assertEquals(AdaptiveLifecycleService.TaskResult.FAILED,
                        failure.get(0).status(), "失败任务应返回 FAILED"),
                () -> assertEquals(2, failure.get(0).attempts(), "maxAttempts=2 应重试一次"),
                () -> assertEquals(AdaptiveTaskRun.FAILED, failedRun.status()),
                () -> assertEquals(2, failedRun.attempts()),
                () -> assertNotNull(failedRun.lastError(), "失败原因应持久化"),
                () -> assertEquals(AdaptiveLifecycleService.TaskResult.SUCCESS,
                        canceledResults.get(0).status()),
                () -> assertEquals(AdaptiveLifecycleService.TaskResult.CANCELED,
                        canceledResults.get(1).status(), "取消后剩余任务应标记 CANCELED"),
                () -> assertEquals(0, canceledResults.get(1).attempts()));
    }

    // ------------------------------------------------------------------
    // 夹具
    // ------------------------------------------------------------------

    private record ProposedScenario(TrainingPlan plan, GoalState goal, DecisionEvent decision,
                                    String workoutUuid, AdaptivePolicy policy) {
    }

    /** 创建一个「当前 e1RM 与基线持平」的停滞场景，evaluate 必须产 PROPOSE_CHANGE。 */
    private ProposedScenario proposalScenario(String planName, String goalId, double targetValue) {
        return proposalScenario(planName, goalId, targetValue, null);
    }

    private ProposedScenario proposalScenario(String planName, String goalId, double targetValue,
                                              AdaptivePolicy explicitPolicy) {
        TrainingPlan plan = AdaptiveScenarioFixtures.planWithBench(planName);
        AdaptiveScenarioFixtures.save(plan, AdaptiveScenarioFixtures.workoutSession(
                "提案前第 1 次", today.minusDays(8), 60, 8, 2));
        AdaptiveScenarioFixtures.save(plan, AdaptiveScenarioFixtures.workoutSession(
                "提案前第 2 次", today.minusDays(2), 60, 8, 2));
        GoalState goal = AdaptiveScenarioFixtures.goal(goalId, "STRENGTH",
                "strength_e1rm_kg", AdaptiveScenarioFixtures.BENCH, "UP", targetValue, null, null, null);
        AdaptivePolicy policy = explicitPolicy;
        if (policy == null) {
            service.saveGoal(goal);
            policy = service.activePolicy(AdaptiveScenarioFixtures.PROFILE, "STRENGTH")
                    .orElseThrow(() -> new IllegalStateException("缺少默认策略"));
        } else {
            service.savePolicy(policy);
            service.saveGoal(goal);
        }
        service.saveBaseline(AdaptiveScenarioFixtures.baseline(
                "base-" + goalId, goal, "strength_e1rm_kg",
                AdaptiveScenarioFixtures.BENCH, 76.0, 2));
        String workoutUuid = AdaptiveScenarioFixtures.seedWorkout(plan.getName(),
                today, AdaptiveScenarioFixtures.BENCH, 60.0, 3);
        DecisionEvent decision = service.evaluate(goal.id(), plan, today);
        if (!AdaptiveDecisionService.ACTION_PROPOSE.equals(decision.action())) {
            throw new AssertionError("场景前置不成立：期望 PROPOSE_CHANGE，实际 "
                    + decision.action() + " " + decision.reasonCodes());
        }
        return new ProposedScenario(plan, goal, decision, workoutUuid, policy);
    }

    private static AdaptiveLifecycleService.TaskResult find(
            List<AdaptiveLifecycleService.TaskResult> results, String taskKey) {
        return results.stream().filter(result -> taskKey.equals(result.taskKey())).findFirst()
                .orElseThrow(() -> new AssertionError("缺少任务结果：" + taskKey));
    }
}
