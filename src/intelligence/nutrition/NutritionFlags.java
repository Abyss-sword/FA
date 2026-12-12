package intelligence.nutrition;

/**
 * ALG-04/05 的质量标记、阻断原因、安全提示与建议码常量。
 *
 * <p>所有“数据不足/被排除/暂停/转介”都必须显式标记，不允许用 0 或静默省略吞掉；
 * UI 依据这些稳定码做本地化，不解析中文提示文本。</p>
 */
public final class NutritionFlags {

    // ----------------------------------------------------------------
    // 体重平滑 / 趋势
    // ----------------------------------------------------------------
    /** 有效周体重样本少于 4 个，不显示周趋势。 */
    public static final String WEIGHT_TREND_INSUFFICIENT_SAMPLES = "WEIGHT_TREND_INSUFFICIENT_SAMPLES";
    /** 完全没有体重记录。 */
    public static final String NO_WEIGHT_SAMPLES = "NO_WEIGHT_SAMPLES";
    /** 同一天多次体重按中位数聚合（避免重复计入）。 */
    public static final String SAME_DAY_WEIGHTS_AGGREGATED = "SAME_DAY_WEIGHTS_AGGREGATED";
    /** 体重样本超出允许范围被排除。 */
    public static final String WEIGHT_SAMPLE_OUT_OF_RANGE = "WEIGHT_SAMPLE_OUT_OF_RANGE";

    // ----------------------------------------------------------------
    // TDEE 候选阻断原因
    // ----------------------------------------------------------------
    /** 体重记录跨度不足 21 天。 */
    public static final String TDEE_SPAN_BELOW_MIN = "TDEE_SPAN_BELOW_21_DAYS";
    /** 每周体重记录次数不足。 */
    public static final String TDEE_WEIGH_INS_BELOW_MIN = "TDEE_WEIGH_INS_BELOW_4_PER_WEEK";
    /** 完整饮食日占比不足。 */
    public static final String TDEE_DIET_COMPLETENESS_BELOW_MIN = "TDEE_COMPLETE_DIET_DAYS_BELOW_80_PCT";
    /** 体重记录断档过长。 */
    public static final String TDEE_WEIGHT_GAP_TOO_LONG = "TDEE_WEIGHT_GAP_OVER_7_DAYS";
    /** 检测到快速体重波动（水分/糖原/疾病等），暂停更新。 */
    public static final String TDEE_RAPID_WEIGHT_FLUCTUATION = "RAPID_WEIGHT_FLUCTUATION";
    /** 没有完整饮食日，无法计算平均摄入。 */
    public static final String TDEE_NO_COMPLETE_DIET_DAYS = "NO_COMPLETE_DIET_DAYS";
    /** 体重有效数据点不足以估计趋势（少于 3 个不同日期）。 */
    public static final String TDEE_SLOPE_UNAVAILABLE = "WEIGHT_SLOPE_UNAVAILABLE";
    /** 候选值不合理（<=0 或非有限）。 */
    public static final String TDEE_IMPLAUSIBLE_CANDIDATE = "IMPLAUSIBLE_TDEE_CANDIDATE";
    /** 窗口内有效体重样本不足以估计斜率。 */
    public static final String TDEE_NO_WEIGHT_SAMPLES = "NO_WEIGHT_SAMPLES_IN_WINDOW";

