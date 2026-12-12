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

class MetricServiceVolumeTest {

    private final Exercise squat = TestFixtures.weighted("测试深蹲", MuscleGroup.LEGS);
    private final Exercise pullUp = TestFixtures.bodyweight("测试引体", MuscleGroup.BACK);
    private final MetricService service = new MetricService(TestFixtures.metaPort("测试深蹲",
            ExerciseMeta.weighted("杠铃", MuscleGroup.LEGS)));

    @Test
    void sumsComparableWeightedVolume() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        TestFixtures.session(plan, LocalDate.of(2026, 1, 5),
                TestFixtures.record(squat, TestFixtures.set(60, 10), TestFixtures.set(60, 8)));
        Metric metric = service.volume(plan);
        assertEquals(1080.0, metric.value(), 1e-9);
        assertEquals("kg", metric.unit());
        assertEquals(2, metric.sampleCount());
        assertEquals(DataCompleteness.FULL, metric.dataCompleteness());
        assertEquals(AlgorithmVersion.ALG_01, metric.algorithmVersion());
        assertEquals(1, metric.sourceIds().size());
    }

    @Test
    void excludesWarmupSetsButMarksThem() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        TestFixtures.session(plan, LocalDate.of(2026, 1, 5), TestFixtures.record(squat,
                TestFixtures.warmupSet(20, 10), TestFixtures.set(60, 10), TestFixtures.set(60, 8)));
        Metric metric = service.volume(plan);
        assertEquals(1080.0, metric.value(), 1e-9);
        assertEquals(2, metric.sampleCount());
        assertTrue(metric.qualityFlags().contains(QualityFlags.WARMUP_EXCLUDED));
        assertEquals(DataCompleteness.PARTIAL, metric.dataCompleteness());
    }

    @Test
    void excludesSkippedSetsAndMarksIncomplete() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        TestFixtures.session(plan, LocalDate.of(2026, 1, 5), TestFixtures.record(squat,
                TestFixtures.set(60, 10), TestFixtures.skippedSet(60, 10)));
        Metric metric = service.volume(plan);
        assertEquals(600.0, metric.value(), 1e-9);
        assertEquals(1, metric.sampleCount());
        assertTrue(metric.qualityFlags().contains(QualityFlags.INCOMPLETE_SET_EXCLUDED));
    }

    @Test
    void emptyHistoryReturnsNullNotZero() {
        Metric metric = service.volume(new TrainingPlan("空计划"));
        assertNull(metric.value());
        assertEquals(DataCompleteness.INSUFFICIENT, metric.dataCompleteness());
        assertEquals(0, metric.sampleCount());
        assertTrue(metric.qualityFlags().contains(QualityFlags.NO_HISTORY));
    }

    @Test
    void bodyweightSetsAreExcludedAndFlagged() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        TestFixtures.session(plan, LocalDate.of(2026, 1, 5),
                TestFixtures.record(pullUp, TestFixtures.set(0, 10)));
        Metric metric = service.volume(plan);
        assertNull(metric.value());
        assertTrue(metric.qualityFlags().contains(QualityFlags.BODYWEIGHT_EXCLUDED));
    }

    @Test
    void unknownWeightIsExcludedAndFlagged() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        TestFixtures.session(plan, LocalDate.of(2026, 1, 5),
                TestFixtures.record(squat, TestFixtures.set(0, 10)));
        Metric metric = service.volume(plan);
        assertNull(metric.value());
        assertTrue(metric.qualityFlags().contains(QualityFlags.UNKNOWN_WEIGHT));
    }

    @Test
    void mixedExercisesAreFlagged() {
        Exercise bench = TestFixtures.weighted("测试卧推", MuscleGroup.CHEST);
        TrainingPlan plan = new TrainingPlan("测试计划");
        TestFixtures.session(plan, LocalDate.of(2026, 1, 5),
                TestFixtures.record(squat, TestFixtures.set(60, 10)),
                TestFixtures.record(bench, TestFixtures.set(40, 10)));
        Metric metric = service.volume(plan);
        assertEquals(1000.0, metric.value(), 1e-9);
        assertTrue(metric.qualityFlags().contains(QualityFlags.MIXED_EXERCISES));
    }

    @Test
    void e1rmUsesEpleyForTwoToTenReps() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        TestFixtures.session(plan, LocalDate.of(2026, 1, 5),
                TestFixtures.record(squat, TestFixtures.set(60, 10)));
        Metric metric = service.e1rm(plan, "测试深蹲");
        assertEquals(80.0, metric.value(), 1e-9);
        assertEquals("kg", metric.unit());
        assertEquals(1, metric.sampleCount());
        assertEquals(AlgorithmVersion.ALG_01, metric.algorithmVersion());
        assertTrue(metric.qualityFlags().contains(QualityFlags.RIR_MISSING));
    }

    @Test
    void e1rmUsesMeasuredWeightForSingleRep() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        TestFixtures.session(plan, LocalDate.of(2026, 1, 5),
                TestFixtures.record(squat, TestFixtures.set(100, 1)));
        Metric metric = service.e1rm(plan, "测试深蹲");
        assertEquals(100.0, metric.value(), 1e-9);
        assertTrue(metric.qualityFlags().contains(QualityFlags.SINGLE_MEASURED));
    }

    @Test
    void e1rmSkipsHighReps() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        TestFixtures.session(plan, LocalDate.of(2026, 1, 5),
                TestFixtures.record(squat, TestFixtures.set(40, 20)));
        Metric metric = service.e1rm(plan, "测试深蹲");
        assertNull(metric.value());
        assertEquals(DataCompleteness.INSUFFICIENT, metric.dataCompleteness());
        assertTrue(metric.qualityFlags().contains(QualityFlags.HIGH_REP_RPE_MISSING));
    }

    @Test
    void e1rmIgnoresWarmupSets() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        TestFixtures.session(plan, LocalDate.of(2026, 1, 5), TestFixtures.record(squat,
                TestFixtures.warmupSet(100, 10), TestFixtures.set(60, 10)));
        Metric metric = service.e1rm(plan, "测试深蹲");
        assertEquals(80.0, metric.value(), 1e-9);
        assertTrue(metric.qualityFlags().contains(QualityFlags.WARMUP_EXCLUDED));
    }

    @Test
    void e1rmFromRawSets() {
        Metric metric = service.e1rm("测试深蹲", List.of(TestFixtures.set(60, 10)));
        assertEquals(80.0, metric.value(), 1e-9);
    }

    @Test
    void e1rmDoesNotMixOtherExercisesHistory() {
        Exercise bench = TestFixtures.weighted("测试卧推", MuscleGroup.CHEST);
        TrainingPlan plan = new TrainingPlan("测试计划");
        TestFixtures.session(plan, LocalDate.of(2026, 1, 5),
                TestFixtures.record(squat, TestFixtures.set(60, 10)),
                TestFixtures.record(bench, TestFixtures.set(100, 5)));
        Metric metric = service.e1rm(plan, "测试深蹲");
        assertEquals(80.0, metric.value(), 1e-9);
    }

    @Test
    void prsCoverFourCategoriesWithComparisonBasis() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        TestFixtures.session(plan, LocalDate.of(2026, 1, 1),
                TestFixtures.record(squat, TestFixtures.set(100, 5)));
        TestFixtures.session(plan, LocalDate.of(2026, 1, 8),
                TestFixtures.record(squat, TestFixtures.set(105, 3)));
        List<PersonalRecord> prs = service.prs(plan);
        assertEquals(4, prs.size());
        assertEquals(105.0, find(prs, PersonalRecordCategory.MAX_WEIGHT).metric().value(), 1e-9);
        assertEquals(5.0, find(prs, PersonalRecordCategory.MAX_REPS).metric().value(), 1e-9);
        assertEquals(116.67, find(prs, PersonalRecordCategory.MAX_E1RM).metric().value(), 1e-6);
        assertEquals(500.0, find(prs, PersonalRecordCategory.SESSION_VOLUME).metric().value(), 1e-9);
        for (PersonalRecord record : prs) {
            assertFalse(record.comparisonBasis().isBlank());
            assertNotNull(record.metric().algorithmVersion());
        }
    }

    @Test
    void bodyweightPrsOnlyHaveRepetitionRecord() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        TestFixtures.session(plan, LocalDate.of(2026, 1, 1),
                TestFixtures.record(pullUp, TestFixtures.set(0, 8)));
        TestFixtures.session(plan, LocalDate.of(2026, 1, 8),
                TestFixtures.record(pullUp, TestFixtures.set(0, 10)));
        List<PersonalRecord> prs = service.prs(plan);
        PersonalRecord maxReps = find(prs, PersonalRecordCategory.MAX_REPS);
        assertEquals(10.0, maxReps.metric().value(), 1e-9);
        PersonalRecord maxWeight = find(prs, PersonalRecordCategory.MAX_WEIGHT);
        assertNull(maxWeight.metric().value());
        assertTrue(maxWeight.metric().qualityFlags().contains(QualityFlags.BODYWEIGHT_EXCLUDED));
    }

    private static PersonalRecord find(List<PersonalRecord> prs, PersonalRecordCategory category) {
        return prs.stream().filter(record -> record.category() == category).findFirst().orElseThrow();
    }
}
