package agent;

import intelligence.JsonText;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** OpenAI 兼容 Function Calling 的工具 JSON Schema（schema 只辅助模型，不替代服务端校验）。 */
public final class ToolSchemas {

    private ToolSchemas() {
    }

    /** 完整 tools 数组（OpenAI tools 参数）。 */
    public static String toolsJson() {
        return toolsJson(null);
    }

    /** 按问题语义裁剪普通查询的工具 schema，减少输入 token；复杂/未知查询保留全部。 */
    public static String toolsJsonFor(agent.understanding.QueryUnderstanding q) {
        if (q == null || q.queryType() == agent.understanding.QueryType.UNKNOWN
                || q.intents().size() >= 4) {
            return toolsJson(null);
        }
        java.util.LinkedHashSet<String> names = new java.util.LinkedHashSet<>(List.of(
                AgentPolicy.TOOL_TODAY_SUMMARY, AgentPolicy.TOOL_TRAINING_HISTORY,
                AgentPolicy.TOOL_ANALYSIS_QUERY, AgentPolicy.TOOL_SCHEDULE_QUERY,
                AgentPolicy.TOOL_PROFILE_SUMMARY, AgentPolicy.TOOL_PROPOSE_SCHEDULE_WEIGHT));
        if (q.has(agent.understanding.Intent.WEEKLY_REVIEW)
                || q.has(agent.understanding.Intent.TODAY_SUMMARY)) {
            names.add(AgentPolicy.TOOL_WEEKLY_REVIEW);
            names.add(AgentPolicy.TOOL_MUSCLE_VOLUME);
        }
        if (q.has(agent.understanding.Intent.DIET)) {
            names.add(AgentPolicy.TOOL_DIET_SUMMARY);
            names.add(AgentPolicy.TOOL_NUTRITION_TARGETS);
        }
        if (q.has(agent.understanding.Intent.BODY)) names.add(AgentPolicy.TOOL_BODY_METRICS);
        if (q.has(agent.understanding.Intent.MEMORY)) names.add(AgentPolicy.TOOL_MEMORY_SEARCH);
        if (q.has(agent.understanding.Intent.SKILL)) names.add(AgentPolicy.TOOL_RUN_SKILL);
        return toolsJson(names);
    }

    private static String toolsJson(Set<String> only) {
        List<String> items = new ArrayList<>();
        for (ToolRegistry.ToolSpec spec : ToolRegistry.SPECS) {
            if (only != null && !only.contains(spec.name())) {
                continue;
            }
            String function = JsonText.object()
                    .string("name", spec.name())
                    .string("description", spec.description())
                    .field("parameters", schemaFor(spec.name()))
                    .build();
            items.add(JsonText.object()
                    .string("type", "function")
                    .field("function", function)
                    .build());
        }
        return AgentJson.array(items);
    }

