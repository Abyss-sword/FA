package intelligence;

import model.Exercise;
import model.MuscleGroup;
import model.TrainingPlan;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FeatureServiceTest {

    private final Exercise squat = TestFixtures.weighted("测试深蹲", MuscleGroup.LEGS);
    private final FeatureService service = new FeatureService(TestFixtures.metaPort("测试深蹲",
            ExerciseMeta.weighted("杠铃", MuscleGroup.LEGS)));

    private TrainingPlan planWith(List<double[]> weightReps) {
        TrainingPlan plan = new TrainingPlan("测试计划");
        LocalDate date = LocalDate.of(2026, 1, 1);
        for (double[] pair : weightReps) {
            TestFixtures.session(plan, date, TestFixtures.record(squat,
                    TestFixtures.set(pair[0], (int) pair[1])));
            date = date.plusDays(7);
        }
        return plan;
    }

    @Test
    void insufficientHistoryReturnsNullBaselines() {
        FeatureSnapshot snapshot = service.features(planWith(List.of(
                new double[]{60, 10}, new double[]{70, 10})), "测试深蹲");
        assertEquals(2, snapshot.comparableSessionCount());
        assertEquals(DataCompleteness.INSUFFICIENT, snapshot.completeness());
        assertNull(snapshot.baselineWeightKg().value());
        assertNull(snapshot.baselineE1rmKg().value());
        assertNull(snapshot.trendE1rmKgPerWeek().value());
        assertTrue(snapshot.qualityFlags().contains(QualityFlags.INSUFFICIENT_HISTORY));
    }

    @Test
    void threeSessionsGivePartialMedianBaselineAndTrend() {
        FeatureSnapshot snapshot = service.features(planWith(List.of(
                new double[]{60, 10}, new double[]{70, 10}, new double[]{80, 8})), "测试深蹲");
        assertEquals(3, snapshot.comparableSessionCount());
        assertEquals(DataCompleteness.PARTIAL, snapshot.completeness());
        assertEquals(70.0, snapshot.baselineWeightKg().value(), 1e-9);
        assertEquals(93.33, snapshot.baselineE1rmKg().value(), 1e-6);
        assertTrue(snapshot.trendE1rmKgPerWeek().value() > 0);
        assertEquals(3, snapshot.recentSessions().size());
        assertTrue(snapshot.hasSufficientHistory());
    }

    @Test
    void recentSessionsAreLimitedToThree() {
        TrainingPlan plan = planWith(List.of(
                new double[]{50, 10}, new double[]{60, 10}, new double[]{70, 10},
                new double[]{80, 10}, new double[]{90, 10}));
        List<ComparableSession> recent = service.recentSessions(plan, "测试深蹲");
        assertEquals(3, recent.size());
        assertEquals(90.0, recent.get(2).topWorkingWeightKg(), 1e-9);
    }

    @Test
    void warmupOnlySessionDoesNotCountAsRecentValidSession() {
        TrainingPlan plan = planWith(List.of(
                new double[]{60, 10}, new double[]{70, 10}, new double[]{80, 8}));
        TestFixtures.session(plan, LocalDate.of(2026, 2, 1), TestFixtures.record(squat,
                TestFixtures.warmupSet(40, 10)));
        List<ComparableSession> recent = service.recentSessions(plan, "测试深蹲");
        assertEquals(3, recent.size());
        assertEquals(LocalDate.of(2026, 1, 15), recent.get(2).date());
    }

    @Test
    void noHistoryReturnsInsufficient() {
        FeatureSnapshot snapshot = service.features(new TrainingPlan("空计划"), "测试深蹲");
        assertEquals(0, snapshot.comparableSessionCount());
        assertEquals(DataCompleteness.INSUFFICIENT, snapshot.completeness());
        assertTrue(snapshot.qualityFlags().contains(QualityFlags.NO_HISTORY));
        assertNull(snapshot.baselineWeightKg().value());
        assertFalse(snapshot.hasSufficientHistory());
    }

    @Test
    void medianAndPercentileDoNotAssumeDistribution() {
        assertEquals(2.5, FeatureService.median(List.of(1.0, 2.0, 3.0, 4.0)), 1e-9);
        assertEquals(3.0, FeatureService.median(List.of(3.0)), 1e-9);
        assertNull(FeatureService.median(List.of()));
        assertEquals(1.75, FeatureService.percentile(List.of(1.0, 2.0, 3.0, 4.0), 0.25), 1e-9);
    }

    @Test
    void comparableHistoryIsSortedByDate() {
        List<ComparableSession> history = service.comparableHistory(planWith(List.of(
                new double[]{60, 10}, new double[]{70, 10}, new double[]{80, 8})), "测试深蹲");
        assertEquals(3, history.size());
        assertTrue(history.get(0).date().isBefore(history.get(1).date()));
        assertTrue(history.get(1).date().isBefore(history.get(2).date()));
        assertNotNull(history.get(0).sourceId());
    }
}
