package intelligence.nutrition;

import intelligence.DataCompleteness;
import intelligence.JsonText;

import java.util.ArrayList;
import java.util.List;

/**
 * 营养目标输出（ALG-04）：目标热量/宏量 + 是否初始估计 + 不确定性 + 数据充分度 + 版本 + 来源 + 警告 + 依据。
 *
 * <p>诚实化约定：这是“当前建议目标”，不是医学处方；初始估计与不确定区间必须随目标一起展示。</p>
 *
 * @param caloriesKcal       目标热量（kcal/天）
 * @param proteinG           蛋白质（g/天）
 * @param fatG               脂肪（g/天）
 * @param carbsG             碳水（g/天）
 * @param initialEstimate    是否为初始估计（非趋势校准，可手改）
 * @param uncertaintyLowKcal  不确定区间下限（kcal/天），可空
 * @param uncertaintyHighKcal 不确定区间上限（kcal/天），可空
 * @param uncertaintyNote     不确定来源说明，可空
 * @param macroEnergyCheck    宏量与热量一致性检查
 * @param dataCompleteness    数据充分度
 * @param algorithmVersion    算法版本
 * @param sourceIds           来源（体重/饮食/窗口）
 * @param warnings            警告码（见 {@link NutritionFlags}）
 * @param basedOn             依据说明（人类可读，供审计）
 */
public record NutritionTargets(double caloriesKcal, double proteinG, double fatG, double carbsG,
                               boolean initialEstimate, Double uncertaintyLowKcal, Double uncertaintyHighKcal,
                               String uncertaintyNote, MacroEnergyCheck macroEnergyCheck,
                               DataCompleteness dataCompleteness, String algorithmVersion,
                               List<String> sourceIds, List<String> warnings, String basedOn) {

    public NutritionTargets {
        requireNonNegative(caloriesKcal, "目标热量");
        requireNonNegative(proteinG, "蛋白质");
        requireNonNegative(fatG, "脂肪");
        requireNonNegative(carbsG, "碳水");
        if (uncertaintyLowKcal != null && (!Double.isFinite(uncertaintyLowKcal) || uncertaintyLowKcal < 0)) {
            throw new IllegalArgumentException("不确定性下限必须是非负有限数或 null");
        }
        if (uncertaintyHighKcal != null && (!Double.isFinite(uncertaintyHighKcal) || uncertaintyHighKcal < 0)) {
            throw new IllegalArgumentException("不确定性上限必须是非负有限数或 null");
        }
        if (uncertaintyLowKcal != null && uncertaintyHighKcal != null
                && uncertaintyLowKcal > uncertaintyHighKcal) {
            throw new IllegalArgumentException("不确定性下限不能大于上限");
        }
        if (macroEnergyCheck == null) {
            throw new IllegalArgumentException("宏量一致性检查不能为空");
        }
        dataCompleteness = dataCompleteness == null ? DataCompleteness.INSUFFICIENT : dataCompleteness;
        algorithmVersion = algorithmVersion == null || algorithmVersion.isBlank()
                ? NutritionAlgorithmVersion.ALG_04 : algorithmVersion.trim();
        sourceIds = sourceIds == null ? List.of() : List.copyOf(sourceIds);
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
        basedOn = basedOn == null ? "" : basedOn.trim();
    }

    /** 是否带不确定区间。 */
    public boolean hasUncertainty() {
        return uncertaintyLowKcal != null && uncertaintyHighKcal != null;
    }

    /** 复制并追加警告码（去重，保持出现顺序）。 */
    public NutritionTargets withWarnings(List<String> extraWarnings) {
        if (extraWarnings == null || extraWarnings.isEmpty()) {
            return this;
        }
        List<String> merged = new ArrayList<>(warnings);
        for (String warning : extraWarnings) {
            if (warning != null && !warning.isBlank() && !merged.contains(warning)) {
                merged.add(warning);
            }
        }
        return new NutritionTargets(caloriesKcal, proteinG, fatG, carbsG, initialEstimate,
                uncertaintyLowKcal, uncertaintyHighKcal, uncertaintyNote, macroEnergyCheck,
                dataCompleteness, algorithmVersion, sourceIds, merged, basedOn);
    }

    /** 序列化为 JSON（字段顺序固定；不可用值输出 null，不写 0）。 */
    public String toJson() {
        return JsonText.object()
                .number("caloriesKcal", caloriesKcal)
                .number("proteinG", proteinG)
                .number("fatG", fatG)
                .number("carbsG", carbsG)
                .bool("initialEstimate", initialEstimate)
                .number("uncertaintyLowKcal", uncertaintyLowKcal)
                .number("uncertaintyHighKcal", uncertaintyHighKcal)
                .string("uncertaintyNote", uncertaintyNote)
                .field("macroEnergyCheck", macroEnergyCheck.toJson())
                .string("dataCompleteness", dataCompleteness.name())
                .string("algorithmVersion", algorithmVersion)
                .strings("sourceIds", sourceIds)
                .strings("warnings", warnings)
                .string("basedOn", basedOn)
                .build();
    }

    private static void requireNonNegative(double value, String label) {
        if (!Double.isFinite(value) || value < 0) {
            throw new IllegalArgumentException(label + "必须是非负有限数");
        }
    }
}
