package application.adaptive;

import application.ProposalService;
import application.TrainingApplicationService;
import application.planning.PlanSnapshotCodec;
import application.analysis.core.UnifiedAnalysisService;
import application.workout.WorkoutSessionModel;
import model.TrainingPlan;
import model.TrainingSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import service.FatigueEstimator;
import service.InjuryRiskAnalyzer;
import service.IntensityCalculator;
import service.PlanScoringService;
import service.PlannedWorkoutStore;
import service.ProgressAnalyzer;
import service.TrainingReportComposer;
import service.TrainingSuggestionEngine;
import storage.Database;
import storage.TrainingSessionStorage;
import util.ReportHtmlConverter;
import util.StoragePaths;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Hotfix P0：用生产训练模型完成“日程→模型→保存→重载→Outcome”链路，不手工拼 TrainingSession。 */
class ProductionWorkoutSourceTest {

    @TempDir Path tempDir;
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

    @Test
    @DisplayName("生产链路：确认提案后从对应日程训练，草稿/保存/重载保留 source 并核验执行")
    void productionWorkoutPreservesSourceThroughSaveReload() {
        TrainingPlan plan = AdaptiveScenarioFixtures.planWithBench("生产接线计划");
        AdaptiveScenarioFixtures.save(plan, AdaptiveScenarioFixtures.workoutSession(
                "提案前第 1 次", today.minusDays(8), 60, 8, 2));
        AdaptiveScenarioFixtures.save(plan, AdaptiveScenarioFixtures.workoutSession(
                "提案前第 2 次", today.minusDays(2), 60, 8, 2));
        GoalState goal = AdaptiveScenarioFixtures.goal("goal-production", "STRENGTH",
                "strength_e1rm_kg", AdaptiveScenarioFixtures.BENCH, "UP", 100.0, 1.0, null, null);
        service.saveGoal(goal);
        service.saveBaseline(AdaptiveScenarioFixtures.baseline("base-production", goal,
                "strength_e1rm_kg", AdaptiveScenarioFixtures.BENCH, 76.0, 2));
        String workoutUuid = AdaptiveScenarioFixtures.seedWorkout(plan.getName(), today,
                AdaptiveScenarioFixtures.BENCH, 60.0, 3);
        DecisionEvent decision = service.evaluate(goal.id(), plan, today);
        assertEquals(AdaptiveDecisionService.ACTION_PROPOSE, decision.action(),
                decision.reasonCodes().toString());
        ProposalService proposals = new ProposalService();
        String proposalId = service.createProposal(decision.id(), proposals, workoutUuid,
                AdaptiveScenarioFixtures.BENCH, 62.5);
        assertEquals(ProposalService.ApplyStatus.APPLIED,
                service.acceptProposal(decision.id(), proposals, proposalId, "hotfix-test").status());

        PlannedWorkoutStore.ScheduledWorkout scheduled = PlannedWorkoutStore
                .loadScheduled(plan.getName()).stream()
                .filter(workout -> workoutUuid.equals(workout.uuid())).findFirst().orElseThrow();
        PlannedWorkoutStore.PlannedWorkout legacy = PlannedWorkoutStore.load(plan.getName()).stream()
                .filter(workout -> today.equals(workout.date())).findFirst().orElse(null);
        WorkoutSessionModel model = WorkoutSessionModel.fromPlan(plan, legacy, today,
                scheduled.uuid(), scheduled.revision());
        assertEquals(workoutUuid, model.sourceWorkoutUuid());
        assertEquals(scheduled.revision(), model.sourcePrescriptionRevision());
        for (WorkoutSessionModel.SetEntry entry : model.entriesFor(AdaptiveScenarioFixtures.BENCH)) {
            int reps = entry.targetReps() == null ? 8 : entry.targetReps();
            model.completeSet(entry.id(), 62.5, reps, null, null);
        }
        String draft = model.toDraftPayload();
        WorkoutSessionModel restored = WorkoutSessionModel.fromDraftPayload(plan, draft);
        assertEquals(workoutUuid, restored.sourceWorkoutUuid());
        assertEquals(scheduled.revision(), restored.sourcePrescriptionRevision());
        TrainingSession session = restored.toTrainingSession(8.0);
        assertEquals(workoutUuid, session.getSourceWorkoutUuid());
        assertEquals(scheduled.revision(), session.getSourcePrescriptionRevision());

        new TrainingApplicationService().finishSession(plan, session, null);
        // 生产 UI 保存后会刷新内存计划；这里用存储层重新加载，验证重开后的来源。
        new TrainingSessionStorage().loadAllSessions(plan);
        TrainingSession reloaded = new TrainingSessionStorage().loadSession(plan, today);
        assertNotNull(reloaded);
        assertEquals(workoutUuid, reloaded.getSourceWorkoutUuid());
        assertEquals(scheduled.revision(), reloaded.getSourcePrescriptionRevision());
        assertEquals(62.5, reloaded.getRecords().get(0).getSets().get(0).getWeight(), 1e-9);

        AdaptiveScenarioFixtures.shiftOutcomeWindow(decision.id(), today.minusDays(30), today);
        List<OutcomeEvaluation> waiting = service.evaluateDueOutcomes(
                AdaptiveScenarioFixtures.PROFILE, plan, today);
        assertEquals(1, waiting.size());
        assertEquals(OutcomePlan.EXECUTION_EXECUTED, waiting.get(0).plan().executionState());

        String reportText = report(plan);
        String html = ReportHtmlConverter.convertToHtml(reportText);
        assertTrue(reportText.length() > 100);
        assertTrue(html.contains("<html>") && html.contains("report-container"),
                "结构化报告必须能真实渲染为 HTML");
    }

