package agent;

import intelligence.JsonText;
import util.SimpleJson;

import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 运行级数据授权：明确本次运行可调用的工具类别、日期窗口、记录数、记忆与附件权限。
 *
 * <p>初始上下文授权只映射到对应工具；不会因为 ContextScope.all 自动开放记忆或附件。
 * 调度提案工具只创建待用户确认项、不直接写业务数据，可在分析范围内使用；
 * 运行时（离线/在线/Pi）的所有工具调用都必须经 AgentGateway 校验。</p>
 */
public record AgentDataGrant(Set<String> allowedTools, LocalDate from, LocalDate to,
                             int maxRecords, boolean allowMemory, boolean allowAttachments) {

    public static final int DEFAULT_MAX_RECORDS = 100;
    public static final int DEFAULT_WINDOW_DAYS = 180;

    public AgentDataGrant {
        allowedTools = allowedTools == null ? Set.of() : Set.copyOf(allowedTools);
        from = from == null ? LocalDate.now().minusDays(DEFAULT_WINDOW_DAYS) : from;
        to = to == null ? LocalDate.now() : to;
        if (from.isAfter(to)) {
            throw new IllegalArgumentException("授权起始日不能晚于截止日");
        }
        maxRecords = Math.max(1, Math.min(maxRecords, 1000));
    }

    /** 根据外发上下文范围映射只读工具；记忆/附件/写入提案默认不授权。 */
    public static AgentDataGrant forContextScope(AgentRequest.ContextScope scope,
                                                 String profileId) {
        AgentRequest.ContextScope effective = scope == null ? AgentRequest.ContextScope.all() : scope;
        Set<String> tools = new LinkedHashSet<>();
        if (effective.todaySummary()) {
            tools.add(AgentPolicy.TOOL_TODAY_SUMMARY);
        }
        if (effective.analysisQuery()) {
            tools.add(AgentPolicy.TOOL_ANALYSIS_QUERY);
            tools.add(AgentPolicy.TOOL_TRAINING_HISTORY);
            tools.add(AgentPolicy.TOOL_MUSCLE_VOLUME);
            tools.add(AgentPolicy.TOOL_SCHEDULE_QUERY);
            tools.add(AgentPolicy.TOOL_PROPOSE_SCHEDULE_WEIGHT);
        }
        if (effective.weeklyReview()) {
            tools.add(AgentPolicy.TOOL_WEEKLY_REVIEW);
            tools.add(AgentPolicy.TOOL_BODY_METRICS);
            tools.add(AgentPolicy.TOOL_DIET_SUMMARY);
        }
        if (effective.nutritionTargets()) {
            tools.add(AgentPolicy.TOOL_NUTRITION_TARGETS);
            tools.add(AgentPolicy.TOOL_PROFILE_SUMMARY);
        }
        LocalDate today = LocalDate.now();
        LocalDate to = today.plusDays(30);
        return new AgentDataGrant(tools, to.minusDays(DEFAULT_WINDOW_DAYS), to,
                DEFAULT_MAX_RECORDS, false, false);
    }

    public AgentDataGrant withAttachments(boolean allowed) {
        return new AgentDataGrant(allowedTools, from, to, maxRecords, allowMemory, allowed);
    }

    public AgentDataGrant withMemory(boolean allowed) {
        return new AgentDataGrant(allowedTools, from, to, maxRecords, allowed, allowAttachments);
    }

    /** 显式授权（UI/测试/未来设置页），必须由用户主动构造。 */
    public static AgentDataGrant explicit(Set<String> tools, LocalDate from, LocalDate to,
                                          int maxRecords, boolean memory, boolean attachments) {
        return new AgentDataGrant(tools, from, to, maxRecords, memory, attachments);
    }

    public boolean allowsTool(String toolName) {
        return toolName != null && allowedTools.contains(toolName);
    }

    public int windowDays() {
        return (int) java.time.temporal.ChronoUnit.DAYS.between(from, to) + 1;
    }

    /** 校验一次工具调用；返回 null 表示允许，否则返回拒绝原因。 */
    public String validate(String toolName, String argsJson) {
        if (!allowsTool(toolName)) {
            return "工具未在本次运行授权中：" + toolName;
        }
        if (AgentPolicy.TOOL_MEMORY_SEARCH.equals(toolName) && !allowMemory) {
            return "本次运行未授权长期记忆检索";
        }
        if (argsJson == null || argsJson.isBlank()) {
            return null;
        }
        Map<String, Object> args;
        try {
            args = SimpleJson.asObject(SimpleJson.parse(argsJson));
        } catch (RuntimeException invalid) {
            return "工具参数不是合法 JSON 对象";
        }
        for (String key : List.of("date", "from", "asOfDate")) {
            String value = SimpleJson.string(args, key);
            if (value != null && !value.isBlank()) {
                try {
                    LocalDate requested = LocalDate.parse(value.trim());
                    if (requested.isBefore(from) || requested.isAfter(to)) {
                        return "日期超出本次运行授权窗口：" + requested;
                    }
                } catch (RuntimeException invalid) {
                    return "日期格式非法：" + value;
                }
            }
        }
        String toText = SimpleJson.string(args, "to");
        if (toText != null && !toText.isBlank()) {
            try {
                LocalDate requestedTo = LocalDate.parse(toText.trim());
                if (requestedTo.isAfter(to)) {
                    return "结束日期超出本次运行授权窗口：" + requestedTo;
                }
            } catch (RuntimeException invalid) {
                return "结束日期格式非法：" + toText;
            }
        }
        double limit = SimpleJson.number(args, "limit", 0);
        if (limit > maxRecords) {
            return "记录数超过本次运行授权上限 " + maxRecords;
        }
        double windowDays = SimpleJson.number(args, "windowDays", 0);
        if (windowDays > windowDays()) {
            return "查询窗口超过本次运行授权窗口 " + windowDays() + " 天";
        }
        return null;
    }

    /** 按工具输出 Schema 校验结果；返回 null 表示允许。 */
    public String validateResult(String toolName, String payloadJson) {
        if (payloadJson == null || payloadJson.isBlank()) return null;
        try {
            Map<String, Object> payload = SimpleJson.asObject(SimpleJson.parse(payloadJson));
            return AgentOutputSchema.validate(toolName, this, payload);
        } catch (RuntimeException invalid) {
            return "工具结果无法解析，拒绝外发";
        }
    }
    /** 审计摘要（不包含记录内容）。 */
    public String auditJson() {
        return JsonText.object()
                .number("toolCount", allowedTools.size())
                .string("from", from.toString())
                .string("to", to.toString())
                .number("maxRecords", maxRecords)
                .bool("memory", allowMemory)
                .bool("attachments", allowAttachments)
                .build();
    }
}
