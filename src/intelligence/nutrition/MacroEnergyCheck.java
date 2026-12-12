package intelligence.nutrition;

import intelligence.JsonText;

/**
 * 宏量折算热量与目标热量的一致性检查。
 *
 * <p>一致只代表“在标签/取整容差内自洽”，不保证目标本身有效；
 * 不一致时会保留用户/算法数值并给出说明，不静默修改。</p>
 *
 * @param targetCaloriesKcal 目标热量
 * @param macroCaloriesKcal  宏量折算热量（蛋白质×4 + 脂肪×9 + 碳水×4）
 * @param deltaKcal          macroCalories - targetCalories
 * @param allowedDeltaKcal   允许的标签容差
 * @param consistent         是否在容差内
 * @param note               人类可读说明
 */
public record MacroEnergyCheck(double targetCaloriesKcal, double macroCaloriesKcal, double deltaKcal,
                               double allowedDeltaKcal, boolean consistent, String note) {

    public MacroEnergyCheck {
        if (!Double.isFinite(targetCaloriesKcal) || targetCaloriesKcal < 0) {
            throw new IllegalArgumentException("目标热量必须是非负有限数");
        }
        if (!Double.isFinite(macroCaloriesKcal) || macroCaloriesKcal < 0) {
            throw new IllegalArgumentException("宏量折算热量必须是非负有限数");
        }
        if (!Double.isFinite(deltaKcal) || !Double.isFinite(allowedDeltaKcal) || allowedDeltaKcal < 0) {
            throw new IllegalArgumentException("一致性差值/容差必须有限");
        }
        note = note == null ? "" : note.trim();
    }

    /** 序列化为 JSON。 */
    public String toJson() {
        return JsonText.object()
                .number("targetCaloriesKcal", targetCaloriesKcal)
                .number("macroCaloriesKcal", macroCaloriesKcal)
                .number("deltaKcal", deltaKcal)
                .number("allowedDeltaKcal", allowedDeltaKcal)
                .bool("consistent", consistent)
                .string("note", note)
                .build();
    }
}
