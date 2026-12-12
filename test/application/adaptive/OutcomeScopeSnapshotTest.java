package application.adaptive;

import application.ProposalService;
import application.analysis.core.UnifiedAnalysisService;
import service.PlannedWorkoutStore;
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
import storage.DatabaseTrainingPlanStorage;
import storage.TrainingSessionStorage;
import util.StoragePaths;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** C1：结果评价使用决策时的指标范围/目标版本快照，不被后来改动的目标改写。 */
class OutcomeScopeSnapshotTest {

    @TempDir
    Path tempDir;

    private LocalDate today;
    private AdaptiveDecisionService service;
    private TrainingPlan plan;
    private GoalState goal;

    @BeforeEach
    void setUp() throws Exception {
        Path data = tempDir.resolve("data");
        Files.createDirectories(data);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, data.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        today = LocalDate.now();
        plan = new TrainingPlan("范围快照");
        plan.addExercise(new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        plan.addExercise(new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED));
        new DatabaseTrainingPlanStorage().savePlanDefinition(plan);
        saveSession("卧推", today.minusDays(8), 60, 8);
        saveSession("卧推", today.minusDays(2), 60, 8);
        saveSession("深蹲", today.minusDays(7), 200, 5);
        saveSession("深蹲", today.minusDays(1), 205, 5);
        AdaptiveScenarioFixtures.seedWorkout(plan.getName(), today, "卧推", 60, 3);
        service = new AdaptiveDecisionService();
        goal = new GoalState("goal-scope", Database.DEFAULT_PROFILE_ID, "STRENGTH",
                "strength_e1rm_kg", "UP", "卧推", 100.0, 8, "{}", 1, "STEADY",
                "ACTIVE", 1, Instant.now().toString(), null, "kg", null, null, 1.0,
                GoalState.ACHIEVEMENT_NOT_STARTED, null);
        service.saveGoal(goal);
        service.savePolicy(new AdaptivePolicy("policy-scope", Database.DEFAULT_PROFILE_ID,
                "3.3", "STRENGTH",
                List.of(AdaptiveDecisionService.ACTION_COLLECT, AdaptiveDecisionService.ACTION_WAIT,
                        AdaptiveDecisionService.ACTION_REVIEW, AdaptiveDecisionService.ACTION_HOLD,
                        AdaptiveDecisionService.ACTION_PROPOSE),
                "{\"maxWeightIncreasePct\":5}", 0.05, 0, "LOW", true,
                Instant.now().toString(), 28));
        service.saveBaseline(new PersonalBaseline("baseline-scope", Database.DEFAULT_PROFILE_ID,
                "卧推", "strength_e1rm_kg", 76.0, "kg", today.minusDays(28).toString(),
                today.minusDays(2).toString(), 4, 4, "ANALYSIS_DATASET",
                AdaptiveDecisionService.ALGORITHM_VERSION, "FULL", List.of(), null,
                List.of("set:bench"), Instant.now().toString(), goal.id(), 1, "dataset:v1"));
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    @Test
    @DisplayName("决策范围快照：目标改成深蹲后，旧结果仍按卧推评估，不用当前目标范围")
    void outcomeUsesDecisionScopeAfterGoalChanges() {
        DecisionEvent decision = service.evaluate(goal.id(), plan, today);
        assertEquals(AdaptiveDecisionService.ACTION_PROPOSE, decision.action(),
                decision.reasonCodes().toString());
        assertEquals("卧推", decision.basis().metricScope());
        OutcomeEvaluation pending = service.outcomes(decision.id()).stream().findFirst().orElseThrow();
        assertEquals("卧推", pending.plan().expectedScope());
        assertEquals(1, pending.plan().goalRevision());

        PlannedWorkoutStore.ScheduledWorkout scheduled = PlannedWorkoutStore
                .loadScheduled(plan.getName()).stream()
                .filter(workout -> today.equals(workout.date())).findFirst().orElseThrow();
        ProposalService proposals = new ProposalService();
        String proposalId = service.createProposal(decision.id(), proposals,
                scheduled.uuid(), "卧推", 62.5);
        assertEquals(ProposalService.ApplyStatus.APPLIED, service.acceptProposal(
                decision.id(), proposals, proposalId, "test-user").status());

        GoalState changed = new GoalState(goal.id(), goal.profileId(), goal.goalType(),
                goal.targetMetricId(), goal.targetDirection(), "深蹲", 120.0, 8, "{}", 1,
                "STEADY", "ACTIVE", 2, goal.createdAt(), Instant.now().toString(), "kg",
                null, null, 1.0, GoalState.ACHIEVEMENT_IN_PROGRESS, null);
        service.saveGoal(changed);
        assertEquals(2, service.goal(goal.id()).orElseThrow().revision());
        // 决策之后真实完成一次卧推训练；深蹲的高值不能进入旧决策的 scope。
        saveSession("卧推", today, 62.5, 8);

        AdaptiveScenarioFixtures.shiftOutcomeWindow(decision.id(),
                today.minusDays(30), today);

        service.evaluateDueOutcomes(Database.DEFAULT_PROFILE_ID, plan, today);
        List<OutcomeEvaluation> evaluated = service.evaluateDueOutcomes(
                Database.DEFAULT_PROFILE_ID, plan, today.plusDays(30));
        assertEquals(1, evaluated.size());
        OutcomeEvaluation outcome = evaluated.get(0);
        // 目标已改成深蹲 revision 2，但结果仍必须按决策快照 scope=卧推 评估。
        assertEquals("卧推", outcome.plan().expectedScope());
        assertNotNull(outcome.observedValue());
        assertEquals(79.17, outcome.observedValue(), 1.0,
                "应按卧推 e1RM 评估，而不是深蹲的更高值");
        assertFalse(outcome.limitations().contains("LEGACY_SCOPE_FALLBACK"));
    }

    private void saveSession(String exerciseName, LocalDate date, double weight, int reps) {
        TrainingSession session = new TrainingSession(date, exerciseName + "训练");
        session.setEndedAt(date.atTime(23, 59).atZone(java.time.ZoneId.systemDefault())
                .toInstant().toString());
        try {
            PlannedWorkoutStore.loadScheduled(plan.getName()).stream()
                    .filter(workout -> date.equals(workout.date())).findFirst()
                    .ifPresent(workout -> {
                        session.setSourceWorkoutUuid(workout.uuid());
                        session.setSourcePrescriptionRevision((int) workout.revision());
                    });
        } catch (RuntimeException ignored) {
        }
        TrainingSet first = new TrainingSet(weight, reps);
        first.setState(TrainingSet.STATE_COMPLETED);
        first.setUuid(UUID.randomUUID().toString());
        TrainingSet second = new TrainingSet(weight, reps);
        second.setState(TrainingSet.STATE_COMPLETED);
        second.setUuid(UUID.randomUUID().toString());
        session.addRecord(new TrainingRecord(plan.getExerciseByName(exerciseName),
                List.of(first, second), 8.0, 0));
        new TrainingSessionStorage().saveSession(plan, session);
        plan.addSession(session);
    }
}
