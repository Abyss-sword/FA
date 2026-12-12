package application.analysis;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import intelligence.DataCompleteness;
import intelligence.ExerciseMeta;
import intelligence.ExerciseMetaPort;
import model.MuscleGroup;
import model.TrainingPlan;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** STRENGTH 视图测试：e1RM/重量/次数序列、PR、来源、动作/肌群/计划版本过滤。 */
class StrengthAnalysisViewTest {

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
        metas.put("卧推", AnalysisDbHarness.weightedMeta("杠铃", MuscleGroup.CHEST, MuscleGroup.ARMS));
        metas.put("划船", AnalysisDbHarness.weightedMeta("杠铃", MuscleGroup.BACK, MuscleGroup.ARMS));
        return AnalysisDbHarness.metaPort(metas);
    }

    private static TrainingPlan seedSessions() {
        TrainingPlan plan = AnalysisDbHarness.plan("STRENGTH-PLAN");
        AnalysisDbHarness.saveSession(plan, LocalDate.of(2026, 11, 2), "c-a",
                AnalysisDbHarness.weightedRecord("卧推", MuscleGroup.CHEST, 60.0, 10, 8),
                AnalysisDbHarness.weightedRecord("划船", MuscleGroup.BACK, 50.0, 10));
        AnalysisDbHarness.saveSession(plan, LocalDate.of(2026, 11, 9), "c-b",
                AnalysisDbHarness.weightedRecord("卧推", MuscleGroup.CHEST, 62.5, 10));
        AnalysisDbHarness.saveSession(plan, LocalDate.of(2026, 11, 16), "c-c",
                AnalysisDbHarness.weightedRecord("卧推", MuscleGroup.CHEST, 65.0, 8));
        return plan;
    }

    @Test
    @DisplayName("按动作输出 e1RM/重量/次数序列，点按日期升序且来源可回查会话")
    void buildsExerciseSeriesWithSources() {
        TrainingPlan plan = seedSessions();
        AnalysisResult result = AnalysisDbHarness.service(metaPort()).query(plan, AnalysisView.STRENGTH,
                window(), AnalysisFilter.none());
        assertEquals(DataCompleteness.FULL, result.dataCompleteness());

        AnalysisSeries e1rm = result.seriesById("strength.卧推.e1rm").orElseThrow();
        assertEquals(3, e1rm.pointCount());
        assertEquals("kg", e1rm.unit());
        assertEquals(80.0, e1rm.points().get(0).rawValue(), 1e-9);
        assertEquals(83.33, e1rm.points().get(1).rawValue(), 0.01);
        assertEquals(82.33, e1rm.points().get(2).rawValue(), 0.01);
        for (AnalysisPoint point : e1rm.points()) {
            assertFalse(point.sourceIds().isEmpty());
            for (String sourceId : point.sourceIds()) {
                assertTrue(sourceId.startsWith(AnalysisSourceIds.SESSION));
                assertTrue(AnalysisDbHarness.sessionExistsBySource(sourceId), "来源会话必须存在：" + sourceId);
            }
        }

        AnalysisSeries weight = result.seriesById("strength.卧推.top_weight").orElseThrow();
        assertEquals(3, weight.pointCount());
        assertEquals(65.0, weight.points().get(2).rawValue(), 1e-9);

        AnalysisSeries reps = result.seriesById("strength.卧推.best_reps").orElseThrow();
        assertEquals(3, reps.pointCount());
        assertEquals(10.0, reps.points().get(0).rawValue(), 1e-9);

        AnalysisSeries rowingE1rm = result.seriesById("strength.划船.e1rm").orElseThrow();
        assertEquals(1, rowingE1rm.pointCount());
        assertEquals(66.67, rowingE1rm.points().get(0).rawValue(), 0.01);

        AnalysisSection prs = result.sectionById("strength.prs").orElseThrow();
        assertTrue(prs.rows().stream().anyMatch(row -> row.key().contains("MAX_WEIGHT")
                && row.label().contains("卧推") && row.value().equals("60.0")));
        assertTrue(prs.rows().stream().anyMatch(row -> row.key().contains("MAX_E1RM")
                && row.label().contains("卧推") && row.value().equals("83.33")));
        AnalysisSection.Row maxWeightPr = prs.rows().stream()
                .filter(row -> row.key().contains("MAX_WEIGHT") && row.label().contains("卧推"))
                .findFirst().orElseThrow();
        assertEquals(LocalDate.of(2026, 11, 2), maxWeightPr.date());
        assertTrue(AnalysisDbHarness.sessionExistsBySource(maxWeightPr.sourceIds().get(0)));

        AnalysisSection baseline = result.sectionById("strength.baseline").orElseThrow();
        AnalysisSection.Row baselineRow = baseline.rows().stream()
                .filter(row -> row.label().contains("卧推")).findFirst().orElseThrow();
        assertTrue(baselineRow.value().contains("历史可比会话 3 次"));
        assertTrue(baselineRow.value().contains("基线 e1RM"));
        assertTrue(baselineRow.value().contains("基线重量 62.5 kg"));
        assertFalse(baselineRow.sourceIds().isEmpty());
    }

    @Test
    @DisplayName("动作/肌群过滤只保留命中动作；无命中时显式告警")
    void filtersByExerciseAndMuscle() {
        TrainingPlan plan = seedSessions();
        AnalysisService service = AnalysisDbHarness.service(metaPort());

        AnalysisResult byExercise = service.query(plan, AnalysisView.STRENGTH, window(),
                AnalysisFilter.ofExercise("划船"));
        assertTrue(byExercise.series().stream().allMatch(series -> series.id().contains("划船")));
        assertTrue(byExercise.seriesById("strength.卧推.e1rm").isEmpty());

        AnalysisResult byMuscle = service.query(plan, AnalysisView.STRENGTH, window(),
                AnalysisFilter.ofMuscle(MuscleGroup.BACK));
        assertTrue(byMuscle.seriesById("strength.划船.e1rm").isPresent());
        assertTrue(byMuscle.seriesById("strength.卧推.e1rm").isEmpty());

        AnalysisResult noMatch = service.query(plan, AnalysisView.STRENGTH, window(),
                AnalysisFilter.ofExercise("不存在的动作"));
        assertTrue(noMatch.warnings().stream().anyMatch(text -> text.contains("没有命中")));
        assertEquals(DataCompleteness.INSUFFICIENT, noMatch.dataCompleteness());
    }

    @Test
    @DisplayName("计划版本过滤按同日日程版本匹配会话；无命中显式告警")
    void filtersByPlanVersionThroughPlannedWorkouts() {
        TrainingPlan plan = seedSessions();
        AnalysisDbHarness.insertPlanned(plan.getName(), LocalDate.of(2026, 11, 2), "A 日", "draft-version-A",
                "PLANNED", null);
        AnalysisDbHarness.insertPlanned(plan.getName(), LocalDate.of(2026, 11, 9), "B 日", "draft-version-B",
                "PLANNED", null);
        AnalysisResult result = AnalysisDbHarness.service(metaPort()).query(plan, AnalysisView.STRENGTH,
                window(), AnalysisFilter.ofPlanVersion("draft-version-A"));
        AnalysisSeries e1rm = result.seriesById("strength.卧推.e1rm").orElseThrow();
        assertEquals(1, e1rm.pointCount(), "只保留 11-02 的会话");
        assertEquals(LocalDate.of(2026, 11, 2), e1rm.points().get(0).date());

        AnalysisResult noMatch = AnalysisDbHarness.service(metaPort()).query(plan, AnalysisView.STRENGTH,
                window(), AnalysisFilter.ofPlanVersion("missing-version"));
        assertEquals(DataCompleteness.INSUFFICIENT, noMatch.dataCompleteness());
        assertTrue(noMatch.warnings().stream().anyMatch(text -> text.contains("计划版本过滤")));
    }

    @Test
    @DisplayName("空数据返回空序列 + INSUFFICIENT，不生成虚构点")
    void emptyDataIsInsufficient() {
        AnalysisResult result = AnalysisDbHarness.service(metaPort()).query(
                AnalysisDbHarness.plan("STRENGTH-EMPTY"), AnalysisView.STRENGTH, window(),
                AnalysisFilter.none());
        assertEquals(DataCompleteness.INSUFFICIENT, result.dataCompleteness());
        assertTrue(result.series().isEmpty());
        assertTrue(result.warnings().stream().anyMatch(text -> text.contains("没有可用的训练工作表")));
        assertEquals(0, result.totalCount());
    }
}
