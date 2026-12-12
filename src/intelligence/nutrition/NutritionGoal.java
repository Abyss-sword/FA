package intelligence.nutrition;

/**
 * 用户营养目标（只影响目标能量与蛋白质分配，不构成医学建议）。
 */
public enum NutritionGoal {
    /** 减脂（默认能量缺口 15%，受安全门槛与调整上限约束）。 */
    FAT_LOSS,
    /** 维持体重。 */
    MAINTENANCE,
    /** 增肌（默认能量盈余 8%）。 */
    MUSCLE_GAIN,
    /** 体态重组（默认能量缺口 5%）。 */
    RECOMPOSITION;

    /** 是否要求能量缺口（减脂/重组）；未成年人/孕期/医疗情境下不自动开缺口。 */
    public boolean requiresDeficit() {
        return this == FAT_LOSS || this == RECOMPOSITION;
    }

    /** 默认能量调整比例：负值=缺口，正值=盈余，0=维持。 */
    public double defaultEnergyRatio() {
        return switch (this) {
            case FAT_LOSS -> -NutritionAlgorithmVersion.FAT_LOSS_DEFICIT_RATIO;
            case MUSCLE_GAIN -> NutritionAlgorithmVersion.MUSCLE_GAIN_SURPLUS_RATIO;
            case RECOMPOSITION -> -NutritionAlgorithmVersion.RECOMPOSITION_DEFICIT_RATIO;
            case MAINTENANCE -> 0.0;
        };
    }
}
