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

/** LOAD_RECOVERY 视图测试：负荷分量、描述性 ACWR、历史不足 28 日 N/A、恢复提示缺失显式。 */
class LoadRecoveryAnalysisViewTest {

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
        return AnalysisDbHarness.metaPort(metas);
    }

    @Test
    @DisplayName("历史不足 28 日：ACWR 显示 N/A 并告警，不把 0 当低风险")
    void insufficientHistoryMarksAcwrUnavailable() {
        TrainingPlan plan = AnalysisDbHarness.plan("LOAD-SHORT");
        AnalysisDbHarness.saveSession(plan, LocalDate.of(2026, 11, 20), "l-a",
                AnalysisDbHarness.weightedRecord("卧推", MuscleGroup.CHEST, 60.0, 10));
        AnalysisDbHarness.saveSession(plan, LocalDate.of(2026, 11, 24), "l-b",
                AnalysisDbHarness.weightedRecord("卧推", MuscleGroup.CHEST, 60.0, 10));
        AnalysisResult result = AnalysisDbHarness.service(metaPort()).query(plan, AnalysisView.LOAD_RECOVERY,
                window(), AnalysisFilter.none());
        assertTrue(result.warnings().stream().anyMatch(text -> text.contains("ACWR 不可用")));
        assertTrue(result.warnings().stream().anyMatch(text -> text.contains("不足 28")
                || text.contains("28 个日历日")));
        AnalysisSection current = result.sectionById("load.current").orElseThrow();
        AnalysisSection.Row acwrRow = current.rows().stream()
                .filter(row -> row.key().equals("acwr")).findFirst().orElseThrow();
        assertTrue(acwrRow.value().startsWith("N/A"), "ACWR 不可用时必须显示 N/A：" + acwrRow.value());
        assertEquals(DataCompleteness.INSUFFICIENT, current.completeness());

        AnalysisSeries sets = result.seriesById("load.weekly.working_sets").orElseThrow();
        assertFalse(sets.points().isEmpty(), "窗口内有训练记录时工作组周序列应有数据");
        for (AnalysisPoint point : sets.points()) {
            for (String sourceId : point.sourceIds()) {
                assertTrue(AnalysisDbHarness.sessionExistsBySource(sourceId));
            }
        }
    }

    @Test
    @DisplayName("≥28 日历史：ACWR 可计算为描述性比值，来源可追溯")
    void sufficientHistoryComputesDescriptiveAcwr() {
        TrainingPlan plan = AnalysisDbHarness.plan("LOAD-LONG");
        LocalDate date = LocalDate.of(2026, 10, 5);
        int index = 0;
        while (!date.isAfter(END)) {
            AnalysisDbHarness.saveSession(plan, date, "l-long-" + index++,
                    AnalysisDbHarness.weightedRecord("卧推", MuscleGroup.CHEST, 60.0, 10));
            date = date.plusDays(7);
        }
        AnalysisResult result = AnalysisDbHarness.service(metaPort()).query(plan, AnalysisView.LOAD_RECOVERY,
                window(), AnalysisFilter.none());
        AnalysisSection current = result.sectionById("load.current").orElseThrow();
        AnalysisSection.Row acwrRow = current.rows().stream()
                .filter(row -> row.key().equals("acwr")).findFirst().orElseThrow();
        assertFalse(acwrRow.value().startsWith("N/A"), "历史足够时 ACWR 应是数值：" + acwrRow.value());
        assertFalse(acwrRow.sourceIds().isEmpty(), "ACWR 应带来源会话");
        for (String sourceId : acwrRow.sourceIds()) {
            assertTrue(AnalysisDbHarness.sessionExistsBySource(sourceId));
        }
        assertTrue(result.warnings().stream().noneMatch(text -> text.contains("ACWR 不可用")));
    }

    @Test
    @DisplayName("时长×会话 RPE 只在真实时长+RPE 时计算")
    void srpeRequiresRealDurationAndRpe() {
        TrainingPlan plan = AnalysisDbHarness.plan("LOAD-SRPE");
        AnalysisDbHarness.saveSessionWithTimes(plan, LocalDate.of(2026, 11, 2), "l-srpe",
                "2026-11-02T18:00:00", "2026-11-02T19:00:00",
                AnalysisDbHarness.weightedRecord("卧推", MuscleGroup.CHEST, 60.0, 8.0, 10));
        AnalysisResult result = AnalysisDbHarness.service(metaPort()).query(plan, AnalysisView.LOAD_RECOVERY,
                window(), AnalysisFilter.none());
        AnalysisSeries srpe = result.seriesById("load.weekly.srpe").orElseThrow();
        assertEquals(1, srpe.pointCount());
        assertEquals(480.0, srpe.points().get(0).value(), 1e-6, "60 分钟 × RPE 8 = 480");
        assertEquals("RPE*min", srpe.unit());
        assertTrue(srpe.points().get(0).sourceIds().contains("session:l-srpe"));
    }

    @Test
    @DisplayName("空数据：空序列 + INSUFFICIENT；恢复提示列出缺失输入而非推断")
    void emptyDataIsInsufficientAndMissingInputsExplicit() {
        AnalysisResult result = AnalysisDbHarness.service(metaPort()).query(
                AnalysisDbHarness.plan("LOAD-EMPTY"), AnalysisView.LOAD_RECOVERY, window(),
                AnalysisFilter.none());
        assertEquals(DataCompleteness.INSUFFICIENT, result.dataCompleteness());
        assertTrue(result.warnings().stream().anyMatch(text -> text.contains("没有完成的训练记录")));
        assertTrue(result.series().stream().allMatch(series -> series.points().isEmpty()));
        AnalysisSection recovery = result.sectionById("load.recovery").orElseThrow();
        AnalysisSection.Row missing = recovery.rows().stream()
                .filter(row -> row.key().equals("missing_inputs")).findFirst().orElseThrow();
        assertFalse(missing.value().equals("无"), "缺少主观输入时必须显式列出，不填默认值");
        assertTrue(recovery.note().contains("不等于已恢复"));
    }
}
