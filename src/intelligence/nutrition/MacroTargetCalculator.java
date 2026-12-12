package intelligence.nutrition;

import java.util.Locale;

/**
 * 宏量目标分配（ALG-04）：把目标热量拆成蛋白质/脂肪/碳水，并检查与热量一致。
 *
 * <p>规则是透明的工程启发式：</p>
 * <ul>
 *   <li>蛋白质优先按体重（g/kg）分配，体重未知时按能量占比；</li>
 *   <li>脂肪按用户偏好取能量占比；</li>
 *   <li>碳水取剩余热量；若为负则先压缩脂肪再压到 0，不产生负碳水。</li>
 * </ul>
 * 未成年人/孕期/医疗情境的减脂限制由调用方（DynamicNutritionService）在政策层处理。
 */
public final class MacroTargetCalculator {

    private MacroTargetCalculator() {
    }

    /** 宏量拆分结果（g）。 */
    public record MacroSplit(double proteinG, double fatG, double carbsG) {
        public MacroSplit {
            if (!Double.isFinite(proteinG) || proteinG < 0
                    || !Double.isFinite(fatG) || fatG < 0
                    || !Double.isFinite(carbsG) || carbsG < 0) {
                throw new IllegalArgumentException("宏量必须是非负有限数");
            }
        }

        /** 宏量折算热量（kcal）。 */
        public double macroCaloriesKcal() {
            return proteinG * NutritionAlgorithmVersion.KCAL_PER_G_PROTEIN
                    + fatG * NutritionAlgorithmVersion.KCAL_PER_G_FAT
                    + carbsG * NutritionAlgorithmVersion.KCAL_PER_G_CARB;
        }
    }

    /**
     * 拆分目标热量。
     *
     * @param caloriesKcal  目标热量（kcal/天）
     * @param bodyWeightKg  体重（kg），可空；空时按能量占比分配蛋白质
     * @param goal          目标，null 按 MAINTENANCE
     * @param preference    偏好，null 按 BALANCED
     * @return 取整到 1 g 的宏量拆分
     */
    public static MacroSplit derive(double caloriesKcal, Double bodyWeightKg, NutritionGoal goal,
                                    MacroPreference preference) {
        if (!Double.isFinite(caloriesKcal) || caloriesKcal <= 0) {
            throw new IllegalArgumentException("目标热量必须是正的有限数");
        }
        NutritionGoal effectiveGoal = goal == null ? NutritionGoal.MAINTENANCE : goal;
        MacroPreference effectivePreference = preference == null ? MacroPreference.BALANCED : preference;
        double proteinG;
        if (bodyWeightKg != null && Double.isFinite(bodyWeightKg) && bodyWeightKg > 0) {
            double perKg = switch (effectiveGoal) {
                case FAT_LOSS -> NutritionAlgorithmVersion.PROTEIN_G_PER_KG_FAT_LOSS;
                case RECOMPOSITION -> NutritionAlgorithmVersion.PROTEIN_G_PER_KG_RECOMPOSITION;
                case MUSCLE_GAIN -> NutritionAlgorithmVersion.PROTEIN_G_PER_KG_MUSCLE_GAIN;
                case MAINTENANCE -> NutritionAlgorithmVersion.PROTEIN_G_PER_KG_MAINTENANCE;
            };
            if (effectivePreference.highProtein()) {
                perKg += NutritionAlgorithmVersion.HIGH_PROTEIN_BONUS_G_PER_KG;
            }
            perKg = Math.min(perKg, NutritionAlgorithmVersion.MAX_PROTEIN_G_PER_KG);
            proteinG = bodyWeightKg * perKg;
            double minProteinCalories = caloriesKcal * NutritionAlgorithmVersion.MIN_PROTEIN_ENERGY_RATIO;
            double maxProteinCalories = caloriesKcal * NutritionAlgorithmVersion.MAX_PROTEIN_ENERGY_RATIO;
            proteinG = Math.max(minProteinCalories / NutritionAlgorithmVersion.KCAL_PER_G_PROTEIN,
                    Math.min(maxProteinCalories / NutritionAlgorithmVersion.KCAL_PER_G_PROTEIN, proteinG));
        } else {
            double ratio = switch (effectiveGoal) {
                case FAT_LOSS -> NutritionAlgorithmVersion.PROTEIN_ENERGY_RATIO_FAT_LOSS;
                case RECOMPOSITION -> NutritionAlgorithmVersion.PROTEIN_ENERGY_RATIO_RECOMPOSITION;
                case MUSCLE_GAIN -> NutritionAlgorithmVersion.PROTEIN_ENERGY_RATIO_MUSCLE_GAIN;
                case MAINTENANCE -> NutritionAlgorithmVersion.PROTEIN_ENERGY_RATIO_MAINTENANCE;
            };
            if (effectivePreference.highProtein()) {
                ratio += NutritionAlgorithmVersion.HIGH_PROTEIN_ENERGY_RATIO_BONUS;
            }
            ratio = Math.max(NutritionAlgorithmVersion.MIN_PROTEIN_ENERGY_RATIO,
                    Math.min(NutritionAlgorithmVersion.MAX_PROTEIN_ENERGY_RATIO, ratio));
            proteinG = caloriesKcal * ratio / NutritionAlgorithmVersion.KCAL_PER_G_PROTEIN;
        }
        double fatG = caloriesKcal * effectivePreference.fatEnergyRatio()
                / NutritionAlgorithmVersion.KCAL_PER_G_FAT;
        double remaining = caloriesKcal - proteinG * NutritionAlgorithmVersion.KCAL_PER_G_PROTEIN
                - fatG * NutritionAlgorithmVersion.KCAL_PER_G_FAT;
        if (remaining < 0) {
            fatG = Math.max(0.0, (caloriesKcal - proteinG * NutritionAlgorithmVersion.KCAL_PER_G_PROTEIN)
                    / NutritionAlgorithmVersion.KCAL_PER_G_FAT);
            remaining = caloriesKcal - proteinG * NutritionAlgorithmVersion.KCAL_PER_G_PROTEIN
                    - fatG * NutritionAlgorithmVersion.KCAL_PER_G_FAT;
        }
        double carbsG = Math.max(0.0, remaining / NutritionAlgorithmVersion.KCAL_PER_G_CARB);
        return new MacroSplit(round1g(proteinG), round1g(fatG), round1g(carbsG));
    }

    /** 检查宏量折算热量与目标热量是否在标签容差内一致。 */
    public static MacroEnergyCheck check(double caloriesKcal, MacroSplit split) {
        double macroCalories = split.macroCaloriesKcal();
        double allowed = Math.max(NutritionAlgorithmVersion.MACRO_CALORIE_TOLERANCE_KCAL,
                caloriesKcal * NutritionAlgorithmVersion.MACRO_CALORIE_TOLERANCE_RATIO);
        double delta = macroCalories - caloriesKcal;
        boolean consistent = Math.abs(delta) <= allowed + 1e-9;
        String note = consistent
                ? "宏量折算热量与目标热量一致（在标签/取整容差内）"
                : String.format(Locale.ROOT,
                        "宏量折算热量与目标热量相差 %+.0f kcal，超出标签容差 %.0f kcal；已保留用户/算法值并提示检查",
                        delta, allowed);
        return new MacroEnergyCheck(caloriesKcal, macroCalories, delta, allowed, consistent, note);
    }

    private static double round1g(double value) {
        return Math.round(value);
    }
}
