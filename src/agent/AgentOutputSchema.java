package agent;

import util.SimpleJson;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 工具输出 Schema：按工具校验必需字段、允许字段、数组上限、证据引用与日期窗口。 */
public final class AgentOutputSchema {

    private record Spec(Set<String> requiredDataKeys, Set<String> allowedDataKeys,
                       Map<String, Integer> arrayLimits, boolean requireEvidence,
                       Set<String> dateFields) {
    }

    private static final Map<String, Spec> SPECS = new LinkedHashMap<>();

    static {
        register(AgentPolicy.TOOL_TODAY_SUMMARY,
                Set.of("date", "planName", "plannedWorkouts", "completedSession", "diet",
                        "latestWeightKg", "latestWeightDate"),
                Set.of("date", "planName", "plannedWorkouts", "completedSession", "sessions",
                        "diet", "latestWeightKg", "latestWeightDate"),
                Map.of("plannedWorkouts", 20, "sessions", 20), false, Set.of("date"));
        register(AgentPolicy.TOOL_ANALYSIS_QUERY,
                Set.of("available"),
                Set.of("available", "reason", "exerciseName", "windowDays", "window",
                        "comparableSessionCount", "windowSessionCount", "workingSets", "volumeKg",
                        "bestE1rmKg", "baselineWeightKg", "trendE1rmKgPerWeek", "qualityFlags",
                        "recentSessions", "note"),
                Map.of("recentSessions", 50), true, Set.of("exerciseName", "window"));
        register(AgentPolicy.TOOL_WEEKLY_REVIEW,
                Set.of("window", "sessionCount", "workingSetCount", "dataCompleteness",
                        "algorithmVersion", "warnings"),
                Set.of("window", "sessionCount", "workingSetCount", "volumeKg",
                        "plannedWorkingSetCount", "plannedCompletionRatio", "extraWorkingSetCount",
                        "workingSetsByMuscle", "newPersonalRecordCount", "personalRecords", "diet",
                        "weightTrend", "suggestions", "previousDecisions", "decisionSummary",
                        "generatedAt", "algorithmVersion", "dataCompleteness", "warnings",
                        "evidenceRefs", "nonAttributionNote"),
                Map.of("personalRecords", 20, "suggestions", 20, "previousDecisions", 20,
                        "warnings", 20, "evidenceRefs", 20), true, Set.of("window"));
        register(AgentPolicy.TOOL_NUTRITION_TARGETS,
                Set.of("decision", "targets", "dataCompleteness", "summary", "algorithmVersion"),
                Set.of("decision", "targets", "tdeeEstimate", "weightTrend", "warnings",
                        "evidenceRefs", "algorithmVersion", "dataCompleteness", "summary", "generatedAt"),
                Map.of("warnings", 20, "evidenceRefs", 20), true, Set.of());
        register(AgentPolicy.TOOL_TRAINING_HISTORY,
                Set.of("available"),
                Set.of("available", "reason", "window", "returned", "sessions", "note"),
                Map.of("sessions", 50), true, Set.of("window"));
        register(AgentPolicy.TOOL_MUSCLE_VOLUME,
                Set.of("available"),
                Set.of("available", "reason", "window", "sessionCount", "groups", "note"),
                Map.of("groups", 30), true, Set.of("window"));
        register(AgentPolicy.TOOL_DIET_SUMMARY,
                Set.of("available"),
                Set.of("available", "window", "recordedDays", "completeDays", "partialDays",
                        "estimateDays", "days", "note"),
                Map.of("days", 31), true, Set.of("window"));
        register(AgentPolicy.TOOL_BODY_METRICS,
                Set.of("available"),
                Set.of("available", "window", "count", "measurements", "note"),
                Map.of("measurements", 100), true, Set.of("window"));
        register(AgentPolicy.TOOL_SCHEDULE_QUERY,
                Set.of("available", "planName", "window", "count", "workouts"),
                Set.of("available", "planName", "window", "count", "workouts"),
                Map.of("workouts", 60), true, Set.of("window"));
        register(AgentPolicy.TOOL_MEMORY_SEARCH,
                Set.of("available", "count", "memories"),
                Set.of("available", "count", "memories", "conflictKeys", "note"),
                Map.of("memories", 20), true, Set.of());
        register(AgentPolicy.TOOL_PROFILE_SUMMARY,
                Set.of("available"),
                Set.of("available", "goal", "experience", "trainingGoal", "daysPerWeek",
                        "activityLevel", "macroPreference", "safetySensitive", "ageYears",
                        "heightCm", "note"),
                Map.of(), false, Set.of());
        register(AgentPolicy.TOOL_RUN_SKILL,
                Set.of("skillId", "version", "result"),
                Set.of("skillId", "version", "result", "evidenceRefs", "algorithmVersion",
                        "dataCompleteness"),
                Map.of("evidenceRefs", 20), false, Set.of());
        register(AgentPolicy.TOOL_PROPOSE_SCHEDULE_WEIGHT, null, null, Map.of(), false, Set.of());
    }
    private AgentOutputSchema() {
    }

