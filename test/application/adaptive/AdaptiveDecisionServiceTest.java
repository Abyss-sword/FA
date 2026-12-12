package application.adaptive;

import application.analysis.core.UnifiedAnalysisService;
import storage.Database;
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
import service.PlannedWorkoutStore;
import storage.DatabaseTrainingPlanStorage;
import storage.TrainingSessionStorage;
import application.ProposalService;
import application.planning.PlanSnapshotCodec;
import util.SimpleJson;
import util.StoragePaths;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** 3.3-B：自适应闭环持久化、策略门槛、确认/结果审计与 record UUID。 */
class AdaptiveDecisionServiceTest {

    @TempDir
    Path tempDir;

    private LocalDate today;
    private AdaptiveDecisionService service;
    private TrainingPlan plan;

    private TrainingSet set(double weight, int reps) {
        TrainingSet set = new TrainingSet(weight, reps);
        set.setState(TrainingSet.STATE_COMPLETED);
        set.setUuid(UUID.randomUUID().toString());
        return set;
    }

    @BeforeEach
    void setUp() throws Exception {
        Path data = tempDir.resolve("data");
        Files.createDirectories(data);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, data.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        today = LocalDate.now();
        plan = new TrainingPlan("自适应测试");
        plan.addExercise(new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        new DatabaseTrainingPlanStorage().savePlanDefinition(plan);
        TrainingSession first = new TrainingSession(today.minusDays(8), "第一次");
        first.setClientId("adaptive-1");
        first.addRecord(new TrainingRecord(plan.getExerciseByName("卧推"),
                List.of(set(60, 8), set(60, 8)), 8.0, 0));
        TrainingSession second = new TrainingSession(today.minusDays(2), "第二次");
        second.setClientId("adaptive-2");
        second.addRecord(new TrainingRecord(plan.getExerciseByName("卧推"),
                List.of(set(70, 8), set(70, 8)), 8.0, 0));
        new TrainingSessionStorage().saveSession(plan, first);
        new TrainingSessionStorage().saveSession(plan, second);
        plan.addSession(first);
        plan.addSession(second);
        AdaptiveScenarioFixtures.seedWorkout(plan.getName(), today.plusDays(1), "卧推", 70, 3);
        service = new AdaptiveDecisionService();
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    private GoalState goal(String id, String metric) {
        String scope = metric != null && metric.startsWith("strength_") ? "卧推" : "";
        String goalType = metric != null && metric.startsWith("strength_") ? "STRENGTH" : "HYPERTROPHY";
        return new GoalState(id, Database.DEFAULT_PROFILE_ID, goalType, metric, "UP", scope,
                3000.0, 8, "{}", 1, "STEADY", "ACTIVE", 1,
                java.time.Instant.now().toString(), null, "kg", null, null, 50.0,
                "NOT_STARTED", null);
    }

    @Test
    @DisplayName("决策持久化 + 确认 + 结果评估；计划不被自动修改")
    void evaluateConfirmAndOutcomeArePersisted() {
        GoalState goal = goal("goal-1", "effective_volume_kg");
        service.saveGoal(goal);
        service.saveBaseline(new PersonalBaseline("base-1", goal.profileId(), "", "effective_volume_kg",
                1000.0, "kg", today.minusDays(28).toString(), today.minusDays(3).toString(),
                4, 8, "WORKING_VOLUME", "3.3-A", "FULL", List.of(), null,
                List.of("session:a"), java.time.Instant.now().toString()));
        service.savePolicy(new AdaptivePolicy("policy-1", goal.profileId(), "3.3-B", "STRENGTH",
                List.of("COLLECT_MORE_DATA", "WAIT", "REVIEW", "HOLD", "PROPOSE_CHANGE"),
                "{}", 0.05, 0, "STEADY", true, java.time.Instant.now().toString()));
        DecisionEvent decision = service.evaluate(goal.id(), plan, today);
        assertTrue(List.of("HOLD", "REVIEW").contains(decision.action()), decision.action());
        assertTrue(service.decision(decision.id()).isPresent());
        assertTrue(service.history(goal.profileId(), goal.id()).stream()
                .anyMatch(item -> item.id().equals(decision.id())));
        DecisionEvent confirmed = service.confirm(decision.id(), "test-user");
        assertEquals("CONFIRM", confirmed.action());
        assertEquals("test-user", confirmed.actor());
        // HOLD 不是干预决策：不得伪造干预效果评价，也不得手动补一个“结果”。
        assertTrue(serviceDecisionOutcomes(decision.id()).isEmpty(),
                "HOLD 决策不创建结果评价");
        assertThrows(IllegalArgumentException.class, () -> service.recordOutcome(decision.id(),
                2080.0, today.toString(), List.of("执行率未记录")));
        assertEquals(2, plan.getSessions().size(), "自适应服务不得自动修改计划");
    }

    @Test
    @DisplayName("数据不足 -> COLLECT_MORE_DATA；策略冷却期 -> WAIT")
    void insufficientAndCooldownAreEnforced() {
        GoalState goal = goal("goal-2", "effective_volume_kg");
        service.saveGoal(goal);
        TrainingPlan empty = new TrainingPlan("空计划");
        DecisionEvent insufficient = service.evaluate(goal.id(), empty, today);
        assertEquals("COLLECT_MORE_DATA", insufficient.action());
        assertTrue(insufficient.reasonCodes().stream().anyMatch(code -> code.contains("EFFECTIVE")));

        service.saveBaseline(new PersonalBaseline("base-2", goal.profileId(), "", "effective_volume_kg",
                1000.0, "kg", today.minusDays(20).toString(), today.minusDays(2).toString(),
                2, 4, "WORKING_VOLUME", "3.3-A", "FULL", List.of(), null, List.of(), today.toString()));
        service.savePolicy(new AdaptivePolicy("policy-2", goal.profileId(), "3.3", "HYPERTROPHY",
                List.of("COLLECT_MORE_DATA", "WAIT", "REVIEW", "HOLD", "PROPOSE_CHANGE"), "{}", 0.05, 7,
                "MODERATE", true, java.time.Instant.now().toString(), 28));
        DecisionEvent first = service.evaluate(goal.id(), plan, today);
        assertNotEquals("COLLECT_MORE_DATA", first.action());
        // 冷却期只在“已应用调整”后生效：先追加一条用户确认的审计事件。
        service.confirm(first.id(), "test-user");
        new AdaptiveDecisionStorage().appendDecision(new DecisionEvent(
                java.util.UUID.randomUUID().toString(), goal.profileId(), goal.id(), "",
                List.of(), "CONFIRM", "{\"confirmedDecisionId\":\"" + first.id() + "\"}",
                List.of("PROPOSAL_ACCEPTED"), "3.3", "3.3-HARDENING", "USER", null, 2,
                java.time.Instant.now().toString(), DecisionBasis.unknown()));
        DecisionEvent second = service.evaluate(goal.id(), plan, today);
        assertEquals("WAIT", second.action());
    }

    @Test
    @DisplayName("v13：training_record uuid 持久化并可回读")
    void recordUuidPersists() {
        TrainingSession session = new TrainingSession(today, "UUID 记录");
        session.addRecord(new TrainingRecord(plan.getExerciseByName("卧推"), List.of(set(60, 8)), 8.0, 0));
        new TrainingSessionStorage().saveSession(plan, session);
        TrainingSession loaded = new TrainingSessionStorage().loadSession(plan, today);
        assertNotNull(loaded);
        assertNotNull(loaded.getRecords().get(0).getUuid());
        assertFalse(loaded.getRecords().get(0).getUuid().isBlank());
        assertEquals(Database.SCHEMA_VERSION, Database.getSchemaVersion());
    }

    @Test
    @DisplayName("维护工具：旧 record uuid 缺失可回填，且幂等")
    void backfillMissingRecordUuids() throws Exception {
        TrainingSession session = new TrainingSession(today, "旧记录");
        session.addRecord(new TrainingRecord(plan.getExerciseByName("卧推"), List.of(set(60, 8)), 8.0, 0));
        new TrainingSessionStorage().saveSession(plan, session);
        Database.inTransaction(connection -> {
            try (var ps = connection.prepareStatement("UPDATE training_record SET uuid=NULL")) {
                ps.executeUpdate();
            }
            return null;
        }, "清空测试 UUID 失败");
        int updated = new TrainingSessionStorage().backfillMissingRecordUuids();
        assertTrue(updated >= 1);
        assertEquals(0, new TrainingSessionStorage().backfillMissingRecordUuids());
        TrainingSession loaded = new TrainingSessionStorage().loadSession(plan, today);
        assertNotNull(loaded);
        assertNotNull(loaded.getRecords().get(0).getUuid());
    }

    @Test
    @DisplayName("到期 Outcome 自动评估：窗口结束后写入观测值，未到期不动")
    void dueOutcomesAreEvaluated() throws Exception {
        GoalState goal = goal("goal-due", "strength_e1rm_kg");
        service.saveGoal(goal);
        service.saveBaseline(new PersonalBaseline("base-due", goal.profileId(), "卧推",
                "strength_e1rm_kg", 88.67, "kg", today.minusDays(28).toString(),
                today.minusDays(2).toString(), 4, 8, "STRENGTH_E1RM", "3.3-A", "FULL",
                List.of(), null, List.of("session:a"), java.time.Instant.now().toString(),
                goal.id(), 1, "dataset-v1"));
        service.savePolicy(new AdaptivePolicy("policy-due", goal.profileId(), "3.3", "HYPERTROPHY",
                List.of("COLLECT_MORE_DATA", "WAIT", "REVIEW", "HOLD", "PROPOSE_CHANGE"), "{}", 0.05, 0,
                "MODERATE", true, java.time.Instant.now().toString(), 28));
        DecisionEvent decision = service.evaluate(goal.id(), plan, today);
        assertEquals("PROPOSE_CHANGE", decision.action(), decision.reasonCodes().toString());
        assertFalse(service.evaluateDueOutcomes(goal.profileId(), plan, today).size() > 0);
        storage.Database.inTransaction(connection -> {
            try (var ps = connection.prepareStatement(
                    "UPDATE outcome_evaluation SET follow_up_end=?, observed_window_end=?, execution_deadline=?"
                            + " WHERE decision_id=?")) {
                ps.setString(1, today.minusDays(1).toString());
                ps.setString(2, today.minusDays(1).toString());
                ps.setString(3, today.minusDays(1).toString());
                ps.setString(4, decision.id());
                ps.executeUpdate();
            }
            return null;
        }, "调整到期时间失败");
        List<OutcomeEvaluation> evaluated = service.evaluateDueOutcomes(goal.profileId(), plan, today);
        assertEquals(1, evaluated.size());
        // 没有提案被实际应用：结果只能是 NOT_EXECUTED，不能因为算出了观测值就标完成。
        assertEquals("NOT_EXECUTED", evaluated.get(0).status());
        assertNull(evaluated.get(0).observedValue());
    }

    @Test
    @DisplayName("AdaptiveDecision 通过既有 ProposalService 创建并确认提案")
    void adaptiveDecisionCreatesProposalThroughExistingService() throws Exception {
        String workoutUuid = PlannedWorkoutStore.loadScheduled(plan.getName()).stream()
                .filter(workout -> workout.date() != null && workout.date().isAfter(today))
                .findFirst().map(PlannedWorkoutStore.ScheduledWorkout::uuid)
                .orElseThrow(() -> new AssertionError("测试日程缺失"));
        GoalState goal = goal("goal-proposal", "strength_e1rm_kg");
        service.saveGoal(goal);
        service.saveBaseline(new PersonalBaseline("base-proposal", goal.profileId(), "卧推",
                "strength_e1rm_kg", 88.67, "kg", today.minusDays(28).toString(),
                today.minusDays(2).toString(), 4, 8, "STRENGTH_E1RM", "3.3-A", "FULL",
                List.of(), null, List.of("session:a"), java.time.Instant.now().toString(),
                goal.id(), 1, "dataset-v1"));
        service.savePolicy(new AdaptivePolicy("policy-proposal", goal.profileId(), "3.3", "HYPERTROPHY",
                List.of("COLLECT_MORE_DATA", "WAIT", "REVIEW", "HOLD", "PROPOSE_CHANGE"),
                "{\"maxWeightIncreasePct\":5}", 0.05, 0, "MODERATE", true,
                java.time.Instant.now().toString(), 28));
        DecisionEvent decision = service.evaluate(goal.id(), plan, today);
        assertEquals("PROPOSE_CHANGE", decision.action(), decision.reasonCodes().toString());
        double suggested = SimpleJson.number(SimpleJson.asObject(
                SimpleJson.asObject(SimpleJson.parse(decision.proposedChangeJson()))
                        .get("loadSuggestion")), "suggestedToWeightKg", 0);
        assertTrue(suggested > 70, "应有高于当前重量的引擎建议");
        String proposalId = service.createProposal(decision.id(), new ProposalService(), workoutUuid,
                "卧推", suggested);
        assertTrue(new ProposalService().view(proposalId).isPresent());
        assertTrue(service.history(goal.profileId(), goal.id()).stream()
                .anyMatch(item -> item.action().equals("PROPOSE_CHANGE")));
        ProposalService.ApplyOutcome accepted = service.acceptProposal(decision.id(),
                new ProposalService(), proposalId, "test-user");
        assertEquals(ProposalService.ApplyStatus.APPLIED, accepted.status());
        assertEquals(4L, accepted.newRevision());
        assertTrue(service.history(goal.profileId(), goal.id()).stream()
                .anyMatch(item -> item.action().equals("CONFIRM")));
    }

    private List<OutcomeEvaluation> serviceDecisionOutcomes(String decisionId) {
        return new AdaptiveDecisionStorage().outcomes(decisionId);
    }
}
