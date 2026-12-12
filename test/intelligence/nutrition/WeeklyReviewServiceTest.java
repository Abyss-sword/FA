package intelligence.nutrition;

import model.BodyMeasurement;
import model.DietEntry;
import model.Exercise;
import model.MuscleGroup;
import model.TrainingSession;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** ALG-05 周报：口径/时区、本周 vs 全历史、PR、饮食完整度、决策非归因、数据不足。 */
class WeeklyReviewServiceTest {

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final LocalDate REFERENCE = LocalDate.of(2026, 11, 25);

    private final WeeklyReviewService service = new WeeklyReviewService();
    private final Exercise bench = NutritionTestFixtures.exercise("卧推", MuscleGroup.CHEST);

    private WeeklyReview review(List<TrainingSession> sessions, List<DietEntry> diet,
                                List<BodyMeasurement> body, List<PlannedWorkoutSnapshot> planned,
                                List<DecisionRecord> decisions) {
        return review(ReviewBasis.NATURAL_WEEK, REFERENCE, sessions, diet, body, planned, decisions);
    }

    private WeeklyReview review(ReviewBasis basis, LocalDate reference, List<TrainingSession> sessions,
                                List<DietEntry> diet, List<BodyMeasurement> body,
                                List<PlannedWorkoutSnapshot> planned, List<DecisionRecord> decisions) {
        WeeklyReviewRequest request = new WeeklyReviewRequest(basis, reference, ZONE, sessions, diet, body,
                planned, decisions, LocalDateTime.of(2026, 11, 30, 10, 0));
        return service.review(request);
    }

    @Test
    void naturalWeekAndRollingSevenDaysUseDifferentWindows() {
        List<TrainingSession> sessions = List.of(
                NutritionTestFixtures.session(LocalDate.of(2026, 11, 18), "A", bench, 60, 10),
                NutritionTestFixtures.session(LocalDate.of(2026, 11, 20), "B", bench, 60, 10),
                NutritionTestFixtures.session(LocalDate.of(2026, 11, 23), "C", bench, 60, 10));
        WeeklyReview natural = review(ReviewBasis.NATURAL_WEEK, REFERENCE, sessions, List.of(), List.of(),
                List.of(), List.of());
        WeeklyReview rolling = review(ReviewBasis.ROLLING_7D, REFERENCE, sessions, List.of(), List.of(),
                List.of(), List.of());
        assertEquals(LocalDate.of(2026, 11, 23), natural.window().start());
        assertEquals(LocalDate.of(2026, 11, 29), natural.window().end());
        assertEquals(1, natural.sessionCount());
        assertEquals(LocalDate.of(2026, 11, 19), rolling.window().start());
        assertEquals(REFERENCE, rolling.window().end());
        assertEquals(2, rolling.sessionCount());
        assertEquals(ZONE, natural.window().zoneId());
        assertTrue(natural.warnings().contains(NutritionFlags.WINDOW_ONLY_DATA));
    }

    @Test
    void timezoneChangesNaturalWeekBoundary() {
        Instant instant = Instant.parse("2026-11-30T00:30:00Z");
        ReviewWindow shanghai = ReviewWindow.resolveInstant(ReviewBasis.NATURAL_WEEK, instant,
                ZoneId.of("Asia/Shanghai"));
        ReviewWindow losAngeles = ReviewWindow.resolveInstant(ReviewBasis.NATURAL_WEEK, instant,
                ZoneId.of("America/Los_Angeles"));
        assertEquals(LocalDate.of(2026, 11, 30), shanghai.start());
        assertEquals(LocalDate.of(2026, 12, 6), shanghai.end());
        assertEquals(LocalDate.of(2026, 11, 23), losAngeles.start());
        assertEquals(LocalDate.of(2026, 11, 29), losAngeles.end());
        assertEquals(7, shanghai.days());
    }

    @Test
    void wholeHistoryVolumeIsNotReportedAsThisWeek() {
        List<TrainingSession> sessions = new ArrayList<>();
        sessions.add(NutritionTestFixtures.session(LocalDate.of(2026, 10, 1), "旧训练", bench, 100, 10));
        sessions.add(NutritionTestFixtures.session(LocalDate.of(2026, 10, 8), "旧训练", bench, 100, 10));
        sessions.add(NutritionTestFixtures.session(LocalDate.of(2026, 11, 24), "本周", bench, 60, 10));
        WeeklyReview review = review(sessions, List.of(), List.of(), List.of(), List.of());
        assertEquals(1, review.sessionCount());
        assertEquals(1, review.workingSetCount());
        assertEquals(600.0, review.volumeKg(), 1e-9);
        assertEquals(1, review.workingSetsByMuscle().getOrDefault(MuscleGroup.CHEST.name(), 0));
    }