    private static void register(String tool, Set<String> requiredDataKeys,
                                 Set<String> allowedDataKeys,
                                 Map<String, Integer> arrayLimits, boolean requireEvidence,
                                 Set<String> dateFields) {
        SPECS.put(tool, new Spec(requiredDataKeys, allowedDataKeys, arrayLimits, requireEvidence, dateFields));
    }

    /** 返回 null 表示通过，否则为可外发的中文拒绝原因。 */
    public static String validate(String toolName, AgentDataGrant grant, Map<String, Object> payload) {
        if (toolName == null || payload == null) return "工具输出为空";
        if (!Boolean.TRUE.equals(payload.get("ok"))) return null;
        Object rawTool = payload.get("tool");
        if (rawTool instanceof String actual && !toolName.equals(actual)) {
            return "工具输出名称与请求不一致：" + actual;
        }
        String asOf = SimpleJson.string(payload, "asOf");
        if (asOf != null && !asOf.isBlank() && !within(grant, asOf)) {
            return "工具结果日期 " + asOf + " 超出授权窗口";
        }
        Object refsValue = payload.get("evidenceRefs");
        if (!(refsValue instanceof List<?> refs)) {
            return "工具输出缺少 evidenceRefs 数组";
        }
        Spec spec = SPECS.get(toolName);
        if (refs.size() > Math.min(20, grant.maxRecords())) {
            return "证据引用数超过上限";
        }
        for (Object ref : refs) {
            if (!(ref instanceof String text) || !text.matches("[a-z][a-z0-9_-]*:.{1,160}")) {
                return "证据引用格式非法";
            }
        }
        Object dataValue = payload.get("data");
        if (!(dataValue instanceof Map<?, ?> rawData)) {
            return "工具输出 data 必须是对象";
        }
        Map<String, Object> data = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : rawData.entrySet()) {
            data.put(String.valueOf(entry.getKey()), entry.getValue());
        }
        String completeness = SimpleJson.string(payload, "dataCompleteness");
        boolean insufficient = "INSUFFICIENT".equalsIgnoreCase(completeness);
        if (spec != null && spec.requireEvidence() && refs.isEmpty() && !insufficient
                && hasRecords(data)) {
            return "工具输出声称有数据但没有证据引用";
        }
        if (spec != null && spec.requiredDataKeys() != null && !data.keySet().containsAll(spec.requiredDataKeys())) {
            return "工具输出缺少 Schema 必需字段";
        }
        if (spec != null && spec.allowedDataKeys() != null
                && !spec.allowedDataKeys().containsAll(data.keySet())) {
            return "工具输出包含 Schema 未声明字段";
        }
        if (spec != null) {
            for (Map.Entry<String, Integer> limit : spec.arrayLimits().entrySet()) {
                Object value = data.get(limit.getKey());
                if (value instanceof List<?> list
                        && list.size() > Math.min(limit.getValue(), grant.maxRecords())) {
                    return "工具输出数组 " + limit.getKey() + " 超过上限";
                }
            }
            for (String field : spec.dateFields()) {
                Object value = data.get(field);
                if (value instanceof String text && !within(grant, text)) {
                    return "工具结果日期 " + text + " 超出授权窗口";
                }
                if (value instanceof Map<?, ?> window) {
                    for (String key : List.of("from", "to")) {
                        Object windowValue = window.get(key);
                        if (windowValue instanceof String text && !within(grant, text)) {
                            return "工具结果日期 " + text + " 超出授权窗口";
                        }
                    }
                }
            }
        }
        // 日期窗口校验只扫描已知根级日期字段，不依赖任意深度 JSON 猜测。
        for (Map.Entry<String, Object> entry : data.entrySet()) {
            if (entry.getValue() instanceof String text && isDateKey(entry.getKey())
                    && looksLikeDate(text) && !within(grant, text)) {
                return "工具结果日期 " + text + " 超出授权窗口";
            }
        }
        return null;
    }

    private static boolean hasRecords(Map<String, Object> data) {
        for (String key : List.of("sessions", "measurements", "days", "groups", "memories",
                "recentSessions", "workouts", "qualityFlags")) {
            Object value = data.get(key);
            if (value instanceof List<?> list && !list.isEmpty()) return true;
        }
        for (String key : List.of("count", "returned", "recordedDays", "sessionCount",
                "windowSessionCount", "workingSets")) {
            Object value = data.get(key);
            if (value instanceof Number number && number.doubleValue() > 0) return true;
        }
        return false;
    }

    private static boolean isDateKey(String key) {
        return "date".equals(key) || "asOf".equals(key) || "asOfDate".equals(key)
                || "from".equals(key) || "to".equals(key) || "referenceDate".equals(key);
    }

    private static boolean looksLikeDate(String text) {
        return text.matches("\\d{4}-\\d{2}-\\d{2}.*");
    }

    private static boolean within(AgentDataGrant grant, String text) {
        if (grant == null) return true;
        try {
            LocalDate date = LocalDate.parse(text.length() >= 10 ? text.substring(0, 10) : text);
            return !date.isBefore(grant.from()) && !date.isAfter(grant.to());
        } catch (RuntimeException ignored) {
            return true;
        }
    }
}