    @Test
    @DisplayName("P1 Hotfix：处方缺有效组数/次数时 apply 事务回滚，不生成 1组1次目标")
    void invalidPrescriptionRollsBackApply() {
        TrainingPlan plan = AdaptiveScenarioFixtures.planWithBench("无处方回滚计划");
        AdaptiveScenarioFixtures.save(plan, AdaptiveScenarioFixtures.workoutSession(
                "回滚前第 1 次", today.minusDays(8), 60, 8, 2));
        AdaptiveScenarioFixtures.save(plan, AdaptiveScenarioFixtures.workoutSession(
                "回滚前第 2 次", today.minusDays(2), 60, 8, 2));
        GoalState goal = AdaptiveScenarioFixtures.goal("goal-rollback", "STRENGTH",
                "strength_e1rm_kg", AdaptiveScenarioFixtures.BENCH, "UP", 100.0, 1.0, null, null);
        service.saveGoal(goal);
        service.saveBaseline(AdaptiveScenarioFixtures.baseline("base-rollback", goal,
                "strength_e1rm_kg", AdaptiveScenarioFixtures.BENCH, 76.0, 2));
        String workoutUuid = AdaptiveScenarioFixtures.seedWorkout(plan.getName(), today,
                AdaptiveScenarioFixtures.BENCH, 60.0, 3);
        DecisionEvent decision = service.evaluate(goal.id(), plan, today);
        ProposalService proposals = new ProposalService();
        String proposalId = service.createProposal(decision.id(), proposals, workoutUuid,
                AdaptiveScenarioFixtures.BENCH, 62.5);
        String emptyPrescription = PlanSnapshotCodec.encodeWorkout(
                new PlanSnapshotCodec.WorkoutPrescription(null, plan.getName(), "Day", "",
                        "", List.of(new PlanSnapshotCodec.ExercisePrescription(
                        AdaptiveScenarioFixtures.BENCH, "CHEST", "WEIGHTED",
                        List.of(new PlanSnapshotCodec.SetPrescription(
                                60.0, 0, null, null, null, null, null))))));
        Database.inTransaction(connection -> {
            try (var ps = connection.prepareStatement(
                    "UPDATE planned_workout SET prescription_json=? WHERE uuid=?")) {
                ps.setString(1, emptyPrescription);
                ps.setString(2, workoutUuid);
                ps.executeUpdate();
            }
            try (var ps = connection.prepareStatement(
                    "DELETE FROM planned_workout_exercise WHERE workout_id IN"
                            + " (SELECT id FROM planned_workout WHERE uuid=?)")) {
                ps.setString(1, workoutUuid);
                ps.executeUpdate();
            }
            return null;
        }, "清空处方组失败");
        ProposalService.ApplyOutcome result = service.acceptProposal(
                decision.id(), proposals, proposalId, "hotfix-test");
        assertEquals(ProposalService.ApplyStatus.FAILED, result.status(), result.message());
        ProposalService.WorkoutChoice choice = AdaptiveScenarioFixtures.workout(workoutUuid);
        assertEquals(3, choice.revision(), "apply 失败必须回滚 revision");
        assertEquals(60.0, choice.exercises().get(0).currentWeightKg(), 1e-9,
                "apply 失败必须回滚重量");
        try (java.sql.Connection c = Database.getConnection();
             java.sql.Statement st = c.createStatement();
             java.sql.ResultSet rs = st.executeQuery(
                     "SELECT COUNT(*) FROM adaptive_prescription_snapshot")) {
            assertTrue(rs.next());
            assertEquals(0, rs.getLong(1), "失败应用不得留下伪造快照");
        } catch (Exception e) {
            fail(e);
        }
    }

    @Test
    @DisplayName("自由训练不绑定任何来源")
    void freeWorkoutHasNoSource() {
        TrainingPlan plan = AdaptiveScenarioFixtures.planWithBench("自由训练计划");
        WorkoutSessionModel model = WorkoutSessionModel.fromPlan(plan, null, today, null, 0);
        assertNull(model.sourceWorkoutUuid());
        assertEquals(0, model.sourcePrescriptionRevision());
        TrainingSession session = model.toTrainingSession(0);
        assertNull(session.getSourceWorkoutUuid());
        assertEquals(0, session.getSourcePrescriptionRevision());
    }

    private String report(TrainingPlan plan) {
        IntensityCalculator intensity = new IntensityCalculator();
        service.VolumeCalculator volume = new service.VolumeCalculator();
        FatigueEstimator fatigue = new FatigueEstimator();
        InjuryRiskAnalyzer risk = new InjuryRiskAnalyzer(volume, intensity, fatigue);
        PlanScoringService scoring = new PlanScoringService(volume, intensity, fatigue, risk);
        ProgressAnalyzer progress = new ProgressAnalyzer(intensity, fatigue);
        TrainingSuggestionEngine suggestion = new TrainingSuggestionEngine(volume, intensity, fatigue, progress);
        return TrainingReportComposer.compose(plan, today.minusDays(7), today,
                new TrainingReportComposer.Sections(true, true, true, true, true, true, true),
                scoring, fatigue, progress, suggestion, risk);
    }
}