    // ----------------------------------------------------------------
    // 目标与安全提示
    // ----------------------------------------------------------------
    /** 初始估计（非趋势校准）。 */
    public static final String INITIAL_ESTIMATE = "INITIAL_ESTIMATE";
    /** 冷启动只有维持水平，减脂/增肌待数据充分后评估。 */
    public static final String COLD_START_MAINTENANCE_ONLY = "COLD_START_MAINTENANCE_ONLY";
    /** 使用体重×30 粗略起点（信息不足）。 */
    public static final String ROUGH_START_WEIGHT_X30 = "ROUGH_START_WEIGHT_X30";
    /** 缺体重，未假设 70kg，也不生成目标。 */
    public static final String NO_WEIGHT_NO_ASSUMPTION = "NO_WEIGHT_NO_ASSUMPTION";
    /** 性别未提供，退回粗略起点。 */
    public static final String SEX_UNSPECIFIED_FALLBACK = "SEX_UNSPECIFIED_FALLBACK";
    /** 活动水平未提供，退回粗略起点。 */
    public static final String ACTIVITY_UNSPECIFIED_FALLBACK = "ACTIVITY_UNSPECIFIED_FALLBACK";
    /** 目标未提供，按维持处理。 */
    public static final String GOAL_DEFAULTED_MAINTENANCE = "GOAL_DEFAULTED_MAINTENANCE";
    /** 数据不足，保持当前目标而不强制更新。 */
    public static final String KEPT_CURRENT_INSUFFICIENT_DATA = "KEPT_CURRENT_INSUFFICIENT_DATA";
    /** 单周调整触发上限，只做受限调整。 */
    public static final String WEEKLY_ADJUSTMENT_CAPPED = "WEEKLY_ADJUSTMENT_CAPPED";
    /** 触发最低热量安全线。 */
    public static final String CALORIE_FLOOR_APPLIED = "CALORIE_FLOOR_APPLIED";
    /** 情境标记导致暂停自动调整。 */
    public static final String PAUSED_BY_CONTEXT = "PAUSED_BY_CONTEXT";
    /** 未成年人减脂处方被阻止（转介/仅维持）。 */
    public static final String MINOR_FAT_LOSS_BLOCKED = "MINOR_FAT_LOSS_BLOCKED";
    /** 医疗情境减脂处方被阻止。 */
    public static final String MEDICAL_FAT_LOSS_BLOCKED = "MEDICAL_FAT_LOSS_BLOCKED";
    /** 医疗情境需咨询专业人士。 */
    public static final String MEDICAL_REFERRAL = "MEDICAL_REFERRAL";
    /** 孕期/哺乳期需医生或注册营养师评估。 */
    public static final String PREGNANCY_REFERRAL = "PREGNANCY_REFERRAL";
    /** 进食障碍风险：不自动给营养处方，建议转介。 */
    public static final String EATING_DISORDER_REFERRAL = "EATING_DISORDER_REFERRAL";
    /** 未成年人建议在监护人/专业人士指导下使用。 */
    public static final String MINOR_SUPERVISION_RECOMMENDED = "MINOR_SUPERVISION_RECOMMENDED";
    /** 安全限制下只给出维持水平估计（非减脂处方）。 */
    public static final String SAFETY_MAINTENANCE_ONLY = "SAFETY_MAINTENANCE_ONLY";
    /** 手动覆盖已应用。 */
    public static final String MANUAL_OVERRIDES_APPLIED = "MANUAL_OVERRIDES_APPLIED";
    /** 手动宏量与热量不一致（标签/取整差异）。 */
    public static final String MACRO_CALORIE_MISMATCH_LABEL_TOLERANCE = "MACRO_CALORIE_MISMATCH_LABEL_TOLERANCE";
    /** 手动热量低于通用安全线（用户显式设置，算法只提示不静默改写）。 */
    public static final String MANUAL_CALORIES_BELOW_SAFETY_FLOOR = "MANUAL_CALORIES_BELOW_SAFETY_FLOOR";
    /** 手动宏量导致碳水被压到 0，提示检查脂肪/蛋白质设置。 */
    public static final String MACRO_CARBS_CLAMPED_TO_ZERO = "MACRO_CARBS_CLAMPED_TO_ZERO";
    /** 不确定性说明。 */
    public static final String UNCERTAINTY_HEURISTIC_ONLY = "UNCERTAINTY_HEURISTIC_ONLY";

