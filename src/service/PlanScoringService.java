package service;

import model.*;

/**
 * 训练计划评分服务。
 *
 * <p>评分反映训练计划在“刺激—恢复—安全”之间的平衡，而不是单纯强度。
 *
 * <p>三个维度：
 * <ol>
 *   <li>强度适当性（Intensity Appropriateness）：训练强度是否落在适宜区间；</li>
 *   <li>疲劳可控性（Fatigue Controllability）：疲劳是否在可恢复范围内；</li>
 *   <li>风险安全性（Risk Safety）：按伤害风险等级给分，风险越低分越高。</li>
 * </ol>
 *
 * <p>综合评分：
 * {@code planScore = 0.4 × intensityScore + 0.4 × fatigueScore + 0.2 × safetyScore}
 *
 * <p>为什么把原来的“刺激-疲劳效率”换成“风险安全性”：旧效率维度 = 强度 / 疲劳，
 * 与训练负荷成反比——同一动作加重量会让疲劳上升、效率下降，导致“越认真练大重量分数越低”。
 * 新维度直接使用风险分析结果，方向明确：低风险 100 分、中风险 70 分、高风险 40 分。
 *
 * <p>评分范围 0-100：优秀 ≥90、良好 75-90、一般 60-75、较差 &lt;60。
 */
public class PlanScoringService {
    private final VolumeCalculator volumeCalculator;
    private final IntensityCalculator intensityCalculator;
    private final FatigueEstimator fatigueEstimator;
    private final InjuryRiskAnalyzer injuryRiskAnalyzer;

    // 评分权重
    private static final double INTENSITY_WEIGHT = 0.4;
    private static final double FATIGUE_WEIGHT = 0.4;
    private static final double SAFETY_WEIGHT = 0.2;

    // 强度适当性评分阈值
    private static final double INTENSITY_OPTIMAL_MIN = 0.60;
    private static final double INTENSITY_OPTIMAL_MAX = 0.72;
    private static final double INTENSITY_GOOD_MIN = 0.50;
    private static final double INTENSITY_GOOD_MAX = 0.78;
    private static final double INTENSITY_ACCEPTABLE_MAX = 0.85;

    // 强度适当性评分值
    private static final int INTENSITY_SCORE_OPTIMAL = 100;
    private static final int INTENSITY_SCORE_GOOD = 90;
    private static final int INTENSITY_SCORE_ACCEPTABLE = 80;
    private static final int INTENSITY_SCORE_MODERATE = 70;
    private static final int INTENSITY_SCORE_POOR = 50;

    // 疲劳可控性评分阈值
    private static final double FATIGUE_LOW_THRESHOLD = 3150.0;
    private static final double FATIGUE_MODERATE_THRESHOLD = 6300.0;

    // 疲劳可控性评分值
    private static final int FATIGUE_SCORE_LOW = 100;
    private static final int FATIGUE_SCORE_MODERATE = 85;
    private static final int FATIGUE_SCORE_HIGH = 60;

    // 风险安全性评分值（按伤害风险等级）
    private static final int SAFETY_SCORE_LOW = 100;
    private static final int SAFETY_SCORE_MEDIUM = 70;
    private static final int SAFETY_SCORE_HIGH = 40;

    public PlanScoringService(VolumeCalculator volCalc, IntensityCalculator intCalc,
                              FatigueEstimator fatEst, InjuryRiskAnalyzer riskAnalyzer) {
        this.volumeCalculator = volCalc;
        this.intensityCalculator = intCalc;
        this.fatigueEstimator = fatEst;
        this.injuryRiskAnalyzer = riskAnalyzer;
    }

    /**
     * 计算训练计划综合评分（0-100）。
     *
     * @param plan 训练计划
     * @return 综合评分；无训练数据时返回 0（界面层应提示“数据不足”而不是展示 0 分）
     */
    public double calculatePlanScore(TrainingPlan plan) {
        if (plan == null || plan.getSessions().isEmpty()) {
            return 0.0;
        }
        double intensityScore = calculateIntensityAppropriatenessScore(plan);
        double fatigueScore = calculateFatigueControllabilityScore(plan);
        double safetyScore = calculateSafetyScore(plan);
        return INTENSITY_WEIGHT * intensityScore
                + FATIGUE_WEIGHT * fatigueScore
                + SAFETY_WEIGHT * safetyScore;
    }

