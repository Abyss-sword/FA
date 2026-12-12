package agent.understanding;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 共享认知层：时间语义、统一参数、复杂度与路由。 */
class SharedCognitiveLayerTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 2);

    private static QueryUnderstanding analyze(String message) {
        return QueryUnderstanding.analyze(message, null, TODAY);
    }

    @Test
    @DisplayName("时间区间/事件/比较/未知可区分")
    void classifiesTimeIntent() {
        TimeIntent interval = TimeIntentParser.parse("最近 14 天训练了几次", TODAY);
        assertEquals(QueryType.INTERVAL, interval.type());
        assertEquals(LocalDate.of(2026, 11, 19), interval.range().orElseThrow().from());

        TimeIntent event = TimeIntentParser.parse("我上次训练是什么时候", TODAY);
        assertEquals(QueryType.EVENT, event.type());
        assertFalse(event.hasRange(), "事件查询不应被压成固定窗口");

        TimeIntent comparison = TimeIntentParser.parse("比上周多练了几次", TODAY);
        assertEquals(QueryType.COMPARISON, comparison.type());
        assertTrue(comparison.hasRange(), "比较查询应保留对比区间");

        TimeIntent unknown = TimeIntentParser.parse("最近状态怎么样", TODAY);
        assertEquals(QueryType.UNKNOWN, unknown.type());
        assertTrue(unknown.ambiguous(), "“最近”属于歧义说法，应显式保留");

        TimeIntent plain = TimeIntentParser.parse("今天吃什么", TODAY);
        assertEquals(QueryType.INTERVAL, plain.type());
    }

    @Test
    @DisplayName("统一参数：事件查询用宽回看 + limit，不用 7 天")
    void eventArgsAreNotSevenDayWindow() {
        Map<String, Object> eventArgs = util.SimpleJson.asObject(util.SimpleJson.parse(
                QueryArgs.trainingHistory(analyze("我上次训练是什么时候"), TODAY)));
        assertEquals(1, ((Number) eventArgs.get("limit")).intValue());
        assertEquals(TODAY.toString(), eventArgs.get("to"));
        assertEquals(TODAY.minusDays(180).toString(), eventArgs.get("from"),
                "事件查询用授权/默认回看窗口，不压成 7 天");

        Map<String, Object> intervalArgs = util.SimpleJson.asObject(util.SimpleJson.parse(
                QueryArgs.trainingHistory(analyze("最近 14 天训练了几次"), TODAY)));
        assertEquals("2026-11-19", intervalArgs.get("from"));
        assertEquals("2026-12-02", intervalArgs.get("to"));

        Map<String, Object> unknownArgs = util.SimpleJson.asObject(util.SimpleJson.parse(
                QueryArgs.trainingHistory(analyze("最近状态怎么样"), TODAY)));
        assertEquals(20, ((Number) unknownArgs.get("limit")).intValue());
        assertFalse(unknownArgs.containsKey("from"), "未知语义不得强行生成 from");
    }

    @Test
    @DisplayName("饮食/身体/分析窗口使用同一区间")
    void unifiedDietBodyAndAnalysisWindows() {
        QueryUnderstanding diet = analyze("最近 14 天完整饮食有几天");
        Map<String, Object> dietArgs = util.SimpleJson.asObject(
                util.SimpleJson.parse(QueryArgs.diet(diet, TODAY)));
        assertEquals("2026-11-19", dietArgs.get("from"));
        assertEquals(14, QueryArgs.analysisWindowDays(diet, 28));

        QueryUnderstanding body = analyze("四到六个月前我的体重");
        Map<String, Object> bodyArgs = util.SimpleJson.asObject(
                util.SimpleJson.parse(QueryArgs.body(body, TODAY)));
        assertEquals("2026-06-05", bodyArgs.get("from"));
        assertEquals("2026-08-04", bodyArgs.get("to"));

        QueryUnderstanding unknown = analyze("最近的体重");
        assertEquals("{}", QueryArgs.diet(unknown, TODAY));
        assertEquals("{}", QueryArgs.body(unknown, TODAY));
    }

    @Test
    @DisplayName("复杂度与路由：简单任务离线，复杂任务优先进阶运行时")
    void complexityAndRouting() {
        QueryUnderstanding simple = analyze("今天状态怎么样");
        assertEquals(TaskComplexity.SIMPLE, TaskComplexityClassifier.classify(simple));

        QueryUnderstanding standard = analyze("最近 28 天卧推做了多少工作组");
        assertEquals(TaskComplexity.STANDARD, TaskComplexityClassifier.classify(standard));

        QueryUnderstanding complex = analyze("比上周多练了几次，饮食完整几天，卧推重量怎么调");
        assertEquals(TaskComplexity.COMPLEX, TaskComplexityClassifier.classify(complex));

        assertEquals(RuntimeRoutingPolicy.Route.OFFLINE,
                RuntimeRoutingPolicy.recommend(TaskComplexity.SIMPLE, true, true).route());
        assertEquals(RuntimeRoutingPolicy.Route.PI_TOOL,
                RuntimeRoutingPolicy.recommend(TaskComplexity.COMPLEX, true, true).route());
        assertEquals(RuntimeRoutingPolicy.Route.OFFLINE,
                RuntimeRoutingPolicy.recommend(TaskComplexity.COMPLEX, false, false).route());
    }

    @Test
    @DisplayName("未知语义显式保留，不生成日期参数")
    void unknownIsExplicit() {
        QueryUnderstanding q = analyze("前阵子练得怎么样");
        assertEquals(QueryType.UNKNOWN, q.queryType());
        assertTrue(q.ambiguous());
        assertFalse(q.hasDateRange());
        assertTrue(q.notes().stream().anyMatch(note -> note.contains("不生成日期参数")));
    }
}
