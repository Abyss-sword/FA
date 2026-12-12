package api;

import application.planning.PlanSnapshotCodec;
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
import service.PlannedWorkoutStore;
import storage.Database;
import storage.DatabaseTrainingPlanStorage;
import storage.TrainingSessionStorage;
import util.StoragePaths;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 移动端只读处方：同日多条日程必须显式选择，选中后来源/处方来自同一对象。 */
class ApiReadServiceTest {

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() throws Exception {
        Path data = tempDir.resolve("data");
        Files.createDirectories(data);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, data.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        TrainingPlan plan = new TrainingPlan("Read Plan");
        plan.addExercise(new Exercise("Bench Press", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        new DatabaseTrainingPlanStorage().savePlanDefinition(plan);
    }

    @AfterEach
    void tearDown() {
        Database.resetForTesting();
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
    }

    @Test
    @DisplayName("同日两条日程：无 workoutId 返回 selectionRequired + 候选；指定 workoutId 返回该对象处方")
    void sameDaySchedulesRequireExplicitSelection() {
        LocalDate date = LocalDate.now();
        String uuidA = seed(date, "Day A", 70.0);
        String uuidB = seed(date, "Day B", 50.0);
        ApiReadService reader = new ApiReadService(90);

        Map<String, Object> ambiguous = reader.prescription(date, null, "Read Plan");
        assertEquals(false, ambiguous.get("available"));
        assertEquals(true, ambiguous.get("selectionRequired"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> candidates = (List<Map<String, Object>>) ambiguous.get("candidates");
        assertEquals(2, candidates.size());
        assertTrue(candidates.stream().anyMatch(c -> uuidA.equals(c.get("workoutId"))));
        assertTrue(candidates.stream().anyMatch(c -> uuidB.equals(c.get("workoutId"))));

        Map<String, Object> selectedA = reader.prescription(date, uuidA, "Read Plan");
        assertEquals(true, selectedA.get("available"));
        assertEquals(uuidA, selectedA.get("workoutId"));
        assertEquals(date.toString(), selectedA.get("scheduledDate"));
        assertEquals(1, selectedA.get("revision"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> exercises = (List<Map<String, Object>>) selectedA.get("exercises");
        assertEquals(1, exercises.size());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> sets = (List<Map<String, Object>>) exercises.get(0).get("plannedSets");
        assertEquals(2, sets.size());
        assertEquals(70.0, ((Number) sets.get(0).get("weightKg")).doubleValue(), 1e-9);

        Map<String, Object> selectedB = reader.prescription(date, uuidB, "Read Plan");
        assertEquals(uuidB, selectedB.get("workoutId"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> bExercises = (List<Map<String, Object>>) selectedB.get("exercises");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> bSets = (List<Map<String, Object>>) bExercises.get(0).get("plannedSets");
        assertEquals(50.0, ((Number) bSets.get(0).get("weightKg")).doubleValue(), 1e-9);
    }

    @Test
    @DisplayName("今日摘要聚合当天全部会话的训练量/组数，不只取第一条")
    @SuppressWarnings("unchecked")
    void todayAggregatesAllSameDaySessions() {
        LocalDate date = LocalDate.now().minusDays(1);
        TrainingPlan plan = new DatabaseTrainingPlanStorage().loadPlanDefinition("Read Plan");
        Exercise bench = plan.getExerciseByName("Bench Press");
        TrainingSession plannedSession = new TrainingSession(date, "Day A");
        plannedSession.setClientId("today-plan-a");
        plannedSession.addRecord(new TrainingRecord(bench,
                List.of(new TrainingSet(60, 8)), 8.0, 0.0));
        TrainingSession freeSession = new TrainingSession(date, "自由训练");
        freeSession.setClientId("today-free-b");
        freeSession.addRecord(new TrainingRecord(bench,
                List.of(new TrainingSet(40, 10), new TrainingSet(42.5, 8)), 8.0, 0.0));
        TrainingSessionStorage storage = new TrainingSessionStorage();
        storage.saveSessionIdempotent(plan, plannedSession);
        storage.saveSessionIdempotent(plan, freeSession);

        Map<String, Object> today = new ApiReadService(90).today(date, "Read Plan");
        Map<String, Object> training = (Map<String, Object>) today.get("training");
        assertEquals(true, training.get("recorded"));
        assertEquals(2, ((Number) training.get("sessionCount")).intValue(),
                "同日两条会话都必须计入");
        assertEquals(2, ((Number) training.get("exerciseCount")).intValue());
        assertEquals(3, ((Number) training.get("setCount")).intValue());
        assertEquals(60 * 8 + 40 * 10 + 42.5 * 8,
                ((Number) training.get("volumeKg")).doubleValue(), 1e-6);
    }

    private static String seed(LocalDate date, String name, double weight) {
        String prescription = PlanSnapshotCodec.encodeWorkout(
                new PlanSnapshotCodec.WorkoutPrescription("pv-1", "Read Plan", name, "chest", null,
                        List.of(new PlanSnapshotCodec.ExercisePrescription("Bench Press", "CHEST",
                                "WEIGHTED", List.of(
                                        new PlanSnapshotCodec.SetPrescription(weight, 8, null, null, 90, false, false),
                                        new PlanSnapshotCodec.SetPrescription(weight, 8, null, null, 90, false, false))))));
        return Database.inTransaction(connection -> PlannedWorkoutStore.insertScheduled(connection,
                new PlannedWorkoutStore.NewScheduledWorkout("Read Plan", date, name, "chest", "pv-1",
                        prescription, List.of(), PlannedWorkoutStore.STATE_PLANNED)), "seed read workout");
    }
}
