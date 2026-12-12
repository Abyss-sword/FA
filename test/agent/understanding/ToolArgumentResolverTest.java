package agent.understanding;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import util.SimpleJson;

import java.time.LocalDate;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 模型参数规范化：事件/区间语义落到工具参数。 */
class ToolArgumentResolverTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 2);

    @Test
    @DisplayName("事件查询覆盖模型传的 limit，改为授权下界 + limit=1")
    void eventQueryOverridesLimit() {
        QueryUnderstanding q = QueryUnderstanding.analyze("我上次训练是什么时候", null, TODAY);
        String normalized = ToolArgumentResolver.normalize("training_history",
                "{\"limit\":5}", q, TODAY, TODAY.minusDays(30));
        Map<String, Object> args = SimpleJson.asObject(SimpleJson.parse(normalized));
        assertEquals(1, ((Number) args.get("limit")).intValue());
        assertEquals(TODAY.minusDays(30).toString(), args.get("from"));
    }

    @Test
    @DisplayName("合并参数：保留 planName/limit 等合法筛选，比较查询给出前后窗口")
    void mergesFiltersAndComparisonWindows() {
        QueryUnderstanding interval = QueryUnderstanding.analyze("最近 14 天训练了几次", null, TODAY);
        String merged = ToolArgumentResolver.normalize("training_history",
                "{\"limit\":30,\"planName\":\"M6 Benchmark Plan\"}", interval, TODAY, null);
        Map<String, Object> args = SimpleJson.asObject(SimpleJson.parse(merged));
        assertEquals(30, ((Number) args.get("limit")).intValue());
        assertEquals("M6 Benchmark Plan", args.get("planName"));

        QueryUnderstanding comparison = QueryUnderstanding.analyze("比上周多练了几次", null, TODAY);
        QueryArgs.ComparisonWindows windows = QueryArgs.comparisonWindows(comparison);
        assertTrue(windows != null);
        assertEquals(7, windows.current().daysInclusive());
        assertEquals(windows.current().from().minusDays(7), windows.previous().from());
        Map<String, Object> comparisonArgs = SimpleJson.asObject(SimpleJson.parse(
                ToolArgumentResolver.normalize("training_history",
                        "{\"limit\":20,\"planName\":\"P\"}", comparison, TODAY, null)));
        assertEquals(windows.previous().from().toString(), comparisonArgs.get("from"));
        assertEquals(windows.current().to().toString(), comparisonArgs.get("to"));
        assertEquals("P", comparisonArgs.get("planName"));
    }

    @Test
    @DisplayName("明确区间覆盖饮食/身体窗口；未知语义保持原参数")
    void intervalAndUnknown() {
        QueryUnderstanding diet = QueryUnderstanding.analyze("最近 14 天饮食完整几天", null, TODAY);
        Map<String, Object> dietArgs = SimpleJson.asObject(SimpleJson.parse(
                ToolArgumentResolver.normalize("diet_summary", "{}", diet, TODAY, null)));
        assertEquals("2026-11-19", dietArgs.get("from"));

        QueryUnderstanding unknown = QueryUnderstanding.analyze("前阵子体重", null, TODAY);
        String original = "{\"limit\":9}";
        assertEquals(original, ToolArgumentResolver.normalize("body_metrics", original,
                unknown, TODAY, null));
        assertTrue(unknown.queryType() == QueryType.UNKNOWN);
    }
}
