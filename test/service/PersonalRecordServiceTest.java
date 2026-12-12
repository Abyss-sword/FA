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
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PersonalRecordServiceTest {

    private final Exercise squat = new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED);
    private final Exercise pullUp = new Exercise("引体向上", MuscleGroup.BACK, ExerciseType.BODYWEIGHT);

    private TrainingSession session(TrainingPlan plan, LocalDate date, TrainingRecord... records) {
        TrainingSession session = new TrainingSession(date);
        for (TrainingRecord record : records) {
            session.addRecord(record);
        }
        plan.addSession(session);
        return session;
    }

    private TrainingRecord record(Exercise exercise, int weight, int reps) {
        return new TrainingRecord(exercise, List.of(new TrainingSet(weight, reps)), 8.0, 0.0);
    }

    @Test
    void countsWeightedPersonalRecords() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        TrainingSession day1 = session(plan, LocalDate.of(2026, 1, 1),
                record(squat, 100, 5), record(squat, 100, 5));
        TrainingSession day2 = session(plan, LocalDate.of(2026, 1, 2),
                record(squat, 102, 5), record(squat, 105, 3));
        TrainingSession day3 = session(plan, LocalDate.of(2026, 1, 3),
                record(squat, 100, 5));

        Map<TrainingSession, Integer> counts = PersonalRecordService.countBySession(plan);
        assertEquals(1, counts.get(day1));
        assertEquals(2, counts.get(day2));
        assertEquals(0, counts.get(day3));
    }

    @Test
    void countsBodyweightRecordsByReps() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        TrainingSession day1 = session(plan, LocalDate.of(2026, 1, 1), record(pullUp, 0, 8));
        TrainingSession day2 = session(plan, LocalDate.of(2026, 1, 2), record(pullUp, 0, 8));
        TrainingSession day3 = session(plan, LocalDate.of(2026, 1, 3), record(pullUp, 0, 10));

        Map<TrainingSession, Integer> counts = PersonalRecordService.countBySession(plan);
        assertEquals(1, counts.get(day1));
        assertEquals(0, counts.get(day2));
        assertEquals(1, counts.get(day3));
    }

    @Test
    void marksPrSetsForDetailsView() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        TrainingSession day1 = session(plan, LocalDate.of(2026, 1, 1), record(squat, 100, 5));
        TrainingRecord prRecord = record(squat, 110, 3);
        TrainingSession day2 = session(plan, LocalDate.of(2026, 1, 2), prRecord);

        Set<String> keys = PersonalRecordService.prKeys(plan);
        assertTrue(PersonalRecordService.isPr(keys, day1, day1.getRecords().get(0), day1.getRecords().get(0).getSets().get(0)));
        assertTrue(PersonalRecordService.isPr(keys, day2, prRecord, prRecord.getSets().get(0)));
        assertFalse(PersonalRecordService.isPr(keys, day2, day2.getRecords().get(0),
                new TrainingSet(50, 5)));
    }

    @Test
    void countsNewPrsBeforeSaving() {
        TrainingPlan plan = new TrainingPlan("测试计划");
        session(plan, LocalDate.of(2026, 1, 1), record(squat, 100, 5), record(pullUp, 0, 8));

        TrainingRecord squatA = record(squat, 110, 3);
        TrainingRecord squatB = record(squat, 100, 5);
        TrainingRecord pullA = record(pullUp, 0, 7);
        TrainingRecord pullB = record(pullUp, 0, 9);

        int count = PersonalRecordService.countNewPrs(plan, LocalDate.of(2026, 2, 1),
                List.of(squatA, squatB, pullA, pullB));
        assertEquals(2, count, "110kg 与 9 次各记一个 PR");
    }
}