    /**
     * 计算强度适当性评分（0-100）。
     *
     * @param plan 训练计划
     * @return 强度适当性评分
     */
    public double calculateIntensityAppropriatenessScore(TrainingPlan plan) {
        double workoutIntensity = intensityCalculator.calculateAveragePlanIntensity(plan);
        if (workoutIntensity >= INTENSITY_OPTIMAL_MIN && workoutIntensity < INTENSITY_OPTIMAL_MAX) {
            return INTENSITY_SCORE_OPTIMAL;
        } else if (workoutIntensity >= INTENSITY_OPTIMAL_MAX && workoutIntensity < INTENSITY_GOOD_MAX) {
            return INTENSITY_SCORE_GOOD;
        } else if (workoutIntensity >= INTENSITY_GOOD_MIN && workoutIntensity < INTENSITY_OPTIMAL_MIN) {
            return INTENSITY_SCORE_ACCEPTABLE;
        } else if (workoutIntensity >= INTENSITY_GOOD_MAX && workoutIntensity < INTENSITY_ACCEPTABLE_MAX) {
            return INTENSITY_SCORE_MODERATE;
        }
        return INTENSITY_SCORE_POOR;
    }

    /**
     * 计算疲劳可控性评分（0-100）。
     *
     * @param plan 训练计划
     * @return 疲劳可控性评分
     */
    public double calculateFatigueControllabilityScore(TrainingPlan plan) {
        double workoutFatigue = fatigueEstimator.calculateAveragePlanFatigue(plan);
        if (workoutFatigue < FATIGUE_LOW_THRESHOLD) {
            return FATIGUE_SCORE_LOW;
        } else if (workoutFatigue < FATIGUE_MODERATE_THRESHOLD) {
            return FATIGUE_SCORE_MODERATE;
        }
        return FATIGUE_SCORE_HIGH;
    }

    /**
     * 计算风险安全性评分（0-100）：依据当前计划的伤害风险等级。
     *
     * @param plan 训练计划
     * @return 低风险 100、中风险 70、高风险 40；无数据时 0
     */
    public double calculateSafetyScore(TrainingPlan plan) {
        if (plan == null || plan.getSessions().isEmpty()) {
            return 0.0;
        }
        return switch (injuryRiskAnalyzer.analyzeRisk(plan)) {
            case LOW -> SAFETY_SCORE_LOW;
            case MEDIUM -> SAFETY_SCORE_MEDIUM;
            case HIGH -> SAFETY_SCORE_HIGH;
        };
    }

    /**
     * 兼容旧接口：原“刺激-疲劳效率评分”。
     *
     * @deprecated 该维度与大重量反向，已替换为 {@link #calculateSafetyScore(TrainingPlan)}。
     */
    @Deprecated
    public double calculateEfficiencyScore(TrainingPlan plan) {
        return calculateSafetyScore(plan);
    }

    /**
     * 获取训练计划的评分等级。
     *
     * @param plan 训练计划
     * @return 评分等级
     */
    public PlanRating getPlanRating(TrainingPlan plan) {
        return PlanRating.fromScore(calculatePlanScore(plan));
    }

    /**
     * 兼容旧接口，返回疲劳等级序号。
     */
    public double calculateFatigue(TrainingPlan plan) {
        return fatigueEstimator.estimatePlanFatigue(plan).ordinal();
    }

    /**
     * 获取疲劳等级。
     */
    public FatigueLevel getFatigueLevel(TrainingPlan plan) {
        return fatigueEstimator.estimatePlanFatigue(plan);
    }

    /**
     * 兼容旧接口，返回风险等级序号。
     */
    public double calculateRisk(TrainingPlan plan) {
        return injuryRiskAnalyzer.analyzeRisk(plan).ordinal();
    }
}
