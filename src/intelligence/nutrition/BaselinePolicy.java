package intelligence.nutrition;

/**
 * ALG-05 个人基线窗口策略：默认近 8 周、至少 4 个样本、8 个样本且覆盖 4 周判为充分。
 *
 * @param windowWeeks     统计窗口（周，4–8）
 * @param minSamples      低于该样本数则 INSUFFICIENT
 * @param fullSamples     达到该样本数且覆盖足够周数才 FULL
 * @param minWeeksForFull 判为充分所需的最少覆盖周数
 */
public record BaselinePolicy(int windowWeeks, int minSamples, int fullSamples, int minWeeksForFull) {

    public BaselinePolicy {
        if (windowWeeks < NutritionAlgorithmVersion.BASELINE_WINDOW_WEEKS_MIN
                || windowWeeks > NutritionAlgorithmVersion.BASELINE_WINDOW_WEEKS_MAX) {
            throw new IllegalArgumentException("基线窗口必须在 4–8 周之间");
        }
        if (minSamples < 1) {
            throw new IllegalArgumentException("最少样本数必须 >= 1");
        }
        if (fullSamples < minSamples) {
            throw new IllegalArgumentException("充分样本数不能小于最少样本数");
        }
        if (minWeeksForFull < 1 || minWeeksForFull > windowWeeks) {
            throw new IllegalArgumentException("充分覆盖周数必须在 1–窗口周数之间");
        }
    }

    /** 默认策略。 */
    public static BaselinePolicy defaults() {
        return new BaselinePolicy(NutritionAlgorithmVersion.BASELINE_WINDOW_WEEKS_DEFAULT,
                NutritionAlgorithmVersion.BASELINE_MIN_SAMPLES,
                NutritionAlgorithmVersion.BASELINE_FULL_SAMPLES,
                NutritionAlgorithmVersion.BASELINE_MIN_WEEKS_FOR_FULL);
    }
}
