package intelligence.nutrition;

/**
 * 用户手动修改的目标覆盖（蛋白质/脂肪/碳水/热量均可单独可空）。
 *
 * <p>用户显式输入的值不会被算法静默改写；若与热量不一致，只标记标签容差差异并说明。</p>
 *
 * @param caloriesKcal 手动目标热量，null 表示不覆盖
 * @param proteinG     手动蛋白质，null 表示不覆盖
 * @param fatG         手动脂肪，null 表示不覆盖
 * @param carbsG       手动碳水，null 表示不覆盖
 */
public record MacroOverrides(Double caloriesKcal, Double proteinG, Double fatG, Double carbsG) {

    public MacroOverrides {
        validate(caloriesKcal, "热量");
        validate(proteinG, "蛋白质");
        validate(fatG, "脂肪");
        validate(carbsG, "碳水");
    }

    /** 空覆盖（不修改任何字段）。 */
    public static MacroOverrides empty() {
        return new MacroOverrides(null, null, null, null);
    }

    /** 是否没有任何覆盖。 */
    public boolean isEmpty() {
        return caloriesKcal == null && proteinG == null && fatG == null && carbsG == null;
    }

    /** 是否指定了热量。 */
    public boolean hasCalories() {
        return caloriesKcal != null;
    }

    /** 是否指定了任一宏量。 */
    public boolean hasAnyMacro() {
        return proteinG != null || fatG != null || carbsG != null;
    }

    private static void validate(Double value, String label) {
        if (value != null && (!Double.isFinite(value) || value < 0)) {
            throw new IllegalArgumentException("手动" + label + "必须是非负有限数或 null");
        }
    }
}
