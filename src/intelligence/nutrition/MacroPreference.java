package intelligence.nutrition;

/**
 * 用户宏量偏好：只影响蛋白质与脂肪的能量占比，不改变热量估计。
 */
public enum MacroPreference {
    /** 均衡。 */
    BALANCED(NutritionAlgorithmVersion.FAT_ENERGY_RATIO_BALANCED),
    /** 高蛋白。 */
    HIGH_PROTEIN(NutritionAlgorithmVersion.FAT_ENERGY_RATIO_HIGH_PROTEIN),
    /** 低碳（脂肪占比更高）。 */
    LOWER_CARB(NutritionAlgorithmVersion.FAT_ENERGY_RATIO_LOWER_CARB),
    /** 高碳（脂肪占比更低）。 */
    HIGHER_CARB(NutritionAlgorithmVersion.FAT_ENERGY_RATIO_HIGHER_CARB);

    private final double fatEnergyRatio;

    MacroPreference(double fatEnergyRatio) {
        this.fatEnergyRatio = fatEnergyRatio;
    }

    /** 脂肪能量占比。 */
    public double fatEnergyRatio() {
        return fatEnergyRatio;
    }

    /** 是否为高蛋白偏好。 */
    public boolean highProtein() {
        return this == HIGH_PROTEIN;
    }
}
