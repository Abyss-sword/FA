package service;

import model.TrainingPlan;
import org.junit.jupiter.api.Test;
import util.LanguageManager;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlanGeneratorTest {

    @Test
    void generatesWeeklyScheduleFromDefaults() {
        TrainingPlan plan = new TrainingPlan("空计划");
        PlanGenerator.Week week = PlanGenerator.generate(plan,
                PlanGenerator.Goal.MUSCLE_GAIN, 3, PlanGenerator.Experience.INTERMEDIATE);

        assertEquals(3, week.daysPerWeek());
        for (PlanGenerator.Day day : week.days()) {
            assertFalse(day.exercises().isEmpty(), "每天都应有动作");
            for (PlanGenerator.PlanExercise exercise : day.exercises()) {
                assertEquals(3, exercise.sets(), "增肌默认 3 组");
                assertEquals(10, exercise.reps(), "增肌默认 10 次");
                assertEquals(8.0, exercise.rpe(), 1e-9);
            }
        }
    }

    @Test
    void strengthBeginnerHasFewerSetsAndLowReps() {
        PlanGenerator.Week week = PlanGenerator.generate(new TrainingPlan("空计划"),
                PlanGenerator.Goal.STRENGTH, 2, PlanGenerator.Experience.BEGINNER);
        assertEquals(2, week.daysPerWeek());
        for (PlanGenerator.Day day : week.days()) {
            for (PlanGenerator.PlanExercise exercise : day.exercises()) {
                assertEquals(3, exercise.sets(), "初学力量：4-1=3 组");
                assertEquals(5, exercise.reps());
                assertEquals(8.5, exercise.rpe(), 1e-9);
            }
        }
    }

    @Test
    void uniqueExercisesAreDistinctAndMarkdownContainsSchedule() {
        PlanGenerator.Week week = PlanGenerator.generate(new TrainingPlan("空计划"),
                PlanGenerator.Goal.FAT_LOSS, 4, PlanGenerator.Experience.INTERMEDIATE);
        List<model.Exercise> exercises = PlanGenerator.uniqueExercises(week);
        assertFalse(exercises.isEmpty());
        Set<String> names = new HashSet<>();
        for (model.Exercise exercise : exercises) {
            assertTrue(names.add(exercise.getName()), "动作不应重复：" + exercise.getName());
        }

        String markdown = PlanGenerator.toMarkdown(new TrainingPlan("空计划"), week);
        LanguageManager lang = LanguageManager.getInstance();
        assertTrue(markdown.contains(lang.getString("plan.generator.preview.title")));
        assertTrue(markdown.contains(lang.getString("plan.generator.deload.hint")));
        assertFalse(markdown.contains("{0}"), "占位符不应泄漏");
    }
}
