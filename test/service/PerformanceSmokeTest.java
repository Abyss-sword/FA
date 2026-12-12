package service;

import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 性能冒烟：在包含数千组记录的计划上跑核心分析，确保不会出现明显卡顿。
 * 只做宽松阈值断言，避免不同机器上的偶发抖动。
 */
class PerformanceSmokeTest {

    private TrainingPlan largePlan(int sessions) {
        TrainingPlan plan = new TrainingPlan("性能测试");
        Exercise squat = new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED);
        Exercise bench = new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED);
        Exercise row = new Exercise("划船", MuscleGroup.BACK, ExerciseType.WEIGHTED);
        plan.addExercise(squat);
        plan.addExercise(bench);
        plan.addExercise(row);
        for (int i = 0; i < sessions; i++) {
            TrainingSession session = new TrainingSession(LocalDate.of(2023, 1, 1).plusDays(i));
            for (Exercise exercise : List.of(squat, bench, row)) {
                List<TrainingSet> sets = new ArrayList<>();
                sets.add(new TrainingSet(80 + (i % 20), 8));
                sets.add(new TrainingSet(80 + (i % 20), 8));
                sets.add(new TrainingSet(80 + (i % 20), 8));
                session.addRecord(new TrainingRecord(exercise, sets, 8, 90));
            }
            plan.addSession(session);
        }
        return plan;
    }

    @Test
    void trendAndWeeklySummaryStayFastOnLargePlan() {
        TrainingPlan plan = largePlan(500);
        long start = System.nanoTime();

        TrendAnalyzer.e1rmTrends(plan);
        TrendAnalyzer.toMarkdown(plan);
        SmartCoachService coach = new SmartCoachService(
                new PlanScoringService(new VolumeCalculator(), new IntensityCalculator(), new FatigueEstimator(),
                        new InjuryRiskAnalyzer(new VolumeCalculator(), new IntensityCalculator(), new FatigueEstimator())),
                new ProgressAnalyzer(new IntensityCalculator(), new FatigueEstimator()),
                new FatigueEstimator(),
                new InjuryRiskAnalyzer(new VolumeCalculator(), new IntensityCalculator(), new FatigueEstimator()));
        coach.generateWeeklySummary(plan);

        long elapsedMs = (System.nanoTime() - start) / 1_000_000;
        assertTrue(elapsedMs < 5000, "核心分析耗时过长：" + elapsedMs + "ms");
        System.out.println("PerformanceSmokeTest: 500 次训练/4500 组 → " + elapsedMs + " ms");
    }
}
