package intelligence;

import model.Exercise;
import model.MuscleGroup;
import model.TrainingPlan;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MetricServiceFrequencyTest {

    private final Exercise squat = TestFixtures.weighted("测试深蹲", MuscleGroup.LEGS);
    private final MetricService service = new MetricService(TestFixtures.metaPort("测试深蹲",
            ExerciseMeta.weighted("杠铃", MuscleGroup.LEGS)));

    private TrainingPlan planWithTwoSessionsOnSameDay() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        LocalDate day = LocalDate.of(2026, 11, 25);
        TestFixtures.session(plan, day, TestFixtures.record(squat, TestFixtures.set(60, 10)));
        TestFixtures.session(plan, day, TestFixtures.record(squat, TestFixtures.set(60, 8)));
        TestFixtures.session(plan, LocalDate.of(2026, 11, 20),
                TestFixtures.record(squat, TestFixtures.set(60, 10)));
        return plan;
    }

    @Test
    void sameDayTwoSessionsCountAsOneDay() {
        FrequencyReport report = service.frequency(planWithTwoSessionsOnSameDay(),
                FrequencyBasis.NATURAL_WEEK, LocalDate.of(2026, 11, 25));
        assertEquals("NATURAL_WEEK", report.window().kind());
        assertEquals(1, report.daysFor(MuscleGroup.LEGS));
        assertEquals(1.0, report.trainingDays().value(), 1e-9);
        assertEquals(2, report.trainingDays().sampleCount());
    }

    @Test
    void rollingSevenDayWindowIncludesEarlierDate() {
        FrequencyReport report = service.frequency(planWithTwoSessionsOnSameDay(),
                FrequencyBasis.ROLLING_7D, LocalDate.of(2026, 11, 25));
        assertEquals("ROLLING_7D", report.window().kind());
        assertEquals(LocalDate.of(2026, 11, 19), report.window().start());
        assertEquals(2, report.daysFor(MuscleGroup.LEGS));
    }

    @Test
    void naturalWeekExcludesEarlierWeek() {
        FrequencyReport report = service.frequency(planWithTwoSessionsOnSameDay(),
                FrequencyBasis.NATURAL_WEEK, LocalDate.of(2026, 11, 25));
        assertEquals(LocalDate.of(2026, 11, 23), report.window().start());
        assertEquals(LocalDate.of(2026, 11, 29), report.window().end());
        assertEquals(1, report.daysFor(MuscleGroup.LEGS));
    }

    @Test
    void muscleDatesAreTraceable() {
        FrequencyReport report = service.frequency(planWithTwoSessionsOnSameDay(),
                FrequencyBasis.ROLLING_7D, LocalDate.of(2026, 11, 25));
        assertEquals(java.util.List.of(LocalDate.of(2026, 11, 20), LocalDate.of(2026, 11, 25)),
                report.datesFor(MuscleGroup.LEGS));
        assertTrue(report.muscleFrequency().containsKey(MuscleGroup.LEGS));
    }

    @Test
    void emptyPlanReturnsNullTrainingDays() {
        FrequencyReport report = service.frequency(new TrainingPlan("空计划"),
                FrequencyBasis.NATURAL_WEEK, LocalDate.of(2026, 11, 25));
        assertNull(report.trainingDays().value());
        assertEquals(DataCompleteness.INSUFFICIENT, report.trainingDays().dataCompleteness());
        assertTrue(report.trainingDays().qualityFlags().contains(QualityFlags.NO_HISTORY));
    }
}
