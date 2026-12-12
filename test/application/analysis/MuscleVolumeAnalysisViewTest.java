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
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** MUSCLE_VOLUME 视图测试：直接/间接/等效组口径、肌群过滤、alpha 可配置、空数据不补 0。 */
class MuscleVolumeAnalysisViewTest {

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
        TrainingPlan plan = AnalysisDbHarness.plan("MUSCLE-PLAN");
        AnalysisDbHarness.saveSession(plan, LocalDate.of(2026, 11, 2), "m-a",
                AnalysisDbHarness.weightedRecord("卧推", MuscleGroup.CHEST, 60.0, 8, 8, 8),
                AnalysisDbHarness.weightedRecord("划船", MuscleGroup.BACK, 50.0, 10, 10));
        AnalysisDbHarness.saveSession(plan, LocalDate.of(2026, 11, 9), "m-b",
                AnalysisDbHarness.weightedRecord("卧推", MuscleGroup.CHEST, 62.5, 8, 8));
        return plan;
    }

    @Test
    @DisplayName("按自然周输出直接/间接/等效组；等效组=direct+0.5×indirect")
    void computesDirectIndirectEquivalentSets() {
        TrainingPlan plan = seedSessions();
        AnalysisResult result = AnalysisDbHarness.service(metaPort()).query(plan, AnalysisView.MUSCLE_VOLUME,
                window(), AnalysisFilter.none());

        AnalysisSeries chestDirect = result.seriesById("muscle.chest.direct").orElseThrow();
        assertEquals(2, chestDirect.pointCount());
        assertEquals(3.0, chestDirect.points().get(0).value(), 1e-9);
        assertEquals(2.0, chestDirect.points().get(1).value(), 1e-9);
        assertEquals("sets", chestDirect.unit());
        assertEquals(LocalDate.of(2026, 11, 8), chestDirect.points().get(0).date());
        assertEquals(3, chestDirect.points().get(0).sampleCount());
        for (String sourceId : chestDirect.points().get(0).sourceIds()) {
            assertTrue(AnalysisDbHarness.sessionExistsBySource(sourceId));
        }

        AnalysisSeries armsIndirect = result.seriesById("muscle.arms.indirect").orElseThrow();
        assertEquals(2, armsIndirect.pointCount());
        assertEquals(5.0, armsIndirect.points().get(0).value(), 1e-9);

        AnalysisSeries armsEquivalent = result.seriesById("muscle.arms.equivalent").orElseThrow();
        assertEquals(2.5, armsEquivalent.points().get(0).value(), 1e-9);
        assertEquals(1.0, armsEquivalent.points().get(1).value(), 1e-9);
        assertTrue(armsEquivalent.note().contains("启发式") || armsEquivalent.note().contains("等效组"));

        AnalysisSeries chestEquivalent = result.seriesById("muscle.chest.equivalent").orElseThrow();
        assertEquals(3.0, chestEquivalent.points().get(0).value(), 1e-9);

        AnalysisSection summary = result.sectionById("muscle.summary").orElseThrow();
        assertTrue(summary.rows().stream().anyMatch(row -> row.key().equals("muscle.chest")
                && row.value().contains("直接 5 组")));
    }

    @Test
    @DisplayName("肌群过滤只保留该肌群序列；无数据肌群显式空序列")
    void filtersByMuscleGroup() {
        TrainingPlan plan = seedSessions();
        AnalysisService service = AnalysisDbHarness.service(metaPort());
        AnalysisResult chest = service.query(plan, AnalysisView.MUSCLE_VOLUME, window(),
                AnalysisFilter.ofMuscle(MuscleGroup.CHEST));
        assertFalse(chest.series().isEmpty());
        assertTrue(chest.series().stream().allMatch(series -> series.id().contains("chest")));

        AnalysisResult calves = service.query(plan, AnalysisView.MUSCLE_VOLUME, window(),
                AnalysisFilter.ofMuscle(MuscleGroup.CALVES));
        assertTrue(calves.warnings().stream().anyMatch(text -> text.contains("没有可计入的工作组")));
        assertEquals(3, calves.series().size());
        assertTrue(calves.series().stream().allMatch(series -> series.points().isEmpty()));
    }

    @Test
    @DisplayName("等效组 alpha 可配置、可禁用（禁用时等效组=直接组并标注）")
    void equivalentSetsAreConfigurable() {
        TrainingPlan plan = seedSessions();
        AnalysisService alphaOne = new AnalysisService(new JdbcAnalysisDataSource(), metaPort(),
                AnalysisOptions.defaults().withEquivalentSetAlpha(1.0), AnalysisDbHarness.clock(),
                AnalysisDbHarness.ZONE);
        AnalysisResult result = alphaOne.query(plan, AnalysisView.MUSCLE_VOLUME, window(),
                AnalysisFilter.none());
        AnalysisSeries armsEquivalent = result.seriesById("muscle.arms.equivalent").orElseThrow();
        assertEquals(5.0, armsEquivalent.points().get(0).value(), 1e-9);

        AnalysisService disabled = new AnalysisService(new JdbcAnalysisDataSource(), metaPort(),
                AnalysisOptions.defaults().withEquivalentSetsEnabled(false), AnalysisDbHarness.clock(),
                AnalysisDbHarness.ZONE);
        AnalysisResult disabledResult = disabled.query(plan, AnalysisView.MUSCLE_VOLUME, window(),
                AnalysisFilter.none());
        AnalysisSeries chestEquivalent = disabledResult.seriesById("muscle.chest.equivalent").orElseThrow();
        assertEquals(3.0, chestEquivalent.points().get(0).value(), 1e-9, "禁用后等效组=直接组");
        assertTrue(chestEquivalent.note().contains("禁用"));
    }

    @Test
    @DisplayName("空数据：空序列 + INSUFFICIENT，不显示 0 组")
    void emptyDataIsInsufficient() {
        AnalysisResult result = AnalysisDbHarness.service(metaPort()).query(
                AnalysisDbHarness.plan("MUSCLE-EMPTY"), AnalysisView.MUSCLE_VOLUME, window(),
                AnalysisFilter.none());
        assertEquals(DataCompleteness.INSUFFICIENT, result.dataCompleteness());
        assertTrue(result.series().isEmpty());
        assertTrue(result.warnings().stream().anyMatch(text -> text.contains("没有完成的训练记录")));
    }
}
