package intelligence.nutrition;

/**
 * ALG-04/05 的版本号与全部可审计常量（阈值、系数、窗口、容差）的唯一来源。
 *
 * <p>版本策略：任何会改变数值结果的常量调整都必须升级对应算法版本号；
 * 所有输出（NutritionTargets / TdeeEstimate / WeightTrend / WeeklyReview / PersonalBaseline）
 * 都携带版本号，便于缓存失效、审计与回溯。</p>
 *
 * <p>诚实化约定：这里的 k=7700 kcal/kg、活动系数、冷启动体重×30 都是工程启发式，
 * 不是医学结论；展示时必须与不确定性区间、数据充分度一起给出。</p>
 */
public final class NutritionAlgorithmVersion {

    /** ALG-04 动态营养模型版本。 */
    public static final String ALG_04 = "M3-ALG-04 v1";
    /** ALG-05 周报与个人基线版本。 */
    public static final String ALG_05 = "M3-ALG-05 v1";
    /** 本包整体版本（汇总审计输出用）。 */
    public static final String CURRENT = "M3-ALG-04..05 v1";

    // ------------------------------------------------------------------
    // 输入合法范围（超出范围不提供建议，而不是截断后硬算）
    // ------------------------------------------------------------------

    /** 允许的最小年龄（含，仅用于拒绝明显异常输入；成年判断见 ADULT_AGE_YEARS）。 */
    public static final int MIN_AGE_YEARS = 1;
    /** 允许的最大年龄（含）。 */
    public static final int MAX_AGE_YEARS = 120;
    /** 成年年龄下限（含）；低于该年龄不自动开减脂处方。 */
    public static final int ADULT_AGE_YEARS = 18;
    /** 允许的最小身高（cm）。 */
    public static final double MIN_HEIGHT_CM = 100.0;
    /** 允许的最大身高（cm）。 */
    public static final double MAX_HEIGHT_CM = 250.0;
    /** 允许的最小体重（kg）。 */
    public static final double MIN_WEIGHT_KG = 25.0;
    /** 允许的最大体重（kg）。 */
    public static final double MAX_WEIGHT_KG = 350.0;

    // ------------------------------------------------------------------
    // 冷启动（没有趋势数据时的初始估计）
    // ------------------------------------------------------------------

    /** 基础能量消耗公式标识（Mifflin-St Jeor 1990 修订公式）。 */
    public static final String BMR_FORMULA_MIFFLIN_ST_JEOR = "MIFFLIN_ST_JEOR_1990";
    /** Mifflin-St Jeor 男性常数项（kcal/天）。 */
    public static final double MIFFLIN_MALE_CONSTANT = 5.0;
    /** Mifflin-St Jeor 女性常数项（kcal/天）。 */
    public static final double MIFFLIN_FEMALE_CONSTANT = -161.0;
    /** 信息不足时的粗略起点：体重 × 该系数（kcal/kg/天），仅标为初始估计。 */
    public static final double COLD_START_WEIGHT_FACTOR_KCAL_PER_KG = 30.0;

    // ------------------------------------------------------------------
    // 体重平滑与趋势
    // ------------------------------------------------------------------

    /** 平滑窗口（天）：7 日中位数/均值。 */
    public static final int SMOOTHING_WINDOW_DAYS = 7;
    /** 显示周趋势所需的最少有效体重样本数（规范：至少 4 个）。 */
    public static final int MIN_WEIGHT_SAMPLES_FOR_WEEKLY_TREND = 4;
    /** 7 日趋势窗口（天）。 */
    public static final int WEEKLY_TREND_WINDOW_DAYS = 7;
    /** EMA 平滑系数（版本化；按日间隔折算，缺失日不插零）。 */
    public static final double EMA_ALPHA = 0.35;
    /** EMA 版本标识（写入 WeightTrend 以便回溯）。 */
    public static final String EMA_VERSION = "gap-aware-ema alpha=0.35";
    /** 估计稳健斜率所需的最少不同体重记录日数。 */
    public static final int MIN_DISTINCT_WEIGHT_DAYS_FOR_SLOPE = 3;

    // ------------------------------------------------------------------
    // TDEE 候选估计（21–28 日窗口）
    // ------------------------------------------------------------------