    @Test
    void personalRecordsCompareOnlyAgainstPriorHistory() {
        List<TrainingSession> sessions = List.of(
                NutritionTestFixtures.session(LocalDate.of(2026, 10, 1), "历史", bench, 100, 5),
                NutritionTestFixtures.session(LocalDate.of(2026, 11, 24), "本周", bench, 105, 5));
        WeeklyReview review = review(sessions, List.of(), List.of(), List.of(), List.of());
        assertEquals(2, review.newPersonalRecordCount());
        assertTrue(review.personalRecords().stream()
                .anyMatch(event -> PrEvent.CATEGORY_WEIGHT.equals(event.category())
                        && event.valueKg() == 105.0 && event.previousBestKg() == 100.0));
        assertTrue(review.personalRecords().stream()
                .anyMatch(event -> PrEvent.CATEGORY_E1RM.equals(event.category())));

        WeeklyReview noHistory = review(List.of(
                NutritionTestFixtures.session(LocalDate.of(2026, 11, 24), "本周", bench, 105, 5)),
                List.of(), List.of(), List.of(), List.of());
        assertEquals(0, noHistory.newPersonalRecordCount());
    }

    @Test
    void rejectedDecisionIsNotAttributedAsFailure() {
        List<DecisionRecord> decisions = List.of(
                new DecisionRecord(LocalDate.of(2026, 11, 20), "PROGRESSION",
                        DecisionStatus.REJECTED, "用户拒绝加重"),
                new DecisionRecord(LocalDate.of(2026, 11, 22), "RECOVERY",
                        DecisionStatus.ACCEPTED, "采纳减量"));
        WeeklyReview review = review(List.of(), List.of(), List.of(), List.of(), decisions);
        assertEquals(1, review.decisionSummary().accepted());
        assertEquals(1, review.decisionSummary().rejected());
        assertEquals(2, review.previousDecisions().size());
        assertTrue(review.nonAttributionNote().contains("未采纳"));
        assertTrue(review.nonAttributionNote().contains("不代表失败"));
        assertTrue(review.decisionSummary().nonAttributionNote().contains("不代表失败"));
        assertFalse(review.suggestions().stream()
                .anyMatch(suggestion -> suggestion.code().contains("FAIL")));
    }

    @Test
    void futureDecisionIsNotIncludedInWeeklyReview() {
        List<DecisionRecord> decisions = List.of(new DecisionRecord(LocalDate.of(2026, 12, 5),
                "PROGRESSION", DecisionStatus.PENDING, "窗口之后的决策"));
        WeeklyReview review = review(List.of(), List.of(), List.of(), List.of(), decisions);
        assertTrue(review.previousDecisions().isEmpty());
        assertTrue(review.warnings().contains(NutritionFlags.NO_DECISION_HISTORY));
    }

    @Test
    void insufficientDataIsExplicitAndKeepsNumbersNull() {
        WeeklyReview review = review(List.of(), List.of(), List.of(), List.of(), List.of());
        assertEquals(intelligence.DataCompleteness.INSUFFICIENT, review.dataCompleteness());
        assertEquals(0, review.sessionCount());
        assertEquals(0, review.workingSetCount());
        assertNull(review.plannedWorkingSetCount());
        assertNull(review.plannedCompletionRatio());
        assertNull(review.diet().meanCaloriesOnCompleteDays());
        assertTrue(review.warnings().contains(NutritionFlags.NO_PLANNED_WORKOUTS));
        assertTrue(review.warnings().contains(NutritionFlags.DIET_RECORDS_INSUFFICIENT));
        assertTrue(review.warnings().contains(NutritionFlags.WEIGHT_TREND_INSUFFICIENT));
        assertTrue(review.warnings().contains(NutritionFlags.NO_DECISION_HISTORY));
        assertTrue(review.suggestions().stream()
                .anyMatch(suggestion -> NutritionFlags.SUGGESTION_NO_SESSIONS_RECORDED
                        .equals(suggestion.code())));
    }

