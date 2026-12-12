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
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TrainingReminderServiceTest {

    private TrainingPlan planWithSession(LocalDate date) {
        TrainingPlan plan = new TrainingPlan("提醒测试");
        Exercise squat = new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED);
        TrainingSession session = new TrainingSession(date);
        session.addRecord(new TrainingRecord(squat, List.of(new TrainingSet(100, 5)), 8, 90));
        plan.addSession(session);
        return plan;
    }

    @Test
    void remindsAfterIntervalDays() {
        LocalDate today = LocalDate.of(2026, 5, 20);
        TrainingPlan old = planWithSession(today.minusDays(10));
        assertTrue(TrainingReminderService.shouldRemind(old, today, 7));
        assertEquals(10, java.time.temporal.ChronoUnit.DAYS.between(today.minusDays(10), today));
    }

    @Test
    void doesNotRemindWhenRecentOrEmpty() {
        LocalDate today = LocalDate.of(2026, 5, 20);
        assertFalse(TrainingReminderService.shouldRemind(planWithSession(today.minusDays(3)), today, 7));
        assertFalse(TrainingReminderService.shouldRemind(new TrainingPlan("空计划"), today, 7));
        assertFalse(TrainingReminderService.shouldRemind(null, today, 7));
    }
}
