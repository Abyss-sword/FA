package intelligence.nutrition;

import java.time.LocalDate;

/**
 * 单次体重记录（含日期与数值）。
 *
 * <p>数值允许为 null，表示“该日明确没有称重”，用于表达缺失；
 * 任何计算都不得把缺失插成 0，也不得把 0 当作真实体重。</p>
 *
 * @param date    本地日期（不能为空）
 * @param weightKg 体重（kg），可空
 */
public record WeightSample(LocalDate date, Double weightKg) {

    public WeightSample {
        if (date == null) {
            throw new IllegalArgumentException("体重日期不能为空");
        }
    }

    /** 是否为可用于计算的合法样本（非空、有限、在合理范围内）。 */
    public boolean isValid() {
        return weightKg != null && Double.isFinite(weightKg)
                && weightKg >= NutritionAlgorithmVersion.MIN_WEIGHT_KG
                && weightKg <= NutritionAlgorithmVersion.MAX_WEIGHT_KG;
    }

    /** 便捷构造：同日记录。 */
    public static WeightSample of(LocalDate date, double weightKg) {
        return new WeightSample(date, weightKg);
    }
}
