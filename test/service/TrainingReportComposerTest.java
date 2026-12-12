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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 综合报告：时间范围筛选与板块勾选。 */
class TrainingReportComposerTest {

    private final LanguageManager lang = LanguageManager.getInstance();
    private final PlanScoringService scoring = new PlanScoringService(new VolumeCalculator(),
            new IntensityCalculator(), new FatigueEstimator(),
            new InjuryRiskAnalyzer(new VolumeCalculator(), new IntensityCalculator(), new FatigueEstimator()));

    private static TrainingPlan plan() {
        TrainingPlan plan = new TrainingPlan("报告测试");
        Exercise squat = new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED);
        plan.addExercise(squat);
        for (int i = 0; i < 4; i++) {
            TrainingSession session = new TrainingSession(LocalDate.of(2026, 1, 1).plusDays((long) i * 2));
            session.addRecord(new TrainingRecord(squat, 60, 8, 3, 7, 0));
            plan.addSession(session);
        }
        return plan;
    }

    private String compose(TrainingPlan plan, boolean scoreOnly) {
        TrainingReportComposer.Sections sections = scoreOnly
                ? new TrainingReportComposer.Sections(true, false, false, false, false, false, false)
                : new TrainingReportComposer.Sections(false, false, false, false, false, false, false);
        return TrainingReportComposer.compose(plan, null, null, sections, scoring,
                new FatigueEstimator(),
                new ProgressAnalyzer(new IntensityCalculator(), new FatigueEstimator()),
                new TrainingSuggestionEngine(new VolumeCalculator(), new IntensityCalculator(),
                        new FatigueEstimator(), new ProgressAnalyzer(new IntensityCalculator(), new FatigueEstimator())),
                new InjuryRiskAnalyzer(new VolumeCalculator(), new IntensityCalculator(), new FatigueEstimator()));
    }

    @Test
    void filterKeepsOnlySessionsInsideRange() {
        TrainingPlan filtered = TrainingReportComposer.filter(plan(),
                LocalDate.of(2026, 1, 3), LocalDate.of(2026, 1, 7));

        assertEquals(3, filtered.getSessions().size());
    }

    @Test
    void filterWithNullRangeKeepsEverything() {
        TrainingPlan filtered = TrainingReportComposer.filter(plan(), null, null);
        assertEquals(4, filtered.getSessions().size());
        assertEquals(1, filtered.getExercises().size());
    }

    @Test
    void unselectedSectionsDoNotAppear() {
        String headerOnly = compose(plan(), false);
        assertTrue(headerOnly.contains(lang.getString("analysis.report.title")));
        assertFalse(headerOnly.contains(lang.getString("analysis.section.score")));
    }

    @Test
    void selectedSectionAppears() {
        String withScore = compose(plan(), true);
        assertTrue(withScore.contains(lang.getString("analysis.section.score")));
    }
}
