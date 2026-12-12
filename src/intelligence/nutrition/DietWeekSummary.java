package intelligence.nutrition;

import intelligence.JsonText;

/**
 * 周报饮食记录完整度汇总：只在完整记录日计算平均热量，缺失不插零。
 *
 * @param windowDays             窗口天数（通常 7）
 * @param recordedDays           有记录的天数
 * @param completeDays           完整记录的天数
 * @param partialDays            有记录但不完整/估算的天数
 * @param completenessRatio      完整天数 / 窗口天数
 * @param meanCaloriesOnCompleteDays 完整日平均热量（kcal/天），无完整日时 null
 */
public record DietWeekSummary(int windowDays, int recordedDays, int completeDays, int partialDays,
                              double completenessRatio, Double meanCaloriesOnCompleteDays) {

    public DietWeekSummary {
        windowDays = Math.max(0, windowDays);
        recordedDays = Math.max(0, recordedDays);
        completeDays = Math.max(0, completeDays);
        partialDays = Math.max(0, partialDays);
        completenessRatio = Double.isFinite(completenessRatio) ? Math.max(0.0, completenessRatio) : 0.0;
        if (meanCaloriesOnCompleteDays != null
                && (!Double.isFinite(meanCaloriesOnCompleteDays) || meanCaloriesOnCompleteDays < 0)) {
            throw new IllegalArgumentException("完整日平均热量必须是非负有限数或 null");
        }
    }

    /** 是否有完整饮食日。 */
    public boolean hasCompleteDays() {
        return completeDays > 0;
    }

    /** 序列化为 JSON。 */
    public String toJson() {
        return JsonText.object()
                .number("windowDays", windowDays)
                .number("recordedDays", recordedDays)
                .number("completeDays", completeDays)
                .number("partialDays", partialDays)
                .number("completenessRatio", completenessRatio)
                .number("meanCaloriesOnCompleteDays", meanCaloriesOnCompleteDays)
                .build();
    }
}
