package service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;

import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingSession;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 计划评分回归测试。
 *
 * <p>旧实现的第三维度“刺激-疲劳效率 = 强度 /（疲劳/1000）”与负荷成反比，
 * 大重量训练会因疲劳上升而被扣分；现在改为风险安全性（低风险 100 / 中风险 70 / 高风险 40），
 * 方向明确，不再惩罚认真训练大重量的人。
 */
class PlanScoringServiceTest {

    private final PlanScoringService scoring = new PlanScoringService(
            new VolumeCalculator(),
            new IntensityCalculator(),
            new FatigueEstimator(),
            new InjuryRiskAnalyzer(new VolumeCalculator(), new IntensityCalculator(), new FatigueEstimator()));

    private static TrainingPlan plan(String name) {
        TrainingPlan plan = new TrainingPlan(name);
        plan.addExercise(new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED));
        return plan;
    }

    private static void addSession(TrainingPlan plan, LocalDate date, int weight, int reps, int sets, double rpe) {
        TrainingSession session = new TrainingSession(date);
        session.addRecord(new model.TrainingRecord(plan.getExercises().get(0), weight, reps, sets, rpe, 0));
        plan.addSession(session);
    }

    @Test
    @DisplayName("空计划评分 0（界面应提示数据不足而不是展示较差）")
    void emptyPlanScoreIsZero() {
        TrainingPlan empty = plan("空计划");
        assertEquals(0.0, scoring.calculatePlanScore(empty), 1e-9);
        assertEquals(0.0, scoring.calculateSafetyScore(empty), 1e-9);
    }

    @Test
    @DisplayName("风险安全性：低风险计划得分明显高于高风险计划")
    void safetyScoreFollowsRiskLevel() {
        // 平稳训练 10 周：低风险
        TrainingPlan steady = plan("平稳计划");
        LocalDate start = LocalDate.of(2026, 1, 1);
        for (int week = 0; week < 10; week++) {
            addSession(steady, start.plusWeeks(week), 60, 8, 2, 6);
        }
        // 连续高强度 3 周：高风险
        TrainingPlan heavy = plan("高强度计划");
        for (int i = 0; i < 20; i++) {
            addSession(heavy, start.plusWeeks(i), 110, 5, 10, 10);
        }

        assertEquals(100.0, scoring.calculateSafetyScore(steady), 1e-9);
        assertEquals(40.0, scoring.calculateSafetyScore(heavy), 1e-9);
        assertTrue(scoring.calculatePlanScore(steady) > scoring.calculatePlanScore(heavy),
                "平稳低风险计划的综合评分应高于连续高强度高风险计划");
    }

    @Test
    @DisplayName("旧接口 calculateEfficiencyScore 仍然可用，但语义已改为风险安全性")
    void deprecatedEfficiencyDelegatesToSafety() {
        TrainingPlan steady = plan("平稳计划2");
        LocalDate start = LocalDate.of(2026, 1, 1);
        for (int week = 0; week < 10; week++) {
            addSession(steady, start.plusWeeks(week), 60, 8, 2, 6);
        }
        assertEquals(scoring.calculateSafetyScore(steady), scoring.calculateEfficiencyScore(steady), 1e-9);
    }
}
