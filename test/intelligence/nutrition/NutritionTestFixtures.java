package intelligence.nutrition;

import model.BodyMeasurement;
import model.DietEntry;
import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** 营养/周报算法测试夹具：集中构造确定性输入，避免每个测试重复样板代码。 */
final class NutritionTestFixtures {

    /** 测试统一截止日（2026-11-30 为周一）。 */
    static final LocalDate AS_OF = LocalDate.of(2026, 11, 30);
    /** TDEE 窗口开始日（28 天窗口）。 */
    static final LocalDate TDEE_START = AS_OF.minusDays(27);

    private NutritionTestFixtures() {
    }

    /** 生成连续每日体重样本（含截止日之前的 start 起 days 天）。 */
    static List<WeightSample> dailyWeights(LocalDate start, int days, double base, double slopePerDay) {
        List<WeightSample> samples = new ArrayList<>();
        for (int i = 0; i < days; i++) {
            samples.add(new WeightSample(start.plusDays(i), base + slopePerDay * i));
        }
        return samples;
    }

    /** 生成连续完整饮食日（热量固定）。 */
    static List<DailyIntake> completeIntakes(LocalDate start, int days, double calories) {
        List<DailyIntake> intakes = new ArrayList<>();
        for (int i = 0; i < days; i++) {
            intakes.add(DailyIntake.complete(start.plusDays(i), calories, 150, 80, 240));
        }
        return intakes;
    }

    /** 符合门槛的 TDEE 样本：22 天每日体重（+0.02kg/天）+ 23 个完整饮食日（2400 kcal）。 */
    static List<WeightSample> tdeeWeights() {
        return dailyWeights(TDEE_START, 22, 80.0, 0.02);
    }

    /** 符合门槛的 TDEE 饮食：23 个完整日 / 28 天窗口（约 82%）。 */
    static List<DailyIntake> tdeeIntakes() {
        return completeIntakes(TDEE_START, 23, 2400.0);
    }

    /** 成年男性档案（信息齐全，可用 Mifflin-St Jeor）。 */
    static NutritionProfile adultMale() {
        return new NutritionProfile(30, Sex.MALE, 180.0, NutritionGoal.MAINTENANCE,
                ActivityLevel.MODERATE, MacroPreference.BALANCED, false, false, false);
    }

    /** 构造一个合法的当前目标（便于测试保持当前目标/调整上限）。 */
    static NutritionTargets currentTargets(double caloriesKcal) {
        MacroTargetCalculator.MacroSplit split = MacroTargetCalculator.derive(caloriesKcal, 80.0,
                NutritionGoal.MAINTENANCE, MacroPreference.BALANCED);
        MacroEnergyCheck check = MacroTargetCalculator.check(caloriesKcal, split);
        return new NutritionTargets(caloriesKcal, split.proteinG(), split.fatG(), split.carbsG(), false,
                caloriesKcal - 150.0, caloriesKcal + 150.0, "测试用不确定区间", check,
                intelligence.DataCompleteness.PARTIAL, NutritionAlgorithmVersion.ALG_04,
                List.of("current-target:test"), List.of(), "TEST_CURRENT_TARGET");
    }

    /** 构造已完成训练会话（单个动作、单组）。 */
    static TrainingSession session(LocalDate date, String title, Exercise exercise, double weight, int reps) {
        TrainingSession session = new TrainingSession(date, title);
        session.addRecord(record(exercise, set(weight, reps)));
        return session;
    }

    /** 构造带多组的已完成训练会话。 */
    static TrainingSession session(LocalDate date, String title, Exercise exercise, TrainingSet... sets) {
        TrainingSession session = new TrainingSession(date, title);
        session.addRecord(record(exercise, sets));
        return session;
    }

    /** 构造训练记录。 */
    static TrainingRecord record(Exercise exercise, TrainingSet... sets) {
        return new TrainingRecord(exercise, List.of(sets), 0.0, 0.0);
    }

    /** 构造负重动作。 */
    static Exercise exercise(String name, MuscleGroup group) {
        return new Exercise(name, group, ExerciseType.WEIGHTED);
    }

    /** 构造普通组。 */
    static TrainingSet set(double weight, int reps) {
        return new TrainingSet(weight, reps);
    }

    /** 构造热身组（不计入工作组）。 */
    static TrainingSet warmupSet(double weight, int reps) {
        TrainingSet set = new TrainingSet(weight, reps);
        set.setWarmup(true);
        return set;
    }

    /** 构造已跳过的组（不计入工作组）。 */
    static TrainingSet skippedSet(double weight, int reps) {
        TrainingSet set = new TrainingSet(weight, reps);
        set.setState(TrainingSet.STATE_SKIPPED);
        return set;
    }

    /** 构造饮食条目（完整度显式）。 */
    static DietEntry dietEntry(LocalDate date, double calories, String completeness) {
        return DietEntry.newEntry(date, "", "测试食物", calories, 150, 240, 80,
                null, null, completeness, DietEntry.PROVENANCE_MANUAL);
    }

    /** 构造体重测量记录。 */
    static BodyMeasurement body(LocalDate date, double weightKg) {
        BodyMeasurement measurement = new BodyMeasurement(date);
        measurement.setWeight(weightKg);
        return measurement;
    }

    /** 构造当前目标一致的 MacroOverrides。 */
    static MacroOverrides overrides(Double calories, Double protein, Double fat, Double carbs) {
        return new MacroOverrides(calories, protein, fat, carbs);
    }
}
