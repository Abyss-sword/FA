package application.analysis;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 分页与导出测试：长历史按日期轴分页、顺序/总数、CSV/Markdown 内容与来源。 */
class AnalysisPagingExportTest {

    private static final LocalDate START = LocalDate.of(2026, 6, 1);
    private static final LocalDate END = LocalDate.of(2026, 11, 30);
    private static final int RECORDS = 120;

    @BeforeEach
    void setUp() {
        AnalysisDbHarness.clearAll();
        for (int i = 0; i < RECORDS; i++) {
            AnalysisDbHarness.saveBody(START.plusDays(i), 80.0 + i * 0.1, 18.0, 88.0);
        }
    }

    private static AnalysisWindow window() {
        return AnalysisWindow.custom(START, END);
    }

    @Test
    @DisplayName("长历史分页：按日期升序切片，totalCount/nextOffset 正确，最后一页无 next")
    void pagesLongHistoryByDateAxis() {
        AnalysisService service = AnalysisDbHarness.service();
        AnalysisResult full = service.query(AnalysisDbHarness.plan("PAGING-PLAN"), AnalysisView.BODY,
                window(), AnalysisFilter.none());
        assertEquals(RECORDS, full.totalCount(), "未分页时 totalCount 也返回完整日期轴数量");
        assertEquals(RECORDS, full.seriesById("body.weight").orElseThrow().pointCount());
        assertNull(full.nextOffset());

        AnalysisResult page1 = service.query(AnalysisDbHarness.plan("PAGING-PLAN"), AnalysisView.BODY,
                window(), AnalysisFilter.none(), AnalysisPaging.page(1, 50));
        AnalysisSeries weightPage1 = page1.seriesById("body.weight").orElseThrow();
        assertEquals(50, weightPage1.pointCount());
        assertEquals(START, weightPage1.points().get(0).date());
        assertEquals(START.plusDays(49), weightPage1.points().get(49).date());
        assertEquals(RECORDS, page1.totalCount());
        assertEquals(50, page1.nextOffset());
        assertTrue(page1.page().hasMore());

        AnalysisResult page2 = service.query(AnalysisDbHarness.plan("PAGING-PLAN"), AnalysisView.BODY,
                window(), AnalysisFilter.none(), AnalysisPaging.of(50, 50));
        AnalysisSeries weightPage2 = page2.seriesById("body.weight").orElseThrow();
        assertEquals(50, weightPage2.pointCount());
        assertEquals(START.plusDays(50), weightPage2.points().get(0).date());
        assertEquals(100, page2.nextOffset());
        for (int i = 1; i < weightPage2.pointCount(); i++) {
            assertTrue(weightPage2.points().get(i).date().isAfter(weightPage2.points().get(i - 1).date()),
                    "分页后点仍按日期升序");
        }

        AnalysisResult page3 = service.query(AnalysisDbHarness.plan("PAGING-PLAN"), AnalysisView.BODY,
                window(), AnalysisFilter.none(), AnalysisPaging.page(3, 50));
        assertEquals(20, page3.seriesById("body.weight").orElseThrow().pointCount());
        assertNull(page3.nextOffset());
        assertEquals(20, page3.page().returnedCount());
    }

    @Test
    @DisplayName("CSV 导出列固定，含 view/window/unit/date/value/sampleCount/sourceIds")
    void csvContainsRequiredColumnsAndSources() {
        AnalysisResult result = AnalysisDbHarness.service().query(AnalysisDbHarness.plan("EXPORT-CSV"),
                AnalysisView.BODY, window(), AnalysisFilter.none());
        String csv = AnalysisExporter.toCsv(result);
        String[] lines = csv.split("\\R");
        assertEquals(String.join(",", AnalysisExporter.CSV_COLUMNS), lines[0]);
        assertTrue(lines.length >= RECORDS + 1, "CSV 至少包含全部实测点行");
        boolean containsWeightRow = false;
        for (String line : lines) {
            if (line.contains(",body.weight,体重（实测）,kg,2026-06-01,80.0,80.0,1,body:2026-06-01")) {
                containsWeightRow = true;
                break;
            }
        }
        assertTrue(containsWeightRow, "CSV 必须包含实测点及可追溯来源");
        assertTrue(csv.contains("body:2026-06-01"));
        assertEquals("analysis_body_2026-11-30.csv", AnalysisExporter.defaultFileName(result, "csv"));
        assertTrue(AnalysisExporter.defaultFileName(result, ".md").endsWith(".md"));
    }

    @Test
    @DisplayName("Markdown 导出包含口径、序列、明细与来源")
    void markdownContainsSeriesSectionsAndSources() {
        AnalysisResult result = AnalysisDbHarness.service().query(AnalysisDbHarness.plan("EXPORT-MD"),
                AnalysisView.BODY, window(), AnalysisFilter.none());
        String markdown = AnalysisExporter.toMarkdown(result);
        assertTrue(markdown.contains("# 深度分析导出 · 身体变化"));
        assertTrue(markdown.contains("## 序列"));
        assertTrue(markdown.contains("### 体重（实测）"));
        assertTrue(markdown.contains("body:2026-06-01"));
        assertTrue(markdown.contains("## 明细"));
        assertTrue(markdown.contains("### 身体数据汇总"));
        assertTrue(markdown.contains("数据版本"));
        assertTrue(markdown.contains("来源覆盖"));
        assertFalse(markdown.contains("null"));
    }

    @Test
    @DisplayName("导出文件写入：CSV 带 UTF-8 BOM，Markdown 为 UTF-8")
    void writesFilesWithExpectedEncoding() throws Exception {
        AnalysisResult result = AnalysisDbHarness.service().query(AnalysisDbHarness.plan("EXPORT-FILE"),
                AnalysisView.BODY, window(), AnalysisFilter.none());
        Path directory = Files.createTempDirectory("fa-analysis-export-");
        Path csvPath = directory.resolve("analysis.csv");
        Path mdPath = directory.resolve("analysis.md");
        AnalysisExporter.writeCsv(result, csvPath);
        AnalysisExporter.writeMarkdown(result, mdPath);
        byte[] csvBytes = Files.readAllBytes(csvPath);
        assertArrayEquals(new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF},
                new byte[]{csvBytes[0], csvBytes[1], csvBytes[2]}, "CSV 必须带 UTF-8 BOM 供 Excel 识别");
        String csv = new String(csvBytes, 3, csvBytes.length - 3, StandardCharsets.UTF_8);
        assertTrue(csv.startsWith(String.join(",", AnalysisExporter.CSV_COLUMNS)));
        String markdown = Files.readString(mdPath, StandardCharsets.UTF_8);
        assertTrue(markdown.contains("# 深度分析导出 · 身体变化"));
    }
}
