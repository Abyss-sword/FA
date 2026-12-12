package ui.agent;

import util.SimpleJson;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 把 Agent 工具结果信封解析成可展示的结构化摘要（指标/证据/充分度/肌群剂量）。 */
public final class ToolResultPresenter {

    /** 一个可展示指标。 */
    public record Metric(String key, Double value) {
    }

    /** 工具结果摘要。 */
    public record Summary(String tool, boolean ok, boolean needsConfirmation, String completeness,
                          String algorithmVersion, String asOf, int evidenceCount,
                          List<Metric> metrics, Map<String, Double> muscleSets) {
    }

    private ToolResultPresenter() {
    }

    /** 解析 ToolResult.toJson 信封；损坏/缺失字段按未知处理，不伪造。 */
    public static Summary parse(String toolName, String payloadJson) {
        String tool = toolName == null ? "" : toolName;
        boolean ok = false;
        boolean needsConfirmation = false;
        String completeness = "UNKNOWN";
        String algorithm = "UNKNOWN";
        String asOf = null;
        int evidenceCount = 0;
        List<Metric> metrics = new ArrayList<>();
        Map<String, Double> muscleSets = new LinkedHashMap<>();
        try {
            if (payloadJson == null || payloadJson.isBlank()) {
                return new Summary(tool, false, false, completeness, algorithm, null, 0,
                        List.of(), Map.of());
            }
            Map<String, Object> envelope = SimpleJson.asObject(SimpleJson.parse(payloadJson));
            tool = text(envelope, "tool", tool);
            ok = Boolean.TRUE.equals(envelope.get("ok"));
            needsConfirmation = Boolean.TRUE.equals(envelope.get("needsConfirmation"));
            Map<String, Object> payload = SimpleJson.asObject(envelope.get("payload"));
            completeness = text(payload, "dataCompleteness", completeness);
            algorithm = text(payload, "algorithmVersion", algorithm);
            asOf = text(payload, "asOf", null);
            evidenceCount = SimpleJson.asArray(payload.get("evidenceRefs")).size();
            Map<String, Object> data = SimpleJson.asObject(payload.get("data"));
            collectMetrics(tool, data, metrics);
            if ("muscle_volume".equals(tool)) {
                for (Object item : SimpleJson.asArray(data.get("groups"))) {
                    Map<String, Object> group = SimpleJson.asObject(item);
                    String muscle = text(group, "muscle", null);
                    Object sets = group.get("workingSets");
                    if (muscle != null && sets instanceof Number number) {
                        muscleSets.put(muscle, number.doubleValue());
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // 损坏/未知负载：返回基础摘要，不伪造指标
        }
        return new Summary(tool, ok, needsConfirmation, completeness, algorithm, asOf,
                evidenceCount, List.copyOf(metrics), Map.copyOf(muscleSets));
    }

    private static void collectMetrics(String tool, Map<String, Object> data, List<Metric> metrics) {
        List<String> keys = switch (tool) {
            case "today_summary" -> List.of("workingSets", "volumeKg", "latestWeightKg");
            case "analysis_query" -> List.of("windowSessionCount", "workingSets", "volumeKg",
                    "bestE1rmKg", "trendE1rmKgPerWeek");
            case "weekly_review" -> List.of("sessionCount", "workingSetCount", "volumeKg",
                    "plannedCompletionRatio", "newPersonalRecordCount");
            case "training_history" -> List.of("returned");
            case "muscle_volume" -> List.of("sessionCount");
            case "diet_summary" -> List.of("recordedDays", "completeDays", "estimateDays");
            case "body_metrics" -> List.of("count");
            case "schedule_query" -> List.of("count");
            case "nutrition_targets" -> List.of("caloriesKcal", "proteinG", "fatG", "carbsG");
            case "memory_search" -> List.of("count");
            case "profile_summary" -> List.of("daysPerWeek", "ageYears", "heightCm");
            default -> List.of();
        };
        for (String key : keys) {
            Object value = data.get(key);
            if (value instanceof Number number) {
                metrics.add(new Metric(key, number.doubleValue()));
            }
        }
        if ("nutrition_targets".equals(tool)) {
            Map<String, Object> targets = SimpleJson.asObject(data.get("targets"));
            for (String key : List.of("caloriesKcal", "proteinG", "fatG", "carbsG")) {
                Object value = targets.get(key);
                if (value instanceof Number number && metrics.stream()
                        .noneMatch(metric -> metric.key().equals(key))) {
                    metrics.add(new Metric(key, number.doubleValue()));
                }
            }
        }
    }

    private static String text(Map<String, Object> map, String key, String fallback) {
        Object value = map == null ? null : map.get(key);
        return value instanceof String text && !text.isBlank() ? text : fallback;
    }
}