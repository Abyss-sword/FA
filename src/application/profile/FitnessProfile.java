package application.profile;

import intelligence.nutrition.ActivityLevel;
import intelligence.nutrition.MacroPreference;
import intelligence.nutrition.NutritionGoal;
import intelligence.nutrition.NutritionProfile;
import intelligence.nutrition.Sex;
import model.TrainingGoal;

import java.time.Instant;

/** 用户自愿提供的 Fitness Profile（营养档案 + 训练目标/经验/频率）；所有字段可空，不推断。 */
public record FitnessProfile(NutritionProfile nutrition, String experience, Integer daysPerWeek,
                             Instant updatedAt, TrainingGoal trainingGoal) {

    public FitnessProfile {
        nutrition = nutrition == null ? NutritionProfile.empty() : nutrition;
        experience = experience == null || experience.isBlank() ? null : experience.trim();
        if (daysPerWeek != null && (daysPerWeek < 1 || daysPerWeek > 7)) {
            daysPerWeek = null;
        }
        updatedAt = updatedAt == null ? Instant.EPOCH : updatedAt;
    }

    /** 兼容旧构造（无训练目标）。 */
    public FitnessProfile(NutritionProfile nutrition, String experience, Integer daysPerWeek,
                          Instant updatedAt) {
        this(nutrition, experience, daysPerWeek, updatedAt, null);
    }

    public static FitnessProfile empty() {
        return new FitnessProfile(NutritionProfile.empty(), null, null, Instant.EPOCH, null);
    }

    /** 是否有任何用户主动填写的信息。 */
    public boolean anyProvided() {
        NutritionProfile n = nutrition;
        return n.ageYears() != null || n.sex() != Sex.UNSPECIFIED || n.heightCm() != null
                || n.goal() != null || n.activityLevel() != null
                || n.macroPreference() != MacroPreference.BALANCED
                || n.pregnantOrBreastfeeding() || n.medicalCondition()
                || n.eatingDisorderRisk() || experience != null || daysPerWeek != null
                || trainingGoal != null;
    }

    /** 便捷构造（默认安全标记为 false；无训练目标）。 */
    public static FitnessProfile of(Integer ageYears, Sex sex, Double heightCm, NutritionGoal goal,
                                    ActivityLevel activity, MacroPreference macro, String experience,
                                    Integer daysPerWeek, boolean pregnant, boolean medical,
                                    boolean eatingDisorder) {
        return of(ageYears, sex, heightCm, goal, activity, macro, experience, daysPerWeek,
                pregnant, medical, eatingDisorder, null);
    }

    /** 便捷构造（含训练目标）。 */
    public static FitnessProfile of(Integer ageYears, Sex sex, Double heightCm, NutritionGoal goal,
                                    ActivityLevel activity, MacroPreference macro, String experience,
                                    Integer daysPerWeek, boolean pregnant, boolean medical,
                                    boolean eatingDisorder, TrainingGoal trainingGoal) {
        return new FitnessProfile(new NutritionProfile(ageYears, sex, heightCm, goal, activity,
                macro, pregnant, medical, eatingDisorder), experience, daysPerWeek, Instant.now(),
                trainingGoal);
    }
}