    @Test
    void dietCompletenessCountsOnlyCompleteDaysForMeanCalories() {
        List<DietEntry> diet = List.of(
                NutritionTestFixtures.dietEntry(LocalDate.of(2026, 11, 23), 2400, DietEntry.COMPLETE),
                NutritionTestFixtures.dietEntry(LocalDate.of(2026, 11, 24), 2400, DietEntry.COMPLETE),
                NutritionTestFixtures.dietEntry(LocalDate.of(2026, 11, 25), 2400, DietEntry.COMPLETE),
                NutritionTestFixtures.dietEntry(LocalDate.of(2026, 11, 26), 1000, DietEntry.PARTIAL));
        WeeklyReview review = review(List.of(), diet, List.of(), List.of(), List.of());
        assertEquals(7, review.diet().windowDays());
        assertEquals(4, review.diet().recordedDays());
        assertEquals(3, review.diet().completeDays());
        assertEquals(1, review.diet().partialDays());
        assertEquals(3.0 / 7.0, review.diet().completenessRatio(), 1e-9);
        assertEquals(2400.0, review.diet().meanCaloriesOnCompleteDays(), 1e-9);
        assertTrue(review.warnings().contains(NutritionFlags.DIET_RECORDS_INSUFFICIENT));
    }

    @Test
    void weeklyWeightTrendNeedsFourSamples() {
        List<BodyMeasurement> four = List.of(
                NutritionTestFixtures.body(LocalDate.of(2026, 11, 24), 80.0),
                NutritionTestFixtures.body(LocalDate.of(2026, 11, 25), 80.02),
                NutritionTestFixtures.body(LocalDate.of(2026, 11, 27), 80.04),
                NutritionTestFixtures.body(LocalDate.of(2026, 11, 29), 80.06));
        WeeklyReview withTrend = review(List.of(), List.of(), four, List.of(), List.of());
        assertNotNull(withTrend.weightTrend());
        assertTrue(withTrend.weightTrend().hasWeeklyTrend());
        assertFalse(withTrend.warnings().contains(NutritionFlags.WEIGHT_TREND_INSUFFICIENT));

        WeeklyReview withoutTrend = review(List.of(), List.of(), four.subList(0, 3), List.of(), List.of());
        assertFalse(withoutTrend.weightTrend().hasWeeklyTrend());
        assertTrue(withoutTrend.warnings().contains(NutritionFlags.WEIGHT_TREND_INSUFFICIENT));
    }

    @Test
    void nullWeightMeasurementIsNotTreatedAsZero() {
        BodyMeasurement noWeight = new BodyMeasurement(LocalDate.of(2026, 11, 24));
        WeeklyReview review = review(List.of(), List.of(), List.of(noWeight), List.of(), List.of());
        assertTrue(review.weightTrend().points().isEmpty());
        assertNull(review.weightTrend().latestSmoothedKg());
        assertTrue(review.warnings().contains(NutritionFlags.WEIGHT_TREND_INSUFFICIENT));
    }

    @Test
    void plannedSetsAreComparedWithActualWorkingSets() {
        PlannedWorkoutSnapshot planned = new PlannedWorkoutSnapshot(LocalDate.of(2026, 11, 24), "上肢日",
                "pv-1", List.of(new PlannedExerciseSnapshot("卧推", 3, 8, 60.0)));
        TrainingSession session = NutritionTestFixtures.session(LocalDate.of(2026, 11, 24), "上肢日", bench,
                NutritionTestFixtures.set(60, 8), NutritionTestFixtures.set(60, 8),
                NutritionTestFixtures.warmupSet(40, 10));
        WeeklyReview review = review(List.of(session), List.of(), List.of(), List.of(planned), List.of());
        assertEquals(3, review.plannedWorkingSetCount());
        assertEquals(2, review.workingSetCount());
        assertEquals(2.0 / 3.0, review.plannedCompletionRatio(), 1e-9);
        assertEquals(0, review.extraWorkingSetCount());
        assertTrue(review.suggestions().stream()
                .anyMatch(suggestion -> NutritionFlags.SUGGESTION_PLANNED_COMPLETION_LOW
                        .equals(suggestion.code())));
    }
}
