package intelligence.nutrition;

import java.time.LocalDate;

/**
 * 单日摄入记录：热量 / 宏量 / 完整度。
 *
 * <p>COMPLETE 日必须四项齐全且热量为正；PARTIAL/ESTIMATE 日允许部分字段为 null，
 * 任何汇总只能把完整日当作事实，缺失不插零。</p>
 *
 * @param date        本地日期
 * @param caloriesKcal 当日总热量（kcal），可空
 * @param proteinG    蛋白质（g），可空
 * @param fatG        脂肪（g），可空
 * @param carbsG      碳水（g），可空
 * @param completeness 完整度（不能为空）
 */
public record DailyIntake(LocalDate date, Double caloriesKcal, Double proteinG, Double fatG, Double carbsG,
                          IntakeCompleteness completeness) {

    public DailyIntake {
        if (date == null) {
            throw new IllegalArgumentException("饮食日期不能为空");
        }
        if (completeness == null) {
            throw new IllegalArgumentException("饮食完整度不能为空");
        }
        if (completeness == IntakeCompleteness.COMPLETE) {
            requirePositive(caloriesKcal, "COMPLETE 日热量");
            requireNonNegative(proteinG, "COMPLETE 日蛋白质");
            requireNonNegative(fatG, "COMPLETE 日脂肪");
            requireNonNegative(carbsG, "COMPLETE 日碳水");
        } else {
            requireNonNegative(caloriesKcal, "热量");
            requireNonNegative(proteinG, "蛋白质");
            requireNonNegative(fatG, "脂肪");
            requireNonNegative(carbsG, "碳水");
        }
    }

    /** 是否为可进入 TDEE 均值的完整日。 */
    public boolean isComplete() {
        return completeness == IntakeCompleteness.COMPLETE;
    }

    /** 便捷构造：完整日。 */
    public static DailyIntake complete(LocalDate date, double caloriesKcal, double proteinG, double fatG,
                                       double carbsG) {
        return new DailyIntake(date, caloriesKcal, proteinG, fatG, carbsG, IntakeCompleteness.COMPLETE);
    }

    /** 便捷构造：部分记录日（缺失字段为 null）。 */
    public static DailyIntake partial(LocalDate date, Double caloriesKcal) {
        return new DailyIntake(date, caloriesKcal, null, null, null, IntakeCompleteness.PARTIAL);
    }

    /** 便捷构造：估算日。 */
    public static DailyIntake estimate(LocalDate date, Double caloriesKcal) {
        return new DailyIntake(date, caloriesKcal, null, null, null, IntakeCompleteness.ESTIMATE);
    }

    private static void requirePositive(Double value, String label) {
        if (value == null || !Double.isFinite(value) || value <= 0) {
            throw new IllegalArgumentException(label + "必须是正的有限数");
        }
    }

    private static void requireNonNegative(Double value, String label) {
        if (value != null && (!Double.isFinite(value) || value < 0)) {
            throw new IllegalArgumentException(label + "必须是非负有限数或 null");
        }
    }
}
