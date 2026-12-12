package application.analysis;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import intelligence.DataCompleteness;
import model.BodyMeasurement;
import util.AppPreferences;
import util.Units;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** BODY 视图测试：来源可追溯、缺失不虚构趋势、kg/lb 不改变存储值。 */
class BodyAnalysisViewTest {

    private static final LocalDate START = LocalDate.of(2026, 11, 1);
    private static final LocalDate END = LocalDate.of(2026, 11, 15);

    @BeforeEach
    void setUp() {
        AnalysisDbHarness.clearAll();
    }

    private static AnalysisWindow window() {
        return AnalysisWindow.custom(START, END);
    }

    @Test
    @DisplayName("BODY 实测序列按日期升序，每个点 sourceIds 可回查到 body_data 原始记录")
    void measuredPointsTraceBackToBodyRows() {
        for (int i = 0; i < 10; i++) {
            AnalysisDbHarness.saveBody(START.plusDays(i), 80.0 + i * 0.1, 18.0 + i * 0.1, 90.0);
        }
        AnalysisResult result = AnalysisDbHarness.service().query(AnalysisDbHarness.plan("BODY-TRACE"),
                AnalysisView.BODY, window(), AnalysisFilter.none());

        AnalysisSeries weight = result.seriesById("body.weight").orElseThrow();
        assertEquals(10, weight.pointCount());
        assertEquals("kg", weight.unit());
        assertEquals(DataCompleteness.FULL, weight.dataCompleteness());
        LocalDate previous = null;
        for (AnalysisPoint point : weight.points()) {
            if (previous != null) {
                assertTrue(point.date().isAfter(previous), "序列必须按日期升序");
            }
            previous = point.date();
            assertFalse(point.sourceIds().isEmpty(), "每个点都必须有来源");
            for (String sourceId : point.sourceIds()) {
                assertTrue(sourceId.startsWith(AnalysisSourceIds.BODY), "BODY 点来源应为 body:<date>：" + sourceId);
                assertTrue(AnalysisDbHarness.bodyExistsBySource(sourceId), "来源必须能回查到 body_data：" + sourceId);
            }
            BodyMeasurement stored = new storage.BodyDataStorage().getBodyDataByDate(point.date());
            assertNotNull(stored);
            assertEquals(stored.getWeight(), point.rawValue(), 1e-9, "rawValue 应保留存储值（kg）");
            assertEquals(point.rawValue(), point.value(), 1e-9);
            assertEquals(1, point.sampleCount());
        }

        AnalysisSeries fat = result.seriesById("body.fat").orElseThrow();
        assertEquals(10, fat.pointCount());
        assertTrue(fat.note().contains("测量方式"), "体脂序列必须注明测量方式未记录");

        AnalysisSeries trend = result.seriesById("body.weight.trend").orElseThrow();
        assertEquals(7, trend.pointCount(), "7 日窗口 + 4 个样本门槛：从第 4 个测量日起才输出趋势");
        assertEquals(AnalysisSupport.SMOOTHING_VERSION, trend.algorithmVersion());
        assertTrue(trend.note().contains("中位数"));
        for (AnalysisPoint point : trend.points()) {
            assertTrue(point.sampleCount() >= 4);
            for (String sourceId : point.sourceIds()) {
                assertTrue(AnalysisDbHarness.bodyExistsBySource(sourceId));
            }
        }
    }

