package application.analysis;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import intelligence.DataCompleteness;
import intelligence.ExerciseMeta;
import intelligence.ExerciseMetaPort;
import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingSet;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** CYCLE_REVIEW 视图测试：计划快照 vs 实际、跳过/改期口径、进阶建议采纳不归因失败。 */
class CycleReviewAnalysisViewTest {

    private static final LocalDate START = LocalDate.of(2026, 11, 1);
    private static final LocalDate END = LocalDate.of(2026, 11, 30);

    @BeforeEach
    void setUp() {
        AnalysisDbHarness.clearAll();
    }

    private static AnalysisWindow window() {
        return AnalysisWindow.custom(START, END);
    }

    private static ExerciseMetaPort metaPort() {
        Map<String, ExerciseMeta> metas = new LinkedHashMap<>();
        metas.put("卧推", AnalysisDbHarness.weightedMeta("杠铃", MuscleGroup.CHEST));
        metas.put("划船", AnalysisDbHarness.weightedMeta("杠铃", MuscleGroup.BACK));
        return AnalysisDbHarness.metaPort(metas);
    }

    private static String seedPlanVersion(TrainingPlan plan) {
        plan.addExercise(new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        plan.setPlannedSets("卧推", List.of(new TrainingSet(60.0, 8), new TrainingSet(60.0, 8),
                new TrainingSet(60.0, 8)));
        return AnalysisDbHarness.insertPlanVersion(plan.getUuid(), 1,
                AnalysisDbHarness.planSnapshotJson(plan, 1));
    }

    @Test
    @DisplayName("计划 vs 实际：计划组/完成组/跳过组/完成率、计划版本与周期均可追溯")
    void comparesPlanSnapshotAndActualWithSources() {
        TrainingPlan plan = AnalysisDbHarness.plan("CYCLE-PLAN");
        String versionId = seedPlanVersion(plan);
        String cycleId = AnalysisDbHarness.insertCycle(plan.getUuid(), "增肌周期", 4,
                LocalDate.of(2026, 11, 1), "ACTIVE");
        String planJson = AnalysisDbHarness.workoutJson(plan.getName(), versionId, "Push A",
                AnalysisDbHarness.plannedExercise("卧推", MuscleGroup.CHEST, 3, 60.0, 8),
                AnalysisDbHarness.plannedExercise("划船", MuscleGroup.BACK, 2, 50.0, 10));
        String plannedId = AnalysisDbHarness.insertPlanned(plan.getName(), LocalDate.of(2026, 11, 2),
                "Push A", versionId, "PLANNED", planJson);
        String skippedJson = AnalysisDbHarness.workoutJson(plan.getName(), versionId, "Push B",
                AnalysisDbHarness.plannedExercise("卧推", MuscleGroup.CHEST, 5, 62.5, 8));
        AnalysisDbHarness.insertPlanned(plan.getName(), LocalDate.of(2026, 11, 9), "Push B",
                versionId, "SKIPPED", skippedJson);
        String canceledJson = AnalysisDbHarness.workoutJson(plan.getName(), versionId, "Push C",
                AnalysisDbHarness.plannedExercise("卧推", MuscleGroup.CHEST, 4, 65.0, 8));
        AnalysisDbHarness.insertPlanned(plan.getName(), LocalDate.of(2026, 11, 10), "Push C",
                versionId, "CANCELED", canceledJson);
        AnalysisDbHarness.saveSession(plan, LocalDate.of(2026, 11, 2), "cycle-a",
                AnalysisDbHarness.weightedRecord("卧推", MuscleGroup.CHEST, 60.0, 8, 8, 8),
                AnalysisDbHarness.weightedRecord("划船", MuscleGroup.BACK, 50.0, 10, 10));

        AnalysisDbHarness.insertRecommendation("rec-dismissed", "PROGRESSION", "HOLD", "DISMISSED",
                "LOW", "M2-ALG-02 v1", AnalysisDbHarness.NOW.minusSeconds(5L * 86400), null);
        AnalysisDbHarness.insertProposal("proposal-applied", "UPDATE_PRESCRIPTION", "APPLIED",
                AnalysisDbHarness.NOW.minusSeconds(3L * 86400), "planned_workout", "uuid-applied");
        AnalysisDbHarness.insertRecommendation("rec-accepted", "PROGRESSION", "PROPOSE_INCREASE",
                "ACCEPTED", "MODERATE", "M2-ALG-02 v1", AnalysisDbHarness.NOW.minusSeconds(3L * 86400),
                "proposal-applied");

        AnalysisResult result = AnalysisDbHarness.service(metaPort()).query(plan, AnalysisView.CYCLE_REVIEW,
                window(), AnalysisFilter.none());

        AnalysisSeries planned = result.seriesById("cycle.planned_sets").orElseThrow();
        assertEquals(3, planned.pointCount());
        assertEquals(5.0, planned.points().get(0).value(), 1e-9);
        assertTrue(planned.points().get(0).sourceIds().contains("planned:" + plannedId));

        AnalysisSeries completed = result.seriesById("cycle.completed_sets").orElseThrow();
        assertEquals(1, completed.pointCount());
        assertEquals(5.0, completed.points().get(0).value(), 1e-9);
        assertTrue(completed.points().get(0).sourceIds().contains("session:cycle-a"));

        AnalysisSeries skipped = result.seriesById("cycle.skipped_sets").orElseThrow();
        assertEquals(1, skipped.pointCount());
        assertEquals(LocalDate.of(2026, 11, 9), skipped.points().get(0).date());
        assertEquals(5.0, skipped.points().get(0).value(), 1e-9);

        AnalysisSeries ratio = result.seriesById("cycle.completion_ratio").orElseThrow();
        assertEquals(1.0, ratio.points().get(0).value(), 1e-9);

        AnalysisSection dayRows = result.sectionById("cycle.rows").orElseThrow();
        AnalysisSection.Row completedRow = dayRows.rows().stream()
                .filter(row -> row.date() != null && row.date().equals(LocalDate.of(2026, 11, 2)))
                .findFirst().orElseThrow();
        assertTrue(completedRow.value().contains("完成组 5 组"));
        assertTrue(completedRow.value().contains("完成率 1.0"));
        AnalysisSection.Row skippedRow = dayRows.rows().stream()
                .filter(row -> row.date() != null && row.date().equals(LocalDate.of(2026, 11, 9)))
                .findFirst().orElseThrow();
        assertTrue(skippedRow.value().contains("已跳过"), "SKIPPED 状态应显式展示");
        AnalysisSection.Row canceledRow = dayRows.rows().stream()
                .filter(row -> row.date() != null && row.date().equals(LocalDate.of(2026, 11, 10)))
                .findFirst().orElseThrow();
        assertTrue(canceledRow.value().contains("取消或改期"), "CANCELED 状态应显式说明取消/改期不可区分");

        AnalysisSection versions = result.sectionById("cycle.plan_versions").orElseThrow();
        assertTrue(versions.rows().stream().anyMatch(row -> row.label().contains("计划版本 v1")));
        AnalysisSection cycles = result.sectionById("cycle.cycles").orElseThrow();
        assertTrue(cycles.rows().stream().anyMatch(row -> row.label().contains("增肌周期")));
        assertTrue(cycles.rows().stream().anyMatch(row -> row.sourceIds().contains("cycle:" + cycleId)));

        AnalysisSection progression = result.sectionById("cycle.progression").orElseThrow();
        AnalysisSection.Row dismissed = progression.rows().stream()
                .filter(row -> row.key().contains("rec-dismissed")).findFirst().orElseThrow();
        assertTrue(dismissed.value().contains("未采纳"));
        AnalysisSection.Row accepted = progression.rows().stream()
                .filter(row -> row.key().contains("rec-accepted")).findFirst().orElseThrow();
        assertTrue(accepted.value().contains("已采纳并应用"));
        assertTrue(accepted.sourceIds().contains("proposal:proposal-applied"));
        assertTrue(progression.note().contains("不归因为失败"));
        assertTrue(result.warnings().stream().noneMatch(text -> text.contains("执行失败")));

        Long plannedExists = AnalysisDbHarness.queryLong("SELECT COUNT(*) FROM planned_workout WHERE uuid = ?",
                plannedId);
        assertEquals(1L, plannedExists);
        assertEquals(1L, AnalysisDbHarness.queryLong(
                "SELECT COUNT(*) FROM plan_version WHERE id = ?", versionId));
    }

    @Test
    @DisplayName("缺处方快照：计划组标记未知，不按 0 处理并显式告警")
    void missingPrescriptionIsExplicitUnknown() {
        TrainingPlan plan = AnalysisDbHarness.plan("CYCLE-NO-SNAPSHOT");
        AnalysisDbHarness.insertPlanned(plan.getName(), LocalDate.of(2026, 11, 3), "无快照日",
                null, "PLANNED", null);
        AnalysisResult result = AnalysisDbHarness.service(metaPort()).query(plan, AnalysisView.CYCLE_REVIEW,
                window(), AnalysisFilter.none());
        assertTrue(result.warnings().stream().anyMatch(text -> text.contains("缺少处方快照")));
        assertTrue(result.seriesById("cycle.planned_sets").orElseThrow().points().isEmpty(),
                "计划组未知时不能生成 0 值点");
        AnalysisSection dayRows = result.sectionById("cycle.rows").orElseThrow();
        assertTrue(dayRows.rows().stream().anyMatch(row -> row.value().contains("计划组 未知")));
    }

    @Test
    @DisplayName("计划版本过滤只保留命中版本的日程")
    void filtersPlannedByPlanVersion() {
        TrainingPlan plan = AnalysisDbHarness.plan("CYCLE-VERSIONS");
        String versionA = seedPlanVersion(plan);
        String versionB = AnalysisDbHarness.insertPlanVersion(plan.getUuid(), 2,
                AnalysisDbHarness.planSnapshotJson(plan, 2));
        String jsonA = AnalysisDbHarness.workoutJson(plan.getName(), versionA, "A",
                AnalysisDbHarness.plannedExercise("卧推", MuscleGroup.CHEST, 3, 60.0, 8));
        String jsonB = AnalysisDbHarness.workoutJson(plan.getName(), versionB, "B",
                AnalysisDbHarness.plannedExercise("卧推", MuscleGroup.CHEST, 4, 60.0, 8));
        AnalysisDbHarness.insertPlanned(plan.getName(), LocalDate.of(2026, 11, 4), "A 日", versionA,
                "PLANNED", jsonA);
        AnalysisDbHarness.insertPlanned(plan.getName(), LocalDate.of(2026, 11, 5), "B 日", versionB,
                "PLANNED", jsonB);
        AnalysisDbHarness.insertPlanned(plan.getName(), LocalDate.of(2026, 11, 6), "A 日 2", versionA,
                "PLANNED", jsonA);

        AnalysisResult result = AnalysisDbHarness.service(metaPort()).query(plan, AnalysisView.CYCLE_REVIEW,
                window(), AnalysisFilter.ofPlanVersion(versionA));
        AnalysisSeries planned = result.seriesById("cycle.planned_sets").orElseThrow();
        assertEquals(2, planned.pointCount());
        assertEquals(LocalDate.of(2026, 11, 4), planned.points().get(0).date());
        assertEquals(LocalDate.of(2026, 11, 6), planned.points().get(1).date());
    }

    @Test
    @DisplayName("空数据：没有计划快照时显式告警 + INSUFFICIENT")
    void emptyDataIsInsufficient() {
        AnalysisResult result = AnalysisDbHarness.service(metaPort()).query(
                AnalysisDbHarness.plan("CYCLE-EMPTY"), AnalysisView.CYCLE_REVIEW, window(),
                AnalysisFilter.none());
        assertEquals(DataCompleteness.INSUFFICIENT, result.dataCompleteness());
        assertTrue(result.warnings().stream().anyMatch(text -> text.contains("没有计划日程快照")));
        assertTrue(result.series().stream().allMatch(series -> series.points().isEmpty()));
    }
}
