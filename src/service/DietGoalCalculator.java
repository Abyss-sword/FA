package service;

import model.BodyMeasurement;
import model.TrainingPlan;

/**
 * 饮食目标估算：用最近体重与目标体重粗略估算每日热量与三大营养素。
 *
 * <p>规则（可在界面里手动覆盖）：
 * <ul>
 *   <li>维持热量 ≈ 体重(kg) × 30 kcal</li>
 *   <li>目标体重更低 → 热量 × 0.85（温和减脂）；更高 → × 1.10（增肌）</li>
 *   <li>蛋白质 1.6 g/kg；脂肪占总热量 25%；碳水为剩余热量</li>
 * </ul>
 */
public final class DietGoalCalculator {

    /** 每日饮食目标（克/千卡）。 */
    public record DietGoal(double calories, double protein, double carbs, double fat) {
    }

    private static final double DEFAULT_WEIGHT = 70.0;

    private DietGoalCalculator() {
    }

    public static DietGoal calculate(TrainingPlan plan) {
        double weight = DEFAULT_WEIGHT;
        Double targetWeight = null;
        if (plan != null && plan.getBodyDataManager() != null) {
            BodyMeasurement latest = plan.getBodyDataManager().getLatestMeasurement();
            if (latest != null && latest.getWeight() != null && latest.getWeight() > 0) {
                weight = latest.getWeight();
            }
            BodyMeasurement target = plan.getBodyDataManager().getTargetMeasurement();
            if (target != null && target.getWeight() != null && target.getWeight() > 0) {
                targetWeight = target.getWeight();
            }
        }
        double maintenance = weight * 30.0;
        double factor = 1.0;
        if (targetWeight != null) {
            if (targetWeight < weight - 0.5) {
                factor = 0.85;
            } else if (targetWeight > weight + 0.5) {
                factor = 1.10;
            }
        }
        double calories = round(maintenance * factor);
        double protein = round(weight * 1.6);
        double fat = round(calories * 0.25 / 9.0);
        double carbs = round(Math.max(0, (calories - protein * 4 - fat * 9) / 4.0));
        return new DietGoal(calories, protein, carbs, fat);
    }

    private static double round(double value) {
        return Math.round(value * 10.0) / 10.0;
    }
}
