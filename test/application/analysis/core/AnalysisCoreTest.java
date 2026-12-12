package application.analysis.core;

import intelligence.DataCompleteness;
import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** 3.3-A 统一数据契约/指标/充分度：组状态、未知 RPE、窗口与风险样本门槛。 */
class AnalysisCoreTest {

    private static final LocalDate TODAY = LocalDate.now();

    private static TrainingPlan plan() {
        TrainingPlan plan = new TrainingPlan("3.3-A 合成计划");
        plan.addExercise(new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        plan.addExercise(new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED));
        return plan;
    }

    private static TrainingSet set(double weight, int reps, String state, boolean warmup, Double rpe) {
        TrainingSet value = new TrainingSet(weight, reps);
        value.setState(state);
        value.setWarmup(warmup);
        value.setRpe(rpe);
        value.setUuid(UUID.randomUUID().toString());
        return value;
    }

    private static TrainingSession session(TrainingPlan plan, LocalDate date, List<TrainingSet> bench,
                                           List<TrainingSet> squat) {
        TrainingSession session = new TrainingSession(date, "合成训练");
        session.setUuid(UUID.randomUUID().toString());
        session.setClientId("client-" + date);
        session.addRecord(new TrainingRecord(plan.getExerciseByName("卧推"), bench, 8.0, 0));
        if (!squat.isEmpty()) {
            session.addRecord(new TrainingRecord(plan.getExerciseByName("深蹲"), squat, 8.0, 0));
        }
        return session;
    }

    private static TrainingPlan mixedPlan() {
        TrainingPlan plan = plan();
        plan.addSession(session(plan, TODAY.minusDays(10),
                List.of(set(60, 8, TrainingSet.STATE_COMPLETED, false, null),
                        set(40, 10, TrainingSet.STATE_COMPLETED, true, null),
                        set(80, 5, TrainingSet.STATE_SKIPPED, false, 9.0),
                        set(70, 6, TrainingSet.STATE_PLANNED, false, null)),
                List.of(set(100, 5, TrainingSet.STATE_COMPLETED, false, null))));
        plan.addSession(session(plan, TODAY.minusDays(5),
                List.of(set(65, 5, TrainingSet.STATE_COMPLETED, false, 7.0)),
                List.of(set(110, 3, TrainingSet.STATE_SKIPPED, false, null))));
        plan.addSession(session(plan, TODAY,
                List.of(set(70, 3, TrainingSet.STATE_COMPLETED, false, 8.0)),
                List.of(set(120, 3, TrainingSet.STATE_COMPLETED, false, 8.0))));
        return plan;
    }

    @Test
    @DisplayName("有效组/热身/跳过/未完成与 RPE 回退规则只在一处定义")
    void datasetCountsAndRules() {
        AnalysisDataset dataset = AnalysisDatasetBuilder.from(mixedPlan(), Instant.EPOCH);
        AnalysisDataset.Counts counts = dataset.counts();
        assertEquals(9, counts.totalSets());
        assertEquals(5, counts.effectiveWorkingSets());
        assertEquals(1, counts.warmupSets());
        assertEquals(2, counts.skippedSets());
        assertEquals(1, counts.pendingSets());
        assertEquals(3, counts.effectiveSessions());
        assertEquals(3, counts.distinctTrainingDays());
        assertEquals(2, counts.effectiveExercises());
        assertEquals(1875.0, counts.effectiveVolumeKg(), 1e-9);
        assertEquals(5, counts.rpeSamples(), "set RPE 缺失时回退 record RPE；未知不按 0");
        assertEquals(7.8, counts.averageRpe(), 1e-9);
        assertEquals(5, dataset.effectivePlan().getSessions().stream()
                .mapToInt(s -> s.getRecords().stream().mapToInt(TrainingRecord::getSetCount).sum()).sum());
        assertTrue(dataset.sets().stream().filter(AnalysisDataset.SetInfo::effective)
                .allMatch(s -> s.effectiveRpe() != null && s.effectiveRpe() > 0));

        AnalysisDataset oneDay = dataset.window(TODAY.minusDays(10), TODAY.minusDays(10));
        assertEquals(2, oneDay.counts().effectiveWorkingSets());
        assertEquals(1, oneDay.counts().effectiveSessions());
        assertEquals(980.0, oneDay.counts().effectiveVolumeKg(), 1e-9);
        assertNotEquals(dataset.datasetVersion(), oneDay.datasetVersion(),
                "窗口不改变源版本，但裁剪后的数据契约仍可独立追溯");
    }

