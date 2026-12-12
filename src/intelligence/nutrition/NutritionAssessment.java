package intelligence.nutrition;

import intelligence.DataCompleteness;
import intelligence.JsonText;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * ALG-04 评估结果：决策 + 目标 + TDEE 候选 + 体重趋势 + 警告/来源 + 版本/充分度。
 *
 * <p>这是给 UI/周报消费的顶层输出：即使没有采用新目标，也保留本次判定的依据与阻断原因，
 * 便于用户理解“为什么没有更新”；绝不静默失败。</p>
 *
 * @param decision        决策
 * @param targets         营养目标；INSUFFICIENT/暂停且无当前目标时可为 null
 * @param tdeeEstimate    TDEE 候选估计（可能为不可用状态）
 * @param weightTrend     体重平滑/趋势（可能为不可用状态）
 * @param warnings        警告码（见 {@link NutritionFlags}）
 * @param evidenceRefs    证据来源（体重日期/饮食日期/窗口/当前目标）
 * @param algorithmVersion 算法版本
 * @param dataCompleteness 本次评估的数据充分度
 * @param summary         人类可读摘要（审计用，UI 以码本地化）
 * @param generatedAt     生成时间
 */
public record NutritionAssessment(NutritionDecision decision, NutritionTargets targets,
                                  TdeeEstimate tdeeEstimate, WeightTrend weightTrend,
                                  List<String> warnings, List<String> evidenceRefs,
                                  String algorithmVersion, DataCompleteness dataCompleteness,
                                  String summary, LocalDateTime generatedAt) {

    public NutritionAssessment {
        if (decision == null) {
            throw new IllegalArgumentException("营养决策不能为空");
        }
        if (decision.adoptsNewTargets() && targets == null) {
            throw new IllegalArgumentException("采用新目标的决策必须给出目标");
        }
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
        evidenceRefs = evidenceRefs == null ? List.of() : List.copyOf(evidenceRefs);
        algorithmVersion = algorithmVersion == null || algorithmVersion.isBlank()
                ? NutritionAlgorithmVersion.ALG_04 : algorithmVersion.trim();
        dataCompleteness = dataCompleteness == null ? DataCompleteness.INSUFFICIENT : dataCompleteness;
        summary = summary == null ? "" : summary.trim();
        generatedAt = generatedAt == null ? LocalDateTime.now() : generatedAt;
    }

    /** 是否给出了可展示的目标。 */
    public boolean hasTargets() {
        return targets != null;
    }

    /** 序列化为 JSON（字段顺序固定；缺失值输出 null，不写 0）。 */
    public String toJson() {
        return JsonText.object()
                .string("decision", decision.name())
                .field("targets", targets == null ? "null" : targets.toJson())
                .field("tdeeEstimate", tdeeEstimate == null ? "null" : tdeeEstimate.toJson())
                .field("weightTrend", weightTrend == null ? "null" : weightTrend.toJson())
                .strings("warnings", warnings)
                .strings("evidenceRefs", evidenceRefs)
                .string("algorithmVersion", algorithmVersion)
                .string("dataCompleteness", dataCompleteness.name())
                .string("summary", summary)
                .string("generatedAt", generatedAt.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME))
                .build();
    }
}
