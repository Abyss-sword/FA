package service;

import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import org.junit.jupiter.api.Test;
import util.LanguageManager;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

class SmartCoachServiceTest {

    private SmartCoachService coach() {
        VolumeCalculator volumeCalculator = new VolumeCalculator();
        IntensityCalculator intensityCalculator = new IntensityCalculator();
        FatigueEstimator fatigueEstimator = new FatigueEstimator();
        InjuryRiskAnalyzer riskAnalyzer = new InjuryRiskAnalyzer(volumeCalculator, intensityCalculator, fatigueEstimator);
        ProgressAnalyzer progressAnalyzer = new ProgressAnalyzer(intensityCalculator, fatigueEstimator);
        PlanScoringService scoringService = new PlanScoringService(
                volumeCalculator, intensityCalculator, fatigueEstimator, riskAnalyzer);
        return new SmartCoachService(scoringService, progressAnalyzer, fatigueEstimator, riskAnalyzer);
    }

    private TrainingSession addSession(TrainingPlan plan, LocalDate date, Exercise exercise, int weight, int reps, double rpe) {
        TrainingSession session = new TrainingSession(date);
        session.addRecord(new TrainingRecord(exercise, List.of(new model.TrainingSet(weight, reps)), rpe, 90));
        plan.addSession(session);
        return session;
    }

    @Test
    void generatesSummaryWithKeyMetricsAndSuggestions() {
        LanguageManager lang = LanguageManager.getInstance();
        TrainingPlan plan = new TrainingPlan("测试计划");
        Exercise squat = new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED);
        Exercise bench = new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED);
        addSession(plan, LocalDate.now().minusDays(1), squat, 100, 5, 8);
        addSession(plan, LocalDate.now().minusDays(3), bench, 80, 8, 8);

        String text = coach().generateWeeklySummary(plan);

        assertTrue(text.contains(lang.getString("smart.weekly.title")), "应包含标题");
        assertTrue(text.contains(lang.getString("smart.weekly.section.data")), "应包含关键数据");
        assertTrue(text.contains(lang.getString("smart.weekly.sessions").substring(0, 2)), "应包含训练次数");
        assertTrue(text.contains(lang.getString("smart.weekly.section.suggestions")), "应包含建议");
        assertTrue(!text.contains("smart.weekly."), "不应泄漏未替换的 i18n key");
    }

    @Test
    void reportsNoDataWhenLastWeekEmpty() {
        LanguageManager lang = LanguageManager.getInstance();
        TrainingPlan plan = new TrainingPlan("测试计划");
        Exercise squat = new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED);
        addSession(plan, LocalDate.now().minusDays(30), squat, 100, 5, 8);

        String text = coach().generateWeeklySummary(plan);

        assertTrue(text.contains(lang.getString("smart.weekly.no.data")), "无数据时应提示");
        assertTrue(text.contains(lang.getString("smart.weekly.last.session").substring(0, 2)), "应包含上次训练时间");
    }
}
