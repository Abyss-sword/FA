package intelligence.nutrition;

import intelligence.DataCompleteness;
import intelligence.JsonText;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 结构化周报（ALG-05）：窗口/口径 + 实际与计划组数 + PR + 训练剂量 + 饮食完整度 + 体重趋势
 * + 建议与证据 + 历史决策汇总 + 版本/充分度。
 *
 * <p>诚实化约定：所有数字只来自 {@link #window} 内的数据（PR 比较基准是窗口之前的真实历史，
 * 且显式标为“历史最好值”）；不把全历史评分冒充本周评分，也不把未采纳建议归因为失败。</p>
 *
 * @param window               统计窗口与口径
 * @param sessionCount         窗口内已完成训练会话数
 * @param workingSetCount      窗口内已完成工作组数（不含热身/跳过）
 * @param volumeKg             窗口内工作组训练量（kg，重量×次数之和）；本周没有任何训练记录时为 null（不写 0 冒充未知）
 * @param plannedWorkingSetCount 窗口内计划工作组数；无计划时为 null
 * @param plannedCompletionRatio 实际/计划工作组比例；计划为 0 或 null 时为 null
 * @param extraWorkingSetCount 超出计划的额外工作组数
 * @param workingSetsByMuscle   按肌群统计的工作组数（未知归 UNKNOWN）
 * @param newPersonalRecordCount 本周新 PR 数
 * @param personalRecords      本周 PR 明细
 * @param diet                 饮食记录完整度汇总
 * @param weightTrend          体重平滑/趋势（截止窗口末日）
 * @param suggestions          本周建议（稳定码 + 证据）
 * @param previousDecisions    历史决策结果（按日期倒序）
 * @param decisionSummary      历史决策汇总（非归因）
 * @param generatedAt          生成时间
 * @param algorithmVersion     算法版本
 * @param dataCompleteness     本周数据充分度
 * @param warnings             警告码
 * @param evidenceRefs         证据来源
 * @param nonAttributionNote   非归因说明
 */
public record WeeklyReview(ReviewWindow window, int sessionCount, int workingSetCount, Double volumeKg,
                           Integer plannedWorkingSetCount, Double plannedCompletionRatio,
                           int extraWorkingSetCount, Map<String, Integer> workingSetsByMuscle,
                           int newPersonalRecordCount, List<PrEvent> personalRecords,
                           DietWeekSummary diet, WeightTrend weightTrend,
                           List<WeeklySuggestion> suggestions, List<DecisionRecord> previousDecisions,
                           DecisionSummary decisionSummary, LocalDateTime generatedAt,
                           String algorithmVersion, DataCompleteness dataCompleteness,
                           List<String> warnings, List<String> evidenceRefs, String nonAttributionNote) {

    public WeeklyReview {
        if (window == null) {
            throw new IllegalArgumentException("周报窗口不能为空");
        }
        if (volumeKg != null && (!Double.isFinite(volumeKg) || volumeKg < 0)) {
            throw new IllegalArgumentException("训练量必须是非负有限数或 null");
        }
        if (plannedWorkingSetCount != null && plannedWorkingSetCount < 0) {
            throw new IllegalArgumentException("计划工作组数不能为负数");
        }
        if (plannedCompletionRatio != null
                && (!Double.isFinite(plannedCompletionRatio) || plannedCompletionRatio < 0)) {
            throw new IllegalArgumentException("计划完成率必须是非负有限数或 null");
        }
        Map<String, Integer> muscleMap = new TreeMap<>();
        if (workingSetsByMuscle != null) {
            for (var entry : workingSetsByMuscle.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null) {
                    muscleMap.put(entry.getKey(), Math.max(0, entry.getValue()));
                }
            }
        }
        workingSetsByMuscle = java.util.Collections.unmodifiableMap(muscleMap);
        personalRecords = personalRecords == null ? List.of() : List.copyOf(personalRecords);
        suggestions = suggestions == null ? List.of() : List.copyOf(suggestions);
        previousDecisions = previousDecisions == null ? List.of() : List.copyOf(previousDecisions);
        decisionSummary = decisionSummary == null ? DecisionSummary.of(List.of()) : decisionSummary;
        generatedAt = generatedAt == null ? LocalDateTime.now() : generatedAt;
        algorithmVersion = algorithmVersion == null || algorithmVersion.isBlank()
                ? NutritionAlgorithmVersion.ALG_05 : algorithmVersion.trim();
        dataCompleteness = dataCompleteness == null ? DataCompleteness.INSUFFICIENT : dataCompleteness;
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
        evidenceRefs = evidenceRefs == null ? List.of() : List.copyOf(evidenceRefs);
        nonAttributionNote = nonAttributionNote == null || nonAttributionNote.isBlank()
                ? NutritionFlags.NON_ATTRIBUTION_NOTE : nonAttributionNote.trim();
    }

    /** 本周是否有任何训练记录。 */
    public boolean hasTraining() {
        return sessionCount > 0;
    }

    /** 序列化为 JSON（字段顺序固定；不可用值输出 null，不写 0）。 */
    public String toJson() {
        return JsonText.object()
                .field("window", window.toJson())
                .number("sessionCount", sessionCount)
                .number("workingSetCount", workingSetCount)
                .number("volumeKg", volumeKg)
                .field("plannedWorkingSetCount", numberOrNull(plannedWorkingSetCount))
                .number("plannedCompletionRatio", plannedCompletionRatio)
                .number("extraWorkingSetCount", extraWorkingSetCount)
                .field("workingSetsByMuscle", muscleJson())
                .number("newPersonalRecordCount", newPersonalRecordCount)
                .field("personalRecords", prsJson())
                .field("diet", diet == null ? "null" : diet.toJson())
                .field("weightTrend", weightTrend == null ? "null" : weightTrend.toJson())
                .field("suggestions", suggestionsJson())
                .field("previousDecisions", decisionsJson())
                .field("decisionSummary", decisionSummary.toJson())
                .string("generatedAt", generatedAt.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME))
                .string("algorithmVersion", algorithmVersion)
                .string("dataCompleteness", dataCompleteness.name())
                .strings("warnings", warnings)
                .strings("evidenceRefs", evidenceRefs)
                .string("nonAttributionNote", nonAttributionNote)
                .build();
    }

    private static String numberOrNull(Integer value) {
        return value == null ? "null" : value.toString();
    }

    private String muscleJson() {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (var entry : workingSetsByMuscle.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append(JsonText.quote(entry.getKey())).append(':').append(entry.getValue());
        }
        return sb.append('}').toString();
    }

    private String prsJson() {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < personalRecords.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(personalRecords.get(i).toJson());
        }
        return sb.append(']').toString();
    }

    private String suggestionsJson() {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < suggestions.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(suggestions.get(i).toJson());
        }
        return sb.append(']').toString();
    }

    private String decisionsJson() {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < previousDecisions.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(previousDecisions.get(i).toJson());
        }
        return sb.append(']').toString();
    }
}