    @Test
    @DisplayName("缺失日期形成 gap；空库返回空序列 + INSUFFICIENT，不虚构趋势")
    void missingDataDoesNotFabricateTrend() {
        AnalysisDbHarness.saveBody(LocalDate.of(2026, 11, 1), 80.0, null, null);
        AnalysisDbHarness.saveBody(LocalDate.of(2026, 11, 2), 80.4, null, null);
        AnalysisDbHarness.saveBody(LocalDate.of(2026, 11, 5), 80.8, null, null);
        AnalysisResult sparse = AnalysisDbHarness.service().query(AnalysisDbHarness.plan("BODY-GAP"),
                AnalysisView.BODY, AnalysisWindow.custom(LocalDate.of(2026, 11, 1),
                        LocalDate.of(2026, 11, 10)), AnalysisFilter.none());
        AnalysisSeries weight = sparse.seriesById("body.weight").orElseThrow();
        assertEquals(3, weight.pointCount());
        assertEquals(1, weight.gaps().size(), "11-03/11-04 应记为缺失区间");
        AnalysisGap gap = weight.gaps().get(0);
        assertEquals(LocalDate.of(2026, 11, 3), gap.from());
        assertEquals(LocalDate.of(2026, 11, 4), gap.to());
        assertEquals(2, gap.days());
        assertEquals(DataCompleteness.PARTIAL, weight.dataCompleteness());

        AnalysisSeries trend = sparse.seriesById("body.weight.trend").orElseThrow();
        assertEquals(0, trend.pointCount(), "样本不足时趋势必须为空，不能编造");
        assertEquals(DataCompleteness.INSUFFICIENT, trend.dataCompleteness());
        assertTrue(sparse.warnings().stream().anyMatch(text -> text.contains("趋势不可用")
                || text.contains("不虚构趋势") || text.contains("不插值")));

        AnalysisDbHarness.clearAll();
        AnalysisResult empty = AnalysisDbHarness.service().query(AnalysisDbHarness.plan("BODY-EMPTY"),
                AnalysisView.BODY, window(), AnalysisFilter.none());
        assertEquals(DataCompleteness.INSUFFICIENT, empty.dataCompleteness());
        assertEquals(0, empty.totalCount());
        for (AnalysisSeries series : empty.series()) {
            assertTrue(series.points().isEmpty(), "空库不能有数据点：" + series.id());
            assertEquals(DataCompleteness.INSUFFICIENT, series.dataCompleteness());
        }
        assertTrue(empty.warnings().stream().anyMatch(text -> text.contains("没有身体测量记录")));
    }

    @Test
    @DisplayName("kg/lb 切换只影响展示层：分析结果单位与 rawValue 不随偏好改变")
    void unitPreferenceDoesNotChangeStoredValues() {
        LocalDate date = LocalDate.of(2026, 11, 2);
        AnalysisDbHarness.saveBody(date, 80.25, 17.5, 88.0);
        AnalysisService service = AnalysisDbHarness.service();
        AnalysisResult before = service.query(AnalysisDbHarness.plan("BODY-UNITS"), AnalysisView.BODY,
                window(), AnalysisFilter.none());
        AnalysisPoint kgPoint = before.seriesById("body.weight").orElseThrow().points().get(0);
        assertEquals("kg", kgPoint.unit());
        assertEquals(80.25, kgPoint.rawValue(), 1e-9);
        String versionBefore = before.dataVersion();

        try {
            AppPreferences.setString(Units.KEY_WEIGHT, "LB");
            AppPreferences.setString(Units.KEY_LENGTH, "IN");
            AnalysisResult after = service.query(AnalysisDbHarness.plan("BODY-UNITS"), AnalysisView.BODY,
                    window(), AnalysisFilter.none());
            AnalysisPoint poundPoint = after.seriesById("body.weight").orElseThrow().points().get(0);
            assertEquals("kg", poundPoint.unit(), "分析数据层始终输出存储单位 kg");
            assertEquals(kgPoint.rawValue(), poundPoint.rawValue(), 1e-9, "lb 偏好不得改变存储值");
            assertEquals(versionBefore, after.dataVersion(), "单位偏好不是数据变化，不改变数据版本");
            BodyMeasurement stored = new storage.BodyDataStorage().getBodyDataByDate(date);
            assertEquals(80.25, stored.getWeight(), 1e-9, "数据库仍存 kg");
        } finally {
            AppPreferences.setString(Units.KEY_WEIGHT, "KG");
            AppPreferences.setString(Units.KEY_LENGTH, "CM");
        }
    }

    @Test
    @DisplayName("过滤条件对 BODY 无维度：忽略并在 warnings 显式说明")
    void ignoresFilterWithWarning() {
        AnalysisDbHarness.saveBody(LocalDate.of(2026, 11, 2), 80.0, null, null);
        AnalysisResult result = AnalysisDbHarness.service().query(AnalysisDbHarness.plan("BODY-FILTER"),
                AnalysisView.BODY, window(), AnalysisFilter.ofExercise("卧推"));
        assertTrue(result.warnings().stream().anyMatch(text -> text.contains("已忽略过滤条件")));
        assertEquals(1, result.seriesById("body.weight").orElseThrow().pointCount());
    }
}
