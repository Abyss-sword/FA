package intelligence.nutrition;

import application.planning.PlanSnapshotCodec;
import model.Exercise;
import model.MuscleGroup;
import model.TrainingSession;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** ALG-05 周期复盘：M2 处方 JSON 读取、计划/实际差异、进阶事件、非归因。 */
class CycleReviewServiceTest {

    private final CycleReviewService service = new CycleReviewService();
    private final Exercise bench = NutritionTestFixtures.exercise("卧推", MuscleGroup.CHEST);
    private final Exercise row = NutritionTestFixtures.exercise("划船", MuscleGroup.BACK);
    private final Exercise squat = NutritionTestFixtures.exercise("深蹲", MuscleGroup.LEGS);
    private final Exercise crunch = NutritionTestFixtures.exercise("卷腹", MuscleGroup.CORE);

    private PlannedWorkoutSnapshot plannedWorkout(LocalDate date, String name, String planVersionId) {
        return new PlannedWorkoutSnapshot(date, name, planVersionId, List.of(
                new PlannedExerciseSnapshot("卧推", 3, 8, 60.0),
                new PlannedExerciseSnapshot("划船", 2, 10, 50.0)));
    }

    @Test
    void planSnapshotAdapterDecodesM2PrescriptionJson() {
        PlanSnapshotCodec.ExercisePrescription benchPrescription = new PlanSnapshotCodec.ExercisePrescription(
                "卧推", "CHEST", "WEIGHTED", List.of(
                        new PlanSnapshotCodec.SetPrescription(40.0, 10, null, null, 90, true, false),
                        new PlanSnapshotCodec.SetPrescription(60.0, 8, 8.0, 2.0, 90, false, false),
                        new PlanSnapshotCodec.SetPrescription(60.0, 8, 8.0, 2.0, 90, false, false),
                        new PlanSnapshotCodec.SetPrescription(60.0, 8, 8.0, 2.0, 90, false, false)));
        PlanSnapshotCodec.WorkoutPrescription prescription = new PlanSnapshotCodec.WorkoutPrescription(
                "pv-1", "计划A", "上肢日", "胸", "DOUBLE", List.of(benchPrescription));
        LocalDate date = LocalDate.of(2026, 11, 24);
        PlannedWorkoutSnapshot snapshot = PlanSnapshotAdapter.fromPrescriptionJson(
                PlanSnapshotCodec.encodeWorkout(prescription), date);
        assertEquals(date, snapshot.date());
        assertEquals("上肢日", snapshot.name());
        assertEquals("pv-1", snapshot.planVersionId());
        assertEquals(1, snapshot.exercises().size());
        assertEquals(3, snapshot.totalWorkingSets());
        assertEquals(3, snapshot.exercises().get(0).workingSets());
        assertEquals(60.0, snapshot.exercises().get(0).weightKg(), 1e-9);
        assertEquals(8, snapshot.exercises().get(0).reps());
    }

    @Test
    void comparePlannedWorkoutsWithActualPerformance() {
        LocalDate start = LocalDate.of(2026, 11, 23);
        LocalDate end = LocalDate.of(2026, 11, 29);
        List<PlannedWorkoutSnapshot> planned = List.of(
                plannedWorkout(LocalDate.of(2026, 11, 24), "上肢日", "pv-1"),
                new PlannedWorkoutSnapshot(LocalDate.of(2026, 11, 26), "下肢日", "pv-1",
                        List.of(new PlannedExerciseSnapshot("深蹲", 3, 8, 80.0))));
        TrainingSession performed = new TrainingSession(LocalDate.of(2026, 11, 24), "上肢日");
        performed.addRecord(NutritionTestFixtures.record(bench,
                NutritionTestFixtures.set(60, 8), NutritionTestFixtures.set(60, 8)));
        performed.addRecord(NutritionTestFixtures.record(crunch, NutritionTestFixtures.set(0, 15)));
        CycleReview review = service.review(new CycleReviewRequest("测试周期", start, end, planned,
                List.of(performed), List.of(), LocalDateTime.of(2026, 11, 30, 9, 0)));

        assertEquals(2, review.plannedWorkoutCount());
        assertEquals(1, review.performedWorkoutCount());
        assertEquals(8, review.plannedWorkingSets());
        assertEquals(3, review.actualWorkingSets());
        assertEquals(3.0 / 8.0, review.completionRatio(), 1e-9);
        assertTrue(review.warnings().contains(NutritionFlags.PLANNED_WORKOUT_NOT_PERFORMED));
        assertTrue(review.warnings().contains(NutritionFlags.SET_COUNT_DIFFERS_FROM_PLAN));
        assertTrue(review.differences().stream().anyMatch(text -> text.contains("未记录对应训练")));
        assertTrue(review.differences().stream().anyMatch(text -> text.contains("计划 3 组 / 实际 2 组")));
        assertTrue(review.nonAttributionNote().contains("不代表失败"));
        CycleReview.WorkoutComparison first = review.workouts().get(0);
        assertTrue(first.performed());
        assertTrue(first.exercises().stream().anyMatch(exercise -> "卷腹".equals(exercise.exerciseName())
                && exercise.plannedWorkingSets() == null));
    }

    @Test
    void derivedProgressionEventsComeFromRealPerformance() {
        TrainingSession first = NutritionTestFixtures.session(LocalDate.of(2026, 11, 2), "A", bench, 60, 5);
        TrainingSession second = NutritionTestFixtures.session(LocalDate.of(2026, 11, 9), "B", bench, 65, 5);
        CycleReview review = service.review(new CycleReviewRequest("测试周期",
                LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 15), List.of(),
                List.of(first, second), List.of(), null));
        assertTrue(review.warnings().contains(NutritionFlags.NO_PLAN_SNAPSHOTS));
        assertEquals(intelligence.DataCompleteness.PARTIAL, review.dataCompleteness());
        assertNull(review.plannedWorkingSets());
        assertTrue(review.progressionEvents().stream().anyMatch(event ->
                ProgressionEvent.ORIGIN_DERIVED.equals(event.origin())
                        && ProgressionEvent.KIND_ADVANCE.equals(event.kind())
                        && event.exerciseName().equals("卧推")));
    }

    @Test
    void noSessionsMarksMissingDataExplicitly() {
        List<PlannedWorkoutSnapshot> planned = List.of(
                plannedWorkout(LocalDate.of(2026, 11, 24), "上肢日", "pv-1"));
        CycleReview review = service.review(new CycleReviewRequest("测试周期",
                LocalDate.of(2026, 11, 23), LocalDate.of(2026, 11, 29), planned, List.of(), List.of(), null));
        assertTrue(review.warnings().contains(NutritionFlags.NO_PERFORMED_SESSIONS));
        assertEquals(0, review.performedWorkoutCount());
        assertEquals(intelligence.DataCompleteness.PARTIAL, review.dataCompleteness());
        assertFalse(review.workouts().get(0).performed());
    }
}
