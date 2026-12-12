package intelligence;

import util.SimpleJson;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 进阶决策（ALG-02）：结论 + 建议重量（可空）+ 理由码 + 置信档次 + 证据引用 + 版本。
 *
 * <p>引擎只“提出”建议，不直接修改计划；真正写入交给后续 TR-01/提案闭环（用户确认后）。
 * 不自动减重、不伪造概率；证据不足返回 INSUFFICIENT 而不是给一个看似精确的数字。
 */
public record ProgressionDecision(Decision decision, Double suggestedLoadKg, List<String> reasonCodes,
                                  ConfidenceClass confidenceClass, List<String> evidenceRefs,
                                  String algorithmVersion) {

    /** 决策结论。 */
    public enum Decision {
        /** 建议加重一个器械步长（需用户确认）。 */
        PROPOSE_INCREASE,
        /** 维持当前重量，先把次数推进到区间上限。 */
        HOLD_AND_PROGRESS_REPS,
        /** 建议复查负荷/恢复，必要时减重（不自动减）。 */
        PROPOSE_REVIEW_OR_DECREASE,
        /** 数据不足，无法给结论。 */
        INSUFFICIENT,
        /** 疼痛/失败等信号，要求人工检查后再进阶。 */
        REVIEW_REQUIRED
    }

    public ProgressionDecision {
        if (decision == null) {
            throw new IllegalArgumentException("decision 不能为空");
        }
        suggestedLoadKg = suggestedLoadKg == null || !Double.isFinite(suggestedLoadKg)
                || suggestedLoadKg < 0 ? null : suggestedLoadKg;
        reasonCodes = reasonCodes == null ? List.of() : List.copyOf(reasonCodes);
        confidenceClass = confidenceClass == null ? ConfidenceClass.INSUFFICIENT : confidenceClass;
        evidenceRefs = evidenceRefs == null ? List.of() : List.copyOf(evidenceRefs);
        algorithmVersion = algorithmVersion == null || algorithmVersion.isBlank()
                ? AlgorithmVersion.ALG_02 : algorithmVersion.trim();
    }

    public static ProgressionDecision insufficient(List<String> reasons, List<String> evidenceRefs) {
        return new ProgressionDecision(Decision.INSUFFICIENT, null, reasons,
                ConfidenceClass.INSUFFICIENT, evidenceRefs, AlgorithmVersion.ALG_02);
    }

    public boolean isIncreaseProposal() {
        return decision == Decision.PROPOSE_INCREASE;
    }

    /** 是否需要用户/教练介入（加重确认、复查或数据补充）。 */
    public boolean requiresAttention() {
        return decision != Decision.HOLD_AND_PROGRESS_REPS;
    }

    /** 序列化为 JSON（供提案快照/审计使用）。 */
    public String toJson() {
        return JsonText.object()
                .string("decision", decision.name())
                .number("suggestedLoadKg", suggestedLoadKg)
                .strings("reasonCodes", reasonCodes)
                .string("confidenceClass", confidenceClass.name())
                .strings("evidenceRefs", evidenceRefs)
                .string("algorithmVersion", algorithmVersion)
                .build();
    }

    /** 从 JSON 还原。 */
    public static ProgressionDecision fromJson(String json) {
        Map<String, Object> map = SimpleJson.asObject(SimpleJson.parse(json));
        String rawDecision = SimpleJson.string(map, "decision");
        Decision decision;
        try {
            decision = Decision.valueOf(rawDecision);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("未知 decision: " + rawDecision);
        }
        Double suggested = readDouble(map.get("suggestedLoadKg"));
        List<String> reasons = readStrings(map.get("reasonCodes"));
        ConfidenceClass confidence;
        String rawConfidence = SimpleJson.string(map, "confidenceClass");
        try {
            confidence = rawConfidence == null || rawConfidence.isBlank()
                    ? ConfidenceClass.INSUFFICIENT : ConfidenceClass.valueOf(rawConfidence);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("未知 confidenceClass: " + rawConfidence);
        }
        return new ProgressionDecision(decision, suggested, reasons, confidence,
                readStrings(map.get("evidenceRefs")), SimpleJson.string(map, "algorithmVersion"));
    }

    private static Double readDouble(Object raw) {
        if (raw instanceof Number number) {
            double value = number.doubleValue();
            return Double.isFinite(value) ? value : null;
        }
        if (raw instanceof String text && !text.isBlank()) {
            try {
                return Double.parseDouble(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private static List<String> readStrings(Object raw) {
        List<String> result = new ArrayList<>();
        for (Object item : SimpleJson.asArray(raw)) {
            if (item != null) {
                result.add(String.valueOf(item));
            }
        }
        return result;
    }
}
