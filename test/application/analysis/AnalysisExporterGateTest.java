package application.analysis;

import intelligence.DataCompleteness;
import model.TrainingPlan;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

/** 3.2.3：深度分析/导出与应用报告采用一致的数据充分度门槛。 */
class AnalysisExporterGateTest {

    @BeforeEach
    void setUp() {
        AnalysisDbHarness.clearAll();
    }

    @Test
    @DisplayName("INSUFFICIENT 的深度分析 Markdown 必须显式标注不构成结论")
    void insufficientExportCarriesGate() {
        TrainingPlan empty = new TrainingPlan("EMPTY");
        AnalysisResult result = AnalysisDbHarness.service(AnalysisDbHarness.metaPort(java.util.Map.of()))
                .query(empty, AnalysisView.STRENGTH,
                        AnalysisWindow.custom(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30)),
                        AnalysisFilter.none());
        assertEquals(DataCompleteness.INSUFFICIENT, result.dataCompleteness());
        String markdown = AnalysisExporter.toMarkdown(result);
        assertTrue(markdown.contains("数据充分度门槛"), markdown);
        assertTrue(markdown.contains("不构成趋势或风险结论"), markdown);
        assertTrue(markdown.contains("INSUFFICIENT"), markdown);
    }
}
