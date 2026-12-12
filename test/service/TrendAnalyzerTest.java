package service;

import model.BodyMeasurement;
import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import org.junit.jupiter.api.Test;
import util.LanguageManager;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TrendAnalyzerTest {

    private TrainingSession sessionWith(LocalDate date, Exercise exercise, int weight, int reps) {
        TrainingSession session = new TrainingSession(date);
        session.addRecord(new TrainingRecord(exercise, List.of(new TrainingSet(weight, reps)), 8, 90));
        return session;
    }

    @Test
    void e1rmTrendUsesBestSetPerSession() {
        TrainingPlan plan = new TrainingPlan("趋势计划");
        Exercise squat = new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED);
        plan.addSession(sessionWith(LocalDate.of(2026, 1, 1), squat, 100, 5));
        plan.addSession(sessionWith(LocalDate.of(2026, 1, 8), squat, 110, 5));

        Map<String, List<TrendAnalyzer.E1rmPoint>> trends = TrendAnalyzer.e1rmTrends(plan);
        assertEquals(1, trends.size());
        List<TrendAnalyzer.E1rmPoint> points = trends.get("深蹲");
        assertEquals(2, points.size());
        assertEquals(100 * (1 + 5 / 30.0), points.get(0).value(), 1e-9);
        assertEquals(110 * (1 + 5 / 30.0), points.get(1).value(), 1e-9);
        assertTrue(points.get(1).value() > points.get(0).value());
    }

    @Test
    void bodyTrendCollectsWeightAndFatInDateOrder() {
        TrainingPlan plan = new TrainingPlan("趋势计划");
        BodyMeasurement first = new BodyMeasurement(LocalDate.of(2026, 1, 1));
        first.setWeight(80.0);
        first.setBodyFatPercentage(20.0);
        BodyMeasurement second = new BodyMeasurement(LocalDate.of(2026, 2, 1));
        second.setWeight(78.5);
        second.setBodyFatPercentage(18.5);
        plan.getBodyDataManager().addMeasurement(first);
        plan.getBodyDataManager().addMeasurement(second);

        List<TrendAnalyzer.BodyPoint> points = TrendAnalyzer.bodyTrend(plan);
        assertEquals(2, points.size());
        assertEquals(80.0, points.get(0).weight(), 1e-9);
        assertEquals(78.5, points.get(1).weight(), 1e-9);
    }

    @Test
    void markdownContainsSectionsAndNoPlaceholderLeak() {
        TrainingPlan plan = new TrainingPlan("趋势计划");
        Exercise squat = new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED);
        plan.addSession(sessionWith(LocalDate.of(2026, 1, 1), squat, 100, 5));
        BodyMeasurement body = new BodyMeasurement(LocalDate.of(2026, 1, 1));
        body.setWeight(80.0);
        body.setBodyFatPercentage(20.0);
        plan.getBodyDataManager().addMeasurement(body);

        String markdown = TrendAnalyzer.toMarkdown(plan);
        LanguageManager lang = LanguageManager.getInstance();
        assertTrue(markdown.contains(lang.getString("trend.section.e1rm")));
        assertTrue(markdown.contains(lang.getString("trend.section.body")));
        assertTrue(markdown.contains("深蹲"));
        assertTrue(markdown.contains("体重"));
        assertFalse(markdown.contains("{0}"), "占位符不应泄漏");
    }
}