    @Test
    @DisplayName("指标观测带窗口/单位/算法/证据；充分度按任务独立")
    void metricObservationsAndSufficiency() {
        AnalysisDataset dataset = AnalysisDatasetBuilder.from(mixedPlan(), Instant.EPOCH);
        UnifiedAnalysisService service = new UnifiedAnalysisService();
        List<MetricObservation> observations = service.observations(dataset);
        MetricObservation sets = service.observation(dataset, "effective_sets", "ALL");
        MetricObservation volume = service.observation(dataset, "effective_volume_kg", "ALL");
        MetricObservation rpe = service.observation(dataset, "average_rpe", "ALL");
        MetricObservation bench = service.observation(dataset, "exercise_volume_kg", "卧推");
        assertNotNull(sets);
        assertEquals(5.0, sets.value(), 1e-9);
        assertEquals("set", sets.unit());
        assertEquals(5, sets.sampleCount());
        assertFalse(sets.evidence().isEmpty());
        assertEquals(AnalysisRules.RULE_VERSION, sets.algorithmVersion());
        assertEquals(1875.0, volume.value(), 1e-9);
        assertEquals(7.8, rpe.value(), 1e-9);
        assertEquals(1015.0, bench.value(), 1e-9);
        assertTrue(observations.size() >= 8);

        Map<AnalysisTask, SufficiencyAssessment> all = ProfessionalSufficiency.assessAll(dataset);
        assertTrue(all.get(AnalysisTask.FATIGUE).sufficient());
        assertTrue(all.get(AnalysisTask.PROGRESS).sufficient());
        assertFalse(all.get(AnalysisTask.RISK).sufficient(), "3 次/5 组不能做风险预测");
        assertTrue(all.get(AnalysisTask.INTENSITY).sufficient());
        assertEquals("RISK_SAMPLE_GATE", all.get(AnalysisTask.RISK).reasonCode());
        assertTrue(ProfessionalSufficiency.forExercise(dataset, "卧推", AnalysisTask.EXERCISE_PROGRESS).sufficient());
    }

    @Test
    @DisplayName("未知 RPE 不计算平均值，也不按 0；稀疏历史不能只靠天数通过风险门槛")
    void unknownRpeAndRiskSampleGate() {
        TrainingPlan plan = plan();
        TrainingSession session = new TrainingSession(TODAY, "未知 RPE");
        session.setUuid(UUID.randomUUID().toString());
        session.addRecord(new TrainingRecord(plan.getExerciseByName("卧推"),
                List.of(set(50, 10, TrainingSet.STATE_COMPLETED, false, null)), 0.0, 0));
        plan.addSession(session);
        AnalysisDataset dataset = AnalysisDatasetBuilder.from(plan, Instant.EPOCH);
        assertEquals(0, dataset.counts().rpeSamples());
        assertNull(dataset.counts().averageRpe());
        MetricObservation rpe = new UnifiedAnalysisService().observation(dataset, "average_rpe", "ALL");
        assertNotNull(rpe);
        assertNull(rpe.value());
        assertEquals(DataCompleteness.INSUFFICIENT, rpe.completeness());
        assertTrue(rpe.qualityFlags().contains("UNKNOWN_RPE_PRESENT"));
        MetricObservation noSets = new UnifiedAnalysisService().observation(
                AnalysisDatasetBuilder.from(plan(), Instant.EPOCH), "effective_sets", "ALL");
        assertNotNull(noSets);
        assertEquals(DataCompleteness.INSUFFICIENT, noSets.completeness());

        TrainingPlan sparse = plan();
        for (int i = 0; i < 6; i++) {
            sparse.addSession(session(sparse, TODAY.minusDays(15 - i * 3),
                    List.of(set(50 + i, 8, TrainingSet.STATE_COMPLETED, false, null)),
                    List.of(set(80 + i, 5, TrainingSet.STATE_COMPLETED, false, null))));
        }
        AnalysisDataset riskReady = AnalysisDatasetBuilder.from(sparse, Instant.EPOCH);
        assertTrue(riskReady.counts().effectiveSessions() >= 6);
        assertTrue(riskReady.counts().effectiveWorkingSets() >= 12);
        assertTrue(ProfessionalSufficiency.assess(riskReady, AnalysisTask.RISK).sufficient());
    }
}
