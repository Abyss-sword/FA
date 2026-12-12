package service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.Map;

/** AI 操作指令解析测试。 */
class AiAgentParserTest {

    @Test
    @DisplayName("解析回复中的 json 操作块并从展示文本中移除")
    void parsesActionsAndStripsBlock() {
        String reply = """
                可以，我先给你安排一个三天的增肌计划。

                ```json
                {"actions":[
                  {"type":"create_week_plan","goal":"MUSCLE_GAIN","days":3,"experience":"BEGINNER"},
                  {"type":"record_diet","date":"2026-11-07","food":"牛肉面","calories":650,
                   "protein":28,"carbs":80,"fat":18}
                ]}
                ```
                """;
        AiAgentParser.ParsedReply parsed = AiAgentParser.parse(reply);
        assertEquals(2, parsed.actions().size());
        assertEquals("create_week_plan", parsed.actions().get(0).type());
        assertEquals("MUSCLE_GAIN", AiAgentParser.text(parsed.actions().get(0).data(), "goal"));
        assertEquals(3, AiAgentParser.number(parsed.actions().get(0).data(), "days", 0), 0.001);
        assertEquals("牛肉面", AiAgentParser.text(parsed.actions().get(1).data(), "food"));
        assertTrue(parsed.text().startsWith("可以"));
        assertFalse(parsed.text().contains("```"));
        assertFalse(parsed.text().contains("actions"));
    }

    @Test
    @DisplayName("解析 AI 自定义训练计划，缺日期时从开始日期顺延")
    void parsesCustomPlan() {
        Map<String, Object> data = util.SimpleJson.asObject(util.SimpleJson.parse("""
                {"type":"create_week_plan","goal":"MUSCLE_GAIN","days":2,"start_date":"2026-11-08",
                 "plan":[
                   {"focus":"push","exercises":[{"name":"卧推","sets":3,"reps":8,"weight":60,"rpe":8},{"name":"推举","sets":3,"reps":10,"rpe":8}]},
                   {"date":"2026-11-10","focus":"legs","exercises":[{"name":"深蹲","sets":3,"reps":8,"rpe":8}]}
                 ]}
                """));
        var workouts = AiAgentParser.parsePlan(data);
        assertEquals(2, workouts.size());
        assertEquals(LocalDate.of(2026, 11, 8), workouts.get(0).date());
        assertEquals(LocalDate.of(2026, 11, 10), workouts.get(1).date());
        assertEquals("卧推", workouts.get(0).exercises().get(0).name());
        assertEquals(3, workouts.get(0).exercises().get(0).sets());
        assertEquals(60, workouts.get(0).exercises().get(0).weight(), 0.001);
        assertEquals("legs", workouts.get(1).focus());
    }

    @Test
    @DisplayName("普通聊天不产生动作")
    void plainReplyHasNoActions() {
        AiAgentParser.ParsedReply parsed = AiAgentParser.parse("今天建议练腿，注意恢复。");
        assertFalse(parsed.hasActions());
        assertEquals("今天建议练腿，注意恢复。", parsed.text());
    }

    @Test
    @DisplayName("非法 JSON 不影响正常展示")
    void invalidJsonIgnored() {
        String reply = "安排如下：\n```json\n{not valid json}\n```";
        AiAgentParser.ParsedReply parsed = AiAgentParser.parse(reply);
        assertFalse(parsed.hasActions());
        assertTrue(parsed.text().contains("安排如下"));
        assertFalse(parsed.text().contains("not valid json"));
    }
}
