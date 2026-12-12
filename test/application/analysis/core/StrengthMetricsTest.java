package application.analysis.core;

import intelligence.DataCompleteness;
import intelligence.QualityFlags;
import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import service.PlannedWorkoutStore;
import storage.Database;
import util.StoragePaths;

import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 3.3-B3 力量指标：同动作可比 e1RM、最大工作重量、处方达成率与目标指标白名单。
 *
 * <p>测试使用合成 TrainingPlan 与临时数据目录，不接触真实用户数据。</p>
 */
class StrengthMetricsTest {

    private static final LocalDate DAY = LocalDate.of(2026, 1, 5);
    private static final LocalDate DAY_2 = LocalDate.of(2026, 1, 7);

    @TempDir
    static Path tempDir;

    private static String previousDataDir;

    @BeforeAll
    static void isolateDataDir() {
        previousDataDir = System.getProperty(StoragePaths.DATA_DIR_PROPERTY);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, tempDir.resolve("data").toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    @AfterAll
    static void restoreDataDir() {
        if (previousDataDir == null) {
            System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        } else {
            System.setProperty(StoragePaths.DATA_DIR_PROPERTY, previousDataDir);
        }
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    // ------------------------------------------------------------------
    // e1RM / 最大工作重量
    // ------------------------------------------------------------------

    @Test
    @DisplayName("同动作 60kg×10 与 70kg×5 取较高 Epley e1RM，证据指向最佳组")
    void bestE1rmUsesSameExerciseSets() {
        TrainingPlan plan = plan("卧推");
        plan.addSession(session(DAY, plan, "卧推", List.of(
                set("set-bench-warmup", 100, 5, TrainingSet.STATE_COMPLETED, true, 6.0, null, false),
                set("set-bench-60x10", 60, 10, TrainingSet.STATE_COMPLETED, false, 8.0, 2.0, false),
                set("set-bench-70x5", 70, 5, TrainingSet.STATE_COMPLETED, false, 8.0, 2.0, false))));

        List<MetricObservation> observations = StrengthMetrics.observations(
                AnalysisDatasetBuilder.from(plan, Instant.EPOCH));
        MetricObservation e1rm = find(observations, "strength_e1rm_kg", "卧推");
        assertNotNull(e1rm, "应输出卧推 e1RM 观测");
        assertEquals(81.67, e1rm.value(), 1e-9, "60×10=80kg，70×5=81.67kg，取较高值");
        assertEquals("kg", e1rm.unit());
        assertEquals(2, e1rm.sampleCount(), "只有 2 个可估计有效组，热身不参与");
        assertEquals(2, e1rm.effectiveSetCount());
        assertEquals(DataCompleteness.FULL, e1rm.completeness());
        assertEquals(AnalysisRules.RULE_VERSION, e1rm.algorithmVersion());
        assertEquals("set-bench-70x5", e1rm.evidence().get(0).id(), "证据第一项应是最佳组");
        assertEquals("SET", e1rm.evidence().get(0).type());
        assertEquals("卧推", e1rm.evidence().get(0).detail());

        MetricObservation topWeight = find(observations, "strength_top_weight_kg", "卧推");
        assertNotNull(topWeight);
        assertEquals(70.0, topWeight.value(), 1e-9, "热身 100kg 不计入最大工作重量");
        assertEquals("set-bench-70x5", topWeight.evidence().get(0).id());
    }

    @Test
    @DisplayName("不同动作按 exerciseId 分开计算，重动作不会污染其他动作的 e1RM")
    void differentExercisesNeverMixed() {
        TrainingPlan plan = plan("卧推", "深蹲");
        plan.addSession(session(DAY, plan, "卧推", List.of(
                set("set-bench-60x10", 60, 10, TrainingSet.STATE_COMPLETED, false, 8.0, 2.0, false),
                set("set-bench-70x5", 70, 5, TrainingSet.STATE_COMPLETED, false, 8.0, 2.0, false))));
        plan.addSession(session(DAY_2, plan, "深蹲", List.of(
                set("set-squat-100x5", 100, 5, TrainingSet.STATE_COMPLETED, false, 8.0, 2.0, false),
                set("set-squat-110x3", 110, 3, TrainingSet.STATE_COMPLETED, false, 8.0, 2.0, false))));

        List<MetricObservation> observations = StrengthMetrics.observations(
                AnalysisDatasetBuilder.from(plan, Instant.EPOCH));
        List<MetricObservation> e1rms = observations.stream()
                .filter(item -> "strength_e1rm_kg".equals(item.metricId()))
                .toList();
        assertEquals(2, e1rms.size(), "两个动作应各输出一个 e1RM，不合并成 ALL");
        assertEquals(Set.of("卧推", "深蹲"), e1rms.stream()
                .map(MetricObservation::scope).collect(Collectors.toSet()));

        MetricObservation bench = find(observations, "strength_e1rm_kg", "卧推");
        MetricObservation squat = find(observations, "strength_e1rm_kg", "深蹲");
        assertEquals(81.67, bench.value(), 1e-9);
        assertEquals(121.0, squat.value(), 1e-9, "110×3 Epley = 121kg");
        assertTrue(bench.evidence().stream().allMatch(item -> "卧推".equals(item.detail())));
        assertTrue(squat.evidence().stream().allMatch(item -> "深蹲".equals(item.detail())));
    }

    @Test
    @DisplayName("仅 1 个有效组、全热身、全未完成都不给 e1RM 值，原因写入 qualityFlags")
    void insufficientSamplesReturnNull() {
        TrainingPlan single = plan("卧推");
        single.addSession(session(DAY, single, "卧推", List.of(
                set("set-only-one", 60, 10, TrainingSet.STATE_COMPLETED, false, 8.0, 2.0, false))));
        MetricObservation oneSet = find(StrengthMetrics.observations(
                AnalysisDatasetBuilder.from(single, Instant.EPOCH)), "strength_e1rm_kg", "卧推");
        assertNotNull(oneSet);
        assertNull(oneSet.value(), "单组只算一次测量，不冒充同动作可比表现");
        assertEquals(DataCompleteness.INSUFFICIENT, oneSet.completeness());
        assertTrue(oneSet.qualityFlags().contains(QualityFlags.INSUFFICIENT_HISTORY));
        assertEquals(1, oneSet.sampleCount());
        assertEquals("set-only-one", oneSet.evidence().get(0).id());

        TrainingPlan warmupOnly = plan("卧推");
        warmupOnly.addSession(session(DAY, warmupOnly, "卧推", List.of(
                set("set-warmup-only", 40, 10, TrainingSet.STATE_COMPLETED, true, 6.0, null, false))));
        MetricObservation warmup = find(StrengthMetrics.observations(
                AnalysisDatasetBuilder.from(warmupOnly, Instant.EPOCH)), "strength_e1rm_kg", "卧推");
        assertNotNull(warmup, "全热身也要输出 N/A 观测，不能静默消失");
        assertNull(warmup.value());
        assertEquals(DataCompleteness.INSUFFICIENT, warmup.completeness());
        assertTrue(warmup.qualityFlags().contains(QualityFlags.WARMUP_EXCLUDED));
        assertEquals(0, warmup.sampleCount());

        TrainingPlan incompleteOnly = plan("卧推");
        incompleteOnly.addSession(session(DAY, incompleteOnly, "卧推", List.of(
                set("set-planned", 60, 10, TrainingSet.STATE_PLANNED, false, null, null, false),
                set("set-skipped", 60, 8, TrainingSet.STATE_SKIPPED, false, null, null, false))));
        MetricObservation incomplete = find(StrengthMetrics.observations(
                AnalysisDatasetBuilder.from(incompleteOnly, Instant.EPOCH)), "strength_e1rm_kg", "卧推");
        assertNotNull(incomplete);
        assertNull(incomplete.value());
        assertEquals(DataCompleteness.INSUFFICIENT, incomplete.completeness());
        assertTrue(incomplete.qualityFlags().contains(QualityFlags.INCOMPLETE_SET_EXCLUDED));
    }

    @Test
    @DisplayName("高次数>10 与失败组不参与 e1RM 估计，最大工作重量仍取真实完成重量")
    void highRepsAndFailedSetsAreNotEstimated() {
        TrainingPlan plan = plan("卧推");
        plan.addSession(session(DAY, plan, "卧推", List.of(
                set("set-bench-60x12", 60, 12, TrainingSet.STATE_COMPLETED, false, 9.0, 1.0, false),
                set("set-bench-90x5-failed", 90, 5, TrainingSet.STATE_COMPLETED, false, 10.0, 0.0, true),
                set("set-bench-60x10", 60, 10, TrainingSet.STATE_COMPLETED, false, 8.0, 2.0, false))));

        List<MetricObservation> observations = StrengthMetrics.observations(
                AnalysisDatasetBuilder.from(plan, Instant.EPOCH));
        MetricObservation e1rm = find(observations, "strength_e1rm_kg", "卧推");
        assertNotNull(e1rm);
        assertNull(e1rm.value(), "只剩 1 个可估计组，不能给 e1RM");
        assertEquals(DataCompleteness.INSUFFICIENT, e1rm.completeness());
        assertTrue(e1rm.qualityFlags().contains(QualityFlags.HIGH_REP_RPE_MISSING));
        assertTrue(e1rm.qualityFlags().contains(QualityFlags.FAILED_SET));
        assertTrue(e1rm.qualityFlags().contains(QualityFlags.INSUFFICIENT_HISTORY));
        assertEquals(1, e1rm.sampleCount());

        MetricObservation topWeight = find(observations, "strength_top_weight_kg", "卧推");
        assertNotNull(topWeight);
        assertEquals(90.0, topWeight.value(), 1e-9, "失败组记录的 90kg 仍是有效工作重量");
    }

    // ------------------------------------------------------------------
    // 处方达成率
    // ------------------------------------------------------------------

    @Test
    @DisplayName("处方 3 组完成 2 组 → 0.67；无日程/全取消/未来日程 → N/A + NO_PLAN")
    void prescriptionComplianceRatioAndNoPlan() {
        TrainingPlan plan = plan("卧推");
        plan.addSession(session(DAY, plan, "卧推", List.of(
                set("set-bench-1", 60, 10, TrainingSet.STATE_COMPLETED, false, 8.0, 2.0, false),
                set("set-bench-2", 60, 8, TrainingSet.STATE_COMPLETED, false, 8.0, 2.0, false))));
        AnalysisDataset dataset = AnalysisDatasetBuilder.from(plan, Instant.EPOCH);

        List<PlannedWorkoutStore.ScheduledWorkout> schedule = List.of(
                scheduled("sched-planned", DAY, PlannedWorkoutStore.STATE_PLANNED, "卧推", 3),
                scheduled("sched-canceled", DAY.plusDays(2), PlannedWorkoutStore.STATE_CANCELED, "卧推", 10));
        MetricObservation compliance = PrescriptionCompliance.observations(
                dataset, schedule, DAY.plusDays(3)).get(0);
        assertEquals("prescription_compliance_ratio", compliance.metricId());
        assertEquals("ALL", compliance.scope());
        assertEquals("ratio", compliance.unit());
        assertEquals(0.67, compliance.value(), 1e-9, "2/3 按 ALG-01 保留两位 = 0.67");
        assertEquals(3, compliance.sampleCount(), "CANCELED 日程的 10 组不计入分母");
        assertEquals(2, compliance.effectiveSetCount());
        assertEquals(DataCompleteness.FULL, compliance.completeness());
        assertFalse(compliance.qualityFlags().contains(QualityFlags.NO_PLAN));
        assertFalse(compliance.evidence().isEmpty(), "达成率要能回到实际训练会话");

        MetricObservation noPlan = PrescriptionCompliance.observations(
                dataset, List.of(), DAY.plusDays(3)).get(0);
        assertNull(noPlan.value(), "无日程不得按 0% 处理");
        assertEquals(DataCompleteness.INSUFFICIENT, noPlan.completeness());
        assertTrue(noPlan.qualityFlags().contains(QualityFlags.NO_PLAN));

        MetricObservation allCanceled = PrescriptionCompliance.observations(dataset,
                List.of(scheduled("sched-canceled-2", DAY, PlannedWorkoutStore.STATE_CANCELED, "卧推", 10)),
                DAY.plusDays(3)).get(0);
        assertNull(allCanceled.value());
        assertTrue(allCanceled.qualityFlags().contains(QualityFlags.NO_PLAN));

        MetricObservation futureOnly = PrescriptionCompliance.observations(dataset,
                List.of(scheduled("sched-future", DAY.plusDays(5), PlannedWorkoutStore.STATE_PLANNED,
                        "卧推", 3)), DAY.plusDays(3)).get(0);
        assertNull(futureOnly.value(), "截止日之后的日程不应成为应完成组");
        assertTrue(futureOnly.qualityFlags().contains(QualityFlags.NO_PLAN));
    }

    // ------------------------------------------------------------------
    // 目标指标白名单
    // ------------------------------------------------------------------

    @Test
    @DisplayName("目标指标白名单：STRENGTH 默认 e1RM 且禁止有效训练量，单位与定义一致")
    void goalMetricCatalogWhitelist() {
        assertEquals("strength_e1rm_kg", GoalMetricCatalog.defaultMetric("STRENGTH"));
        assertTrue(GoalMetricCatalog.allows("STRENGTH", "strength_e1rm_kg"));
        assertTrue(GoalMetricCatalog.allows("STRENGTH", "strength_top_weight_kg"));
        assertTrue(GoalMetricCatalog.allows("STRENGTH", "prescription_compliance_ratio"));
        assertFalse(GoalMetricCatalog.allows("STRENGTH", "effective_volume_kg"),
                "力量目标禁止用训练量冒充主指标");
        assertFalse(GoalMetricCatalog.forGoalType("STRENGTH").stream()
                .anyMatch(option -> "effective_volume_kg".equals(option.metricId())));
        assertEquals("kg", GoalMetricCatalog.unitOf("strength_e1rm_kg"));
        assertEquals("kg", GoalMetricCatalog.unitOf("strength_top_weight_kg"));
        assertEquals("ratio", GoalMetricCatalog.unitOf("prescription_compliance_ratio"));

        assertEquals("body_weight_kg", GoalMetricCatalog.defaultMetric("FAT_LOSS"));
        assertEquals("kg", GoalMetricCatalog.unitOf("body_weight_kg"));
        assertTrue(GoalMetricCatalog.allows("FAT_LOSS", "body_weight_kg"));
        assertFalse(GoalMetricCatalog.allows("FAT_LOSS", "effective_volume_kg"));

        assertEquals("effective_volume_kg", GoalMetricCatalog.defaultMetric("HYPERTROPHY"));
        assertEquals("average_rpe", GoalMetricCatalog.defaultMetric("RECOVERY"));
        assertTrue(GoalMetricCatalog.allows("RECOVERY", "effective_sessions"));
        assertEquals("training_days", GoalMetricCatalog.defaultMetric("CONSISTENCY"));
        assertEquals("day", GoalMetricCatalog.unitOf("training_days"));

        for (String goalType : List.of("STRENGTH", "HYPERTROPHY", "FAT_LOSS", "RECOVERY", "CONSISTENCY")) {
            List<GoalMetricCatalog.MetricOption> options = GoalMetricCatalog.forGoalType(goalType);
            assertFalse(options.isEmpty(), goalType + " 必须有可选指标");
            assertEquals(options.get(0).metricId(), GoalMetricCatalog.defaultMetric(goalType));
            for (GoalMetricCatalog.MetricOption option : options) {
                assertEquals(option.unit(), GoalMetricCatalog.unitOf(option.metricId()),
                        option.metricId() + " 的单位必须与 MetricCatalog 定义一致");
                assertFalse(option.labelZh().isBlank() || option.labelEn().isBlank());
                assertFalse(option.directions().isEmpty(), option.metricId() + " 必须有允许方向");
            }
        }
        assertTrue(GoalMetricCatalog.forGoalType("UNKNOWN").isEmpty());
        assertFalse(GoalMetricCatalog.allows("UNKNOWN", "strength_e1rm_kg"));
        assertNull(GoalMetricCatalog.defaultMetric("UNKNOWN"));
        assertEquals("", GoalMetricCatalog.unitOf("unknown_metric"));
    }

    // ------------------------------------------------------------------
    // 合成数据工具
    // ------------------------------------------------------------------

    private static TrainingPlan plan(String... exerciseNames) {
        TrainingPlan plan = new TrainingPlan("B3 合成计划");
        for (String name : exerciseNames) {
            MuscleGroup muscle = "深蹲".equals(name) ? MuscleGroup.LEGS : MuscleGroup.CHEST;
            plan.addExercise(new Exercise(name, muscle, ExerciseType.WEIGHTED));
        }
        return plan;
    }

    private static TrainingSession session(LocalDate date, TrainingPlan plan, String exerciseName,
                                           List<TrainingSet> sets) {
        TrainingSession session = new TrainingSession(date, "B3 合成训练");
        session.setUuid(UUID.randomUUID().toString());
        session.setClientId("client-" + date);
        session.addRecord(new TrainingRecord(plan.getExerciseByName(exerciseName), sets, 0.0, 0));
        return session;
    }

    private static TrainingSet set(String uuid, double weight, int reps, String state, boolean warmup,
                                   Double rpe, Double rir, boolean failed) {
        TrainingSet set = new TrainingSet(weight, reps);
        set.setUuid(uuid);
        set.setState(state);
        set.setWarmup(warmup);
        set.setRpe(rpe);
        set.setRir(rir);
        set.setFailed(failed);
        return set;
    }

    private static PlannedWorkoutStore.ScheduledWorkout scheduled(String uuid, LocalDate date, String state,
                                                                  String exerciseName, int sets) {
        return new PlannedWorkoutStore.ScheduledWorkout(uuid, "B3 合成计划", date, "上肢", "",
                "", "", state, 1,
                List.of(new PlannedWorkoutStore.PlannedExercise(exerciseName, sets, 10, 8.0, 60.0)));
    }

    private static MetricObservation find(List<MetricObservation> observations, String metricId,
                                          String scope) {
        for (MetricObservation observation : observations) {
            if (metricId.equals(observation.metricId()) && scope.equals(observation.scope())) {
                return observation;
            }
        }
        return null;
    }
}
