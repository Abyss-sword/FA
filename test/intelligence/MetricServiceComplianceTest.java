package intelligence;

import model.Exercise;
import model.MuscleGroup;
import model.TrainingPlan;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MetricServiceComplianceTest {

    private final Exercise squat = TestFixtures.weighted("测试深蹲", MuscleGroup.LEGS);
    private final MetricService service = new MetricService(TestFixtures.metaPort("测试深蹲",
            ExerciseMeta.weighted("杠铃", MuscleGroup.LEGS)));
    private final LocalDate plannedDate = LocalDate.of(2026, 1, 5);

    private PlannedSchedule schedule(int plannedSets) {
        return PlannedSchedule.of(PlannedSchedule.ScheduledWorkout.of(plannedDate,
                new PlannedSchedule.PlannedExercise("测试深蹲", plannedSets)));
    }

    @Test
    void complianceIsCompletedPlannedSetsOverDuePlannedSets() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        TestFixtures.session(plan, plannedDate, TestFixtures.record(squat,
                TestFixtures.set(60, 10), TestFixtures.set(60, 8)));
        ComplianceReport report = service.compliance(plan, schedule(3), plannedDate.plusDays(5));
        assertTrue(report.hasPlan());
        assertEquals(3, report.duePlannedSets());
        assertEquals(2, report.completedPlannedSets());
        assertEquals(0.67, report.complianceRatio().value(), 1e-9);
        assertEquals(67.0, report.percent(), 1e-6);
        assertEquals(1, report.dueSessions());
        assertEquals(1, report.completedSessions());
        assertEquals(DataCompleteness.FULL, report.completeness());
        assertTrue(report.notes().stream().anyMatch(note -> note.contains("分母")));
    }

    @Test
    void extraSetsAreCountedSeparatelyWithoutChangingDenominator() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        TestFixtures.session(plan, plannedDate, TestFixtures.record(squat,
                TestFixtures.set(60, 10), TestFixtures.set(60, 10),
                TestFixtures.set(60, 8), TestFixtures.set(60, 6)));
        ComplianceReport report = service.compliance(plan, schedule(3), plannedDate.plusDays(5));
        assertEquals(3, report.duePlannedSets());
        assertEquals(3, report.completedPlannedSets());
        assertEquals(1.0, report.complianceRatio().value(), 1e-9);
        assertEquals(1, report.extraSets());
    }

    @Test
    void noPlanReturnsNotApplicableInsteadOfZero() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        ComplianceReport report = service.compliance(plan, PlannedSchedule.empty(), plannedDate);
        assertFalse(report.hasPlan());
        assertNull(report.complianceRatio().value());
        assertEquals(DataCompleteness.INSUFFICIENT, report.completeness());
        assertTrue(report.qualityFlags().contains(QualityFlags.NO_PLAN));
        assertFalse(report.notes().isEmpty());
    }

    @Test
    void noDuePlannedSetsYetReturnsNotApplicable() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        ComplianceReport report = service.compliance(plan, schedule(3), plannedDate.minusDays(1));
        assertFalse(report.hasPlan());
        assertNull(report.complianceRatio().value());
        assertTrue(report.qualityFlags().contains(QualityFlags.NO_DUE_PLANNED_SETS));
    }

    @Test
    void skippedSetsStayInDenominator() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        TestFixtures.session(plan, plannedDate, TestFixtures.record(squat,
                TestFixtures.set(60, 10), TestFixtures.skippedSet(60, 10)));
        ComplianceReport report = service.compliance(plan, schedule(3), plannedDate.plusDays(5));
        assertEquals(3, report.duePlannedSets());
        assertEquals(1, report.completedPlannedSets());
        assertEquals(0.33, report.complianceRatio().value(), 1e-9);
    }

    @Test
    void unmatchedPlannedExerciseIsFlaggedAndStaysInDenominator() {
        Exercise bench = TestFixtures.weighted("测试卧推", MuscleGroup.CHEST);
        TrainingPlan plan = new TrainingPlan("测试计划");
        TestFixtures.session(plan, plannedDate, TestFixtures.record(bench,
                TestFixtures.set(40, 10), TestFixtures.set(40, 10)));
        ComplianceReport report = service.compliance(plan, schedule(3), plannedDate.plusDays(5));
        assertEquals(3, report.duePlannedSets());
        assertEquals(0, report.completedPlannedSets());
        assertEquals(0.0, report.complianceRatio().value(), 1e-9);
        assertTrue(report.qualityFlags().contains(QualityFlags.UNMATCHED_PLANNED_EXERCISE));
        assertTrue(report.notes().stream().anyMatch(note -> note.contains("未匹配")));
    }

    @Test
    void futureScheduledWorkIsNotDue() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        TestFixtures.session(plan, plannedDate, TestFixtures.record(squat, TestFixtures.set(60, 10)));
        PlannedSchedule future = PlannedSchedule.of(PlannedSchedule.ScheduledWorkout.of(
                plannedDate.plusDays(10), new PlannedSchedule.PlannedExercise("测试深蹲", 3)));
        ComplianceReport report = service.compliance(plan, future, plannedDate.plusDays(5));
        assertNull(report.complianceRatio().value());
        assertTrue(report.qualityFlags().contains(QualityFlags.NO_DUE_PLANNED_SETS));
    }
}