    /** 能量近似系数 k（kcal/kg）：1 kg 体重变化约对应 7700 kcal，仅工程启发式。 */
    public static final double KCAL_PER_KG_BODY_MASS = 7700.0;
    /** TDEE 候选窗口默认天数。 */
    public static final int TDEE_WINDOW_DAYS_DEFAULT = 28;
    /** TDEE 候选窗口最少天数（规范门槛）。 */
    public static final int TDEE_WINDOW_DAYS_MIN = 21;
    /** TDEE 候选窗口最多天数（规范门槛）。 */
    public static final int TDEE_WINDOW_DAYS_MAX = 28;
    /** 每周最少体重记录次数（规范门槛）。 */
    public static final int MIN_WEIGH_INS_PER_WEEK = 4;
    /** 完整饮食日占比下限（规范门槛）。 */
    public static final double MIN_COMPLETE_DIET_DAY_RATIO = 0.80;
    /** 允许的最大体重记录断档（天）；超过则暂停更新。 */
    public static final int MAX_WEIGHT_GAP_DAYS = 7;
    /** 相邻体重记录快速波动阈值（kg）；短间隔内超过则暂停更新。 */
    public static final double RAPID_WEIGHT_JUMP_KG = 1.5;
    /** 判定快速波动的最长记录间隔（天）；更长间隔的体重变化不按水分波动处理。 */
    public static final int RAPID_WEIGHT_SHORT_GAP_DAYS = 3;
    /** TDEE 基础不确定带宽（kcal/天）：记录误差 + k 启发式的保守额度。 */
    public static final double TDEE_UNCERTAINTY_BASE_KCAL = 150.0;
    /** TDEE 不确定带宽上限（kcal/天），避免把启发式包装成精确值。 */
    public static final double TDEE_UNCERTAINTY_MAX_KCAL = 450.0;
    /** 斜率离散度换算为 kcal 带宽的上限系数（1.4826 为 MAD→σ 的正态假设系数，仅扩张带宽用）。 */
    public static final double MAD_TO_SIGMA_FACTOR = 1.4826;
    /** TDEE 判为 FULL 所需的完整饮食日占比。 */
    public static final double TDEE_FULL_DIET_RATIO = 0.90;
    /** TDEE 判为 FULL 时每周体重记录次数相对门槛的余量。 */
    public static final double TDEE_FULL_WEIGH_IN_MARGIN = 1.0;

    // ------------------------------------------------------------------
    // 目标调整抑制
    // ------------------------------------------------------------------

    /** 单周每日热量调整上限默认值（kcal/天）。 */
    public static final int WEEKLY_ADJUSTMENT_CAP_DEFAULT_KCAL = 150;
    /** 规范建议的单周调整上限下限（kcal/天）。 */
    public static final int WEEKLY_ADJUSTMENT_CAP_RECOMMENDED_MIN_KCAL = 100;
    /** 规范建议的单周调整上限上限（kcal/天）。 */
    public static final int WEEKLY_ADJUSTMENT_CAP_RECOMMENDED_MAX_KCAL = 150;
    /** 允许配置的单周调整上限下限（kcal/天，0 = 暂停调整）。 */
    public static final int WEEKLY_ADJUSTMENT_CAP_CONFIG_MIN_KCAL = 0;
    /** 允许配置的单周调整上限上限（kcal/天）。 */
    public static final int WEEKLY_ADJUSTMENT_CAP_CONFIG_MAX_KCAL = 300;

    // ------------------------------------------------------------------
    // 目标能量与宏量分配
    // ------------------------------------------------------------------

