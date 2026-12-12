package intelligence.nutrition;

/**
 * ALG-04 可配置策略：所有阈值都给出默认值并做范围校验，默认值来自
 * {@link NutritionAlgorithmVersion}，保证默认行为可审计、可复现。
 *
 * @param tdeeWindowDays          TDEE 候选窗口天数（21–28）
 * @param minWeighInsPerWeek      每周最少体重记录次数（>=1）
 * @param minCompleteDietDayRatio 完整饮食日占比下限（0–1）
 * @param maxWeightGapDays        允许的最大体重记录断档（天）
 * @param rapidWeightJumpKg       相邻体重快速波动阈值（kg）
 * @param weeklyAdjustmentCapKcal 单周每日热量调整上限（kcal/天，0 表示暂停调整）
 * @param tdeeUncertaintyBaseKcal TDEE 基础不确定带宽（kcal/天）
 */
public record NutritionPolicy(int tdeeWindowDays, int minWeighInsPerWeek, double minCompleteDietDayRatio,
                              int maxWeightGapDays, double rapidWeightJumpKg, int weeklyAdjustmentCapKcal,
                              double tdeeUncertaintyBaseKcal) {

    public NutritionPolicy {
        if (tdeeWindowDays < NutritionAlgorithmVersion.TDEE_WINDOW_DAYS_MIN
                || tdeeWindowDays > NutritionAlgorithmVersion.TDEE_WINDOW_DAYS_MAX) {
            throw new IllegalArgumentException("tdeeWindowDays 必须在 21–28 之间");
        }
        if (minWeighInsPerWeek < 1) {
            throw new IllegalArgumentException("minWeighInsPerWeek 必须 >= 1");
        }
        if (!(minCompleteDietDayRatio > 0.0 && minCompleteDietDayRatio <= 1.0)) {
            throw new IllegalArgumentException("minCompleteDietDayRatio 必须在 (0,1] 之间");
        }
        if (maxWeightGapDays < 1) {
            throw new IllegalArgumentException("maxWeightGapDays 必须 >= 1");
        }
        if (!(rapidWeightJumpKg > 0.0 && Double.isFinite(rapidWeightJumpKg))) {
            throw new IllegalArgumentException("rapidWeightJumpKg 必须是正的有限数");
        }
        if (weeklyAdjustmentCapKcal < NutritionAlgorithmVersion.WEEKLY_ADJUSTMENT_CAP_CONFIG_MIN_KCAL
                || weeklyAdjustmentCapKcal > NutritionAlgorithmVersion.WEEKLY_ADJUSTMENT_CAP_CONFIG_MAX_KCAL) {
            throw new IllegalArgumentException("weeklyAdjustmentCapKcal 必须在 0–300 之间");
        }
        if (!(tdeeUncertaintyBaseKcal >= 0.0 && Double.isFinite(tdeeUncertaintyBaseKcal))) {
            throw new IllegalArgumentException("tdeeUncertaintyBaseKcal 必须是非负有限数");
        }
    }

    /** 默认策略：21–28 日窗口取 28 天、每周 4 次体重、80% 完整饮食日、单周上限 150 kcal/天。 */
    public static NutritionPolicy defaults() {
        return new NutritionPolicy(NutritionAlgorithmVersion.TDEE_WINDOW_DAYS_DEFAULT,
                NutritionAlgorithmVersion.MIN_WEIGH_INS_PER_WEEK,
                NutritionAlgorithmVersion.MIN_COMPLETE_DIET_DAY_RATIO,
                NutritionAlgorithmVersion.MAX_WEIGHT_GAP_DAYS,
                NutritionAlgorithmVersion.RAPID_WEIGHT_JUMP_KG,
                NutritionAlgorithmVersion.WEEKLY_ADJUSTMENT_CAP_DEFAULT_KCAL,
                NutritionAlgorithmVersion.TDEE_UNCERTAINTY_BASE_KCAL);
    }

    /** 复制并替换 TDEE 窗口（便于测试与用户设置）。 */
    public NutritionPolicy withTdeeWindowDays(int days) {
        return new NutritionPolicy(days, minWeighInsPerWeek, minCompleteDietDayRatio, maxWeightGapDays,
                rapidWeightJumpKg, weeklyAdjustmentCapKcal, tdeeUncertaintyBaseKcal);
    }

    /** 复制并替换单周调整上限（用户可配置；规范建议 100–150 kcal/天）。 */
    public NutritionPolicy withWeeklyAdjustmentCapKcal(int capKcal) {
        return new NutritionPolicy(tdeeWindowDays, minWeighInsPerWeek, minCompleteDietDayRatio, maxWeightGapDays,
                rapidWeightJumpKg, capKcal, tdeeUncertaintyBaseKcal);
    }
}