    static String schemaFor(String tool) {
        return switch (tool) {
            case AgentPolicy.TOOL_TODAY_SUMMARY, AgentPolicy.TOOL_PROFILE_SUMMARY -> """
                    {"type":"object","properties":{},"additionalProperties":false}
                    """.trim();
            case AgentPolicy.TOOL_ANALYSIS_QUERY -> """
                    {"type":"object","properties":{
                      "exerciseName":{"type":"string","description":"动作名，必须来自当前训练计划"},
                      "windowDays":{"type":"integer","minimum":7,"maximum":365,"description":"回看天数，默认 28"},
                      "metric":{"type":"string","enum":["E1RM","REPS_AT_LOAD","WORK_SETS"],"description":"指标（可空）"},
                      "planName":{"type":"string","description":"计划名（可空）"}},
                     "required":["exerciseName"],"additionalProperties":false}
                    """.trim();
            case AgentPolicy.TOOL_WEEKLY_REVIEW -> """
                    {"type":"object","properties":{
                      "referenceDate":{"type":"string","description":"参考日期 YYYY-MM-DD（可空）"},
                      "basis":{"type":"string","enum":["NATURAL_WEEK","ROLLING_7D"]},
                      "planName":{"type":"string","description":"计划名（可空）"}},
                     "additionalProperties":false}
                    """.trim();
            case AgentPolicy.TOOL_NUTRITION_TARGETS -> """
                    {"type":"object","properties":{
                      "asOfDate":{"type":"string","description":"参考日期 YYYY-MM-DD（可空）"}},
                     "additionalProperties":false}
                    """.trim();
            case AgentPolicy.TOOL_TRAINING_HISTORY -> """
                    {"type":"object","properties":{
                      "from":{"type":"string","description":"起始日期 YYYY-MM-DD；事件查询用授权允许的最早日期"},
                      "to":{"type":"string","description":"结束日期 YYYY-MM-DD"},
                      "limit":{"type":"integer","minimum":1,"maximum":50,"description":"最多返回条数"},
                      "planName":{"type":"string","description":"计划名（可空）"}},
                     "additionalProperties":false}
                    """.trim();
            case AgentPolicy.TOOL_MUSCLE_VOLUME -> """
                    {"type":"object","properties":{
                      "asOfDate":{"type":"string","description":"参考日期 YYYY-MM-DD（可空）"},
                      "windowDays":{"type":"integer","minimum":7,"maximum":365,"description":"窗口天数"},
                      "planName":{"type":"string","description":"计划名（可空）"}},
                     "additionalProperties":false}
                    """.trim();
            case AgentPolicy.TOOL_DIET_SUMMARY -> """
                    {"type":"object","properties":{
                      "from":{"type":"string","description":"起始日期 YYYY-MM-DD"},
                      "to":{"type":"string","description":"结束日期 YYYY-MM-DD"}},
                     "additionalProperties":false}
                    """.trim();
            case AgentPolicy.TOOL_BODY_METRICS -> """
                    {"type":"object","properties":{
                      "from":{"type":"string","description":"起始日期 YYYY-MM-DD"},
                      "to":{"type":"string","description":"结束日期 YYYY-MM-DD"}},
                     "additionalProperties":false}
                    """.trim();
            case AgentPolicy.TOOL_SCHEDULE_QUERY -> """
                    {"type":"object","properties":{
                      "from":{"type":"string","description":"起始日期 YYYY-MM-DD"},
                      "to":{"type":"string","description":"结束日期 YYYY-MM-DD"},
                      "planName":{"type":"string","description":"计划名（可空）"}},
                     "additionalProperties":false}
                    """.trim();
            case AgentPolicy.TOOL_MEMORY_SEARCH -> """
                    {"type":"object","properties":{
                      "query":{"type":"string","description":"检索词（可空表示全部）"},
                      "category":{"type":"string","enum":["PROFILE","GOAL","PREFERENCE","EPISODIC","SEMANTIC","PROCEDURAL","DECISION"],"description":"记忆类别（可空表示全部）"},
                      "limit":{"type":"integer","minimum":1,"maximum":20,"description":"最多返回条数"}},
                     "additionalProperties":false}
                    """.trim();
            case AgentPolicy.TOOL_RUN_SKILL -> """
                    {"type":"object","properties":{
                      "skillId":{"type":"string","enum":["training_planning","progressive_overload","nutrition_analysis","cycle_review"]},
                      "payload":{"type":"object","additionalProperties":true}},
                     "required":["skillId"],"additionalProperties":false}
                    """.trim();
            case AgentPolicy.TOOL_PROPOSE_SCHEDULE_WEIGHT -> """
                    {"type":"object","properties":{
                      "workoutUuid":{"type":"string","description":"未来日程 uuid"},
                      "exerciseName":{"type":"string","description":"日程中的动作名"},
                      "fromWeightKg":{"type":"number","description":"日程当前重量 kg，必须等于实际值"},
                      "toWeightKg":{"type":"number","description":"目标重量 kg"},
                      "expectedRevision":{"type":"integer","minimum":0,"description":"日程 revision"},
                      "recommendationId":{"type":"string","description":"关联建议 id（可空）"}},
                     "required":["workoutUuid","exerciseName","fromWeightKg","toWeightKg","expectedRevision"],
                     "additionalProperties":false}
                    """.trim();
            default -> """
                    {"type":"object","properties":{},"additionalProperties":false}
                    """.trim();
        };
    }
}
