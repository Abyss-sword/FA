package service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;

import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 强度计算口径回归测试。
 *
 * <p>旧实现 {@code percent1RM = weight / (weight × (1 + reps/30))} 会把重量约掉，
 * 40kg 与 100kg 做同样的次数/RPE 得到完全相同的强度。这里的用例用于锁定“重量必须影响强度”。
 */
class IntensityCalculatorTest {

    private final IntensityCalculator calculator = new IntensityCalculator();

    private static TrainingSession addSession(TrainingPlan plan, Exercise exercise, LocalDate date,
                                              int weight, int reps, int sets, double rpe) {
        TrainingSession session = new TrainingSession(date);
        session.addRecord(new TrainingRecord(exercise, weight, reps, sets, rpe, 0));
        plan.addSession(session);
        return session;
    }

    @Test
    @DisplayName("estimate1RM 使用 Epley 公式")
    void estimateOneRepMax() {
        assertEquals(100 * (1 + 10 / 30.0), calculator.estimate1RM(100, 10), 1e-9);
        assertEquals(0.0, calculator.estimate1RM(0, 10), 1e-9);
        assertEquals(0.0, calculator.estimate1RM(100, 0), 1e-9);
    }

    @Test
    @DisplayName("建立历史 1RM 后，不同重量 → 强度不同且随重量单调")
    void weightMustAffectIntensity() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        Exercise bench = new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED);
        plan.addExercise(bench);
        // 先用 220kg×1 建立参考 1RM≈227.33kg（高于后续 10 次组估算的 e1RM，保证参考值稳定）
        addSession(plan, bench, LocalDate.of(2026, 1, 1), 220, 1, 1, 9);
        TrainingSession light = addSession(plan, bench, LocalDate.of(2026, 1, 3), 120, 10, 1, 8);
        TrainingSession heavy = addSession(plan, bench, LocalDate.of(2026, 1, 5), 160, 10, 1, 8);

        double lightIntensity = calculator.calculateSessionIntensity(plan, light);
        double heavyIntensity = calculator.calculateSessionIntensity(plan, heavy);
        double reference = 220 * (1 + 1 / 30.0);
        double rpeFactor = calculator.getRpeAdjustmentFactor(8);

        assertTrue(heavyIntensity > lightIntensity,
                "建立 1RM 基准后 160kg×10 的强度应高于 120kg×10");
        assertEquals(160 / reference * rpeFactor, heavyIntensity, 1e-9);
        assertEquals(120 / reference * rpeFactor, lightIntensity, 1e-9);
    }

    @Test
    @DisplayName("同一动作历史最佳 1RM 作为相对负荷分母")
    void relativeLoadUsesHistoricalReference() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        Exercise squat = new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED);
        plan.addExercise(squat);
        // 先建立历史最佳：100kg×10 → e1RM≈133.33
        addSession(plan, squat, LocalDate.of(2026, 1, 1), 100, 10, 1, 8);
        // 后续 80kg×10 = 历史最佳的 60%
        TrainingSession session = addSession(plan, squat, LocalDate.of(2026, 1, 2), 80, 10, 1, 8);

        double intensity = calculator.calculateSessionIntensity(plan, session);
        assertEquals(0.60 * calculator.getRpeAdjustmentFactor(8), intensity, 1e-9);
    }

    @Test
    @DisplayName("同一参考 1RM 下，训练重量越高 → 计划平均强度越高")
    void planIntensityReflectsLoad() {
        // 两个计划都先用 100kg×5 建立参考 1RM，再分别用 60kg×5 / 90kg×5 训练
        TrainingPlan lightPlan = new TrainingPlan("轻负荷计划");
        Exercise bench = new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED);
        lightPlan.addExercise(bench);
        addSession(lightPlan, bench, LocalDate.of(2026, 1, 1), 100, 5, 3, 8);
        addSession(lightPlan, bench, LocalDate.of(2026, 1, 3), 60, 5, 3, 8);

        TrainingPlan heavyPlan = new TrainingPlan("重负荷计划");
        Exercise bench2 = new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED);
        heavyPlan.addExercise(bench2);
        addSession(heavyPlan, bench2, LocalDate.of(2026, 1, 1), 100, 5, 3, 8);
        addSession(heavyPlan, bench2, LocalDate.of(2026, 1, 3), 90, 5, 3, 8);

        assertTrue(calculator.calculateAveragePlanIntensity(heavyPlan)
                        > calculator.calculateAveragePlanIntensity(lightPlan),
                "同一参考 1RM 下第二周 90kg 的计划平均强度应高于 60kg 的计划");
    }

    @Test
    @DisplayName("单组强度 = 相对负荷 × RPE 因子；参考 1RM 缺失时退化为本组 e1RM")
    void setIntensityFormula() {
        double rpeFactor = calculator.getRpeAdjustmentFactor(8);
        assertEquals(0.75 * rpeFactor, calculator.calculateSetIntensity(150, 5, 8, 200.0), 1e-9);
        // 没有参考 1RM 时退化为本组估算 1RM：150 / (150 × (1 + 5/30)) = 150 / 175
        assertEquals(150 / 175.0 * rpeFactor, calculator.calculateSetIntensity(150, 5, 8, 0.0), 1e-9);
        assertEquals(0.0, calculator.calculateSetIntensity(0, 5, 8, 200.0), 1e-9);
    }

    @Test
    @DisplayName("自重/零重量组不参与强度计算")
    void bodyweightIgnored() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        Exercise pullUp = new Exercise("引体向上", MuscleGroup.BACK, ExerciseType.BODYWEIGHT);
        plan.addExercise(pullUp);
        TrainingSession session = addSession(plan, pullUp, LocalDate.of(2026, 1, 1), 0, 10, 3, 9);

        assertEquals(0.0, calculator.calculateSessionIntensity(plan, session), 1e-9);
        assertEquals(0.0, calculator.calculateAveragePlanIntensity(plan), 1e-9);
    }

    @Test
    @DisplayName("空计划强度为 0，等级为轻")
    void emptyPlan() {
        TrainingPlan plan = new TrainingPlan("空计划");
        assertEquals(0.0, calculator.calculateAveragePlanIntensity(plan), 1e-9);
        assertEquals(model.IntensityZone.LIGHT, calculator.calculatePlanIntensity(plan));
    }
}
