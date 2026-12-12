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
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MuscleRecoveryEstimatorTest {

    private TrainingPlan planWithSession(LocalDate date, MuscleGroup group) {
        TrainingPlan plan = new TrainingPlan("恢复测试");
        Exercise exercise = new Exercise("测试动作", group, ExerciseType.WEIGHTED);
        TrainingSession session = new TrainingSession(date);
        session.addRecord(new TrainingRecord(exercise, List.of(new TrainingSet(50, 10)), 8, 90));
        plan.addSession(session);
        return plan;
    }

    @Test
    void recentlyTrainedMuscleIsNotRecovered() {
        LocalDateTime now = LocalDateTime.of(2026, 5, 1, 12, 0);
        TrainingPlan plan = planWithSession(now.toLocalDate().minusDays(1), MuscleGroup.CHEST);
        List<MuscleRecoveryEstimator.MuscleStatus> statuses = MuscleRecoveryEstimator.status(plan, now);

        MuscleRecoveryEstimator.MuscleStatus chest = statuses.stream()
                .filter(status -> status.group() == MuscleGroup.CHEST).findFirst().orElseThrow();
        assertFalse(chest.recovered(), "24 小时未达到 48 小时恢复阈值");
        assertEquals("recovery.recovering", chest.levelKey());
        assertEquals(36.0, chest.hoursSince(), 0.01, "昨天 00:00 到当天 12:00 共 36 小时");

        MuscleRecoveryEstimator.MuscleStatus legs = statuses.stream()
                .filter(status -> status.group() == MuscleGroup.LEGS).findFirst().orElseThrow();
        assertTrue(legs.recovered());
        assertEquals("recovery.none", legs.levelKey());
    }

    @Test
    void legsNeedLongerRecoveryThanChest() {
        assertEquals(72.0, MuscleRecoveryEstimator.recoveryHours(MuscleGroup.LEGS), 1e-9);
        assertEquals(72.0, MuscleRecoveryEstimator.recoveryHours(MuscleGroup.BACK), 1e-9);
        assertEquals(48.0, MuscleRecoveryEstimator.recoveryHours(MuscleGroup.CHEST), 1e-9);
        assertEquals(48.0, MuscleRecoveryEstimator.recoveryHours(MuscleGroup.ARMS), 1e-9);
    }

    @Test
    void justTrainedMuscleShowsRecentLevel() {
        LocalDateTime now = LocalDateTime.of(2026, 5, 1, 12, 0);
        TrainingPlan plan = planWithSession(now.toLocalDate(), MuscleGroup.LEGS);
        MuscleRecoveryEstimator.MuscleStatus legs = MuscleRecoveryEstimator.status(plan, now).stream()
                .filter(status -> status.group() == MuscleGroup.LEGS).findFirst().orElseThrow();
        assertEquals("recovery.recent", legs.levelKey());
        assertTrue(legs.progress() < 0.5);
    }
}