    /** 减脂目标能量缺口比例（相对维持热量）。 */
    public static final double FAT_LOSS_DEFICIT_RATIO = 0.15;
    /** 增肌目标能量盈余比例。 */
    public static final double MUSCLE_GAIN_SURPLUS_RATIO = 0.08;
    /** 体态重组（recomp）目标能量缺口比例。 */
    public static final double RECOMPOSITION_DEFICIT_RATIO = 0.05;
    /** 蛋白质能量密度（kcal/g）。 */
    public static final double KCAL_PER_G_PROTEIN = 4.0;
    /** 脂肪能量密度（kcal/g）。 */
    public static final double KCAL_PER_G_FAT = 9.0;
    /** 碳水能量密度（kcal/g）。 */
    public static final double KCAL_PER_G_CARB = 4.0;
    /** 减脂目标蛋白质（g/kg 体重）。 */
    public static final double PROTEIN_G_PER_KG_FAT_LOSS = 2.0;
    /** 体态重组目标蛋白质（g/kg 体重）。 */
    public static final double PROTEIN_G_PER_KG_RECOMPOSITION = 2.0;
    /** 增肌目标蛋白质（g/kg 体重）。 */
    public static final double PROTEIN_G_PER_KG_MUSCLE_GAIN = 1.8;
    /** 维持目标蛋白质（g/kg 体重）。 */
    public static final double PROTEIN_G_PER_KG_MAINTENANCE = 1.6;
    /** 高蛋白偏好的蛋白质增量（g/kg 体重）。 */
    public static final double HIGH_PROTEIN_BONUS_G_PER_KG = 0.2;
    /** 高蛋白偏好在体重缺失时的蛋白质能量占比增量。 */
    public static final double HIGH_PROTEIN_ENERGY_RATIO_BONUS = 0.04;
    /** 蛋白质上限（g/kg 体重）。 */
    public static final double MAX_PROTEIN_G_PER_KG = 2.4;
    /** 体重缺失时蛋白质能量占比（减脂）。 */
    public static final double PROTEIN_ENERGY_RATIO_FAT_LOSS = 0.30;
    /** 体重缺失时蛋白质能量占比（体态重组）。 */
    public static final double PROTEIN_ENERGY_RATIO_RECOMPOSITION = 0.28;
    /** 体重缺失时蛋白质能量占比（增肌）。 */
    public static final double PROTEIN_ENERGY_RATIO_MUSCLE_GAIN = 0.24;
    /** 体重缺失时蛋白质能量占比（维持）。 */
    public static final double PROTEIN_ENERGY_RATIO_MAINTENANCE = 0.22;
    /** 蛋白质能量占比下限。 */
    public static final double MIN_PROTEIN_ENERGY_RATIO = 0.15;
    /** 蛋白质能量占比上限。 */
    public static final double MAX_PROTEIN_ENERGY_RATIO = 0.40;
    /** 均衡偏好的脂肪能量占比。 */
    public static final double FAT_ENERGY_RATIO_BALANCED = 0.27;
    /** 高蛋白偏好的脂肪能量占比。 */
    public static final double FAT_ENERGY_RATIO_HIGH_PROTEIN = 0.27;
    /** 低碳偏好的脂肪能量占比。 */
    public static final double FAT_ENERGY_RATIO_LOWER_CARB = 0.35;
    /** 高碳偏好的脂肪能量占比。 */
    public static final double FAT_ENERGY_RATIO_HIGHER_CARB = 0.22;
    /** 目标热量取整步长（kcal）。 */
    public static final int CALORIE_ROUNDING_STEP_KCAL = 10;
    /** 宏量与热量一致性容差下限（kcal），覆盖标签/取整差异，不是代谢误差。 */
    public static final double MACRO_CALORIE_TOLERANCE_KCAL = 50.0;
    /** 宏量与热量一致性容差比例（相对目标热量）。 */
    public static final double MACRO_CALORIE_TOLERANCE_RATIO = 0.03;
    /** 冷启动不确定带宽占估计热量的比例。 */
    public static final double COLD_START_UNCERTAINTY_RATIO = 0.10;
    /** 女性/未指定性别的最低热量安全线（kcal/天）。 */
    public static final double CALORIE_FLOOR_FEMALE_KCAL = 1200.0;
    /** 男性的最低热量安全线（kcal/天）。 */
    public static final double CALORIE_FLOOR_MALE_KCAL = 1500.0;

    // ------------------------------------------------------------------
    // ALG-05 周报与个人基线
    // ------------------------------------------------------------------

    /** 个人基线默认窗口（周）。 */
    public static final int BASELINE_WINDOW_WEEKS_DEFAULT = 8;
    /** 个人基线窗口下限（周）。 */
    public static final int BASELINE_WINDOW_WEEKS_MIN = 4;
    /** 个人基线窗口上限（周）。 */
    public static final int BASELINE_WINDOW_WEEKS_MAX = 8;
    /** 个人基线最少样本数（低于则 INSUFFICIENT）。 */
    public static final int BASELINE_MIN_SAMPLES = 4;
    /** 个人基线充分样本数。 */
    public static final int BASELINE_FULL_SAMPLES = 8;
    /** 个人基线判为充分所需的最少覆盖周数。 */
    public static final int BASELINE_MIN_WEEKS_FOR_FULL = 4;
    /** 个人基线数值取整小数位。 */
    public static final int BASELINE_ROUNDING_SCALE = 2;
    /** 个人基线 25 分位。 */
    public static final double BASELINE_PERCENTILE_25 = 0.25;
    /** 个人基线 75 分位。 */
    public static final double BASELINE_PERCENTILE_75 = 0.75;
    /** 周报窗口固定长度（天）。 */
    public static final int REVIEW_WINDOW_DAYS = 7;
    /** 周报判为充分的每窗口最少训练会话数。 */
    public static final int WEEKLY_REVIEW_MIN_SESSIONS_FOR_FULL = 3;
    /** 周报饮食记录完整度充分线（复用 80% 门槛）。 */
    public static final double WEEKLY_REVIEW_DIET_COMPLETENESS_MIN = MIN_COMPLETE_DIET_DAY_RATIO;
    /** 周报计划完成率低提示阈值。 */
    public static final double WEEKLY_REVIEW_PLAN_COMPLETION_LOW = 0.80;
    /** 周报证据来源列表上限（避免一次输出过长）。 */
    public static final int MAX_EVIDENCE_REFS = 60;
    /** 周期复盘：判定 e1RM 进阶/回落的最小变化量（kg）。 */
    public static final double CYCLE_E1RM_EVENT_DELTA_KG = 2.5;

    private NutritionAlgorithmVersion() {
    }
}