    // ----------------------------------------------------------------
    // ALG-05 周报
    // ----------------------------------------------------------------
    /** 没有计划日程，计划完成度 N/A。 */
    public static final String NO_PLANNED_WORKOUTS = "NO_PLANNED_WORKOUTS";
    /** 有日程但应完成组数为 0。 */
    public static final String NO_DUE_PLANNED_SETS = "NO_DUE_PLANNED_SETS";
    /** 饮食记录不足以评估本周。 */
    public static final String DIET_RECORDS_INSUFFICIENT = "DIET_RECORDS_INSUFFICIENT";
    /** 体重记录不足以显示本周趋势。 */
    public static final String WEIGHT_TREND_INSUFFICIENT = "WEIGHT_TREND_INSUFFICIENT";
    /** 没有历史决策记录。 */
    public static final String NO_DECISION_HISTORY = "NO_DECISION_HISTORY";
    /** 周报只用窗口内数据，不能冒充全历史评分。 */
    public static final String WINDOW_ONLY_DATA = "WINDOW_ONLY_DATA";
    /** 旧饮食条目缺少完整度元数据，按不完整处理。 */
    public static final String DIET_LEGACY_COMPLETENESS_UNKNOWN = "DIET_LEGACY_COMPLETENESS_UNKNOWN";
    /** 建议：饮食记录完整度不足。 */
    public static final String SUGGESTION_DIET_RECORDING_INCOMPLETE = "SUGGESTION_DIET_RECORDING_INCOMPLETE";
    /** 建议：计划完成率偏低，检查安排（不作失败归因）。 */
    public static final String SUGGESTION_PLANNED_COMPLETION_LOW = "SUGGESTION_PLANNED_COMPLETION_LOW";
    /** 建议：补充体重记录以显示趋势。 */
    public static final String SUGGESTION_WEIGHT_SAMPLES_INSUFFICIENT = "SUGGESTION_WEIGHT_SAMPLES_INSUFFICIENT";
    /** 建议：有建议待处理。 */
    public static final String SUGGESTION_DECISIONS_PENDING = "SUGGESTION_DECISIONS_PENDING";
    /** 建议：本周没有训练记录（仅陈述，不推断原因）。 */
    public static final String SUGGESTION_NO_SESSIONS_RECORDED = "SUGGESTION_NO_SESSIONS_RECORDED";

    // ----------------------------------------------------------------
    // ALG-05 周期复盘
    // ----------------------------------------------------------------
    /** 没有计划快照，只能报告实际表现。 */
    public static final String NO_PLAN_SNAPSHOTS = "NO_PLAN_SNAPSHOTS";
    /** 没有任何已完成训练。 */
    public static final String NO_PERFORMED_SESSIONS = "NO_PERFORMED_SESSIONS";
    /** 计划有但未记录对应训练（不等于失败）。 */
    public static final String PLANNED_WORKOUT_NOT_PERFORMED = "PLANNED_WORKOUT_NOT_PERFORMED";
    /** 存在计划外训练。 */
    public static final String UNPLANNED_WORKOUT_PRESENT = "UNPLANNED_WORKOUT_PRESENT";
    /** 计划动作未在训练中出现。 */
    public static final String PLANNED_EXERCISE_NOT_PERFORMED = "PLANNED_EXERCISE_NOT_PERFORMED";
    /** 实际组数与计划组数不一致。 */
    public static final String SET_COUNT_DIFFERS_FROM_PLAN = "SET_COUNT_DIFFERS_FROM_PLAN";
    /** 个人基线窗口内样本被裁剪。 */
    public static final String BASELINE_WINDOW_TRIMMED = "BASELINE_WINDOW_TRIMMED";
    /** 个人基线样本不足。 */
    public static final String BASELINE_INSUFFICIENT_SAMPLES = "BASELINE_INSUFFICIENT_SAMPLES";
    /** 个人基线覆盖周数不足。 */
    public static final String BASELINE_WEEKS_INSUFFICIENT = "BASELINE_WEEKS_INSUFFICIENT";

    /** 周报非归因说明：未采纳建议不等于失败。 */
    public static final String NON_ATTRIBUTION_NOTE =
            "未采纳的建议不代表失败或错误；周报只陈述窗口内数据与计划差异，不推断因果或责任。";

    private NutritionFlags() {
    }
}
