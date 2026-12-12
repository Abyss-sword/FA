package service;

import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 统计服务：总训练量、肌群分布、强度分布与滚动平均。 */
class StatisticsServiceTest {

    private final StatisticsService statistics = new StatisticsService();

    private static TrainingPlan planWithSessions() {
        TrainingPlan plan = new TrainingPlan("统计测试");
        Exercise squat = new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED);
        Exercise bench = new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED);
        plan.addExercise(squat);
        plan.addExercise(bench);

        TrainingSession first = new TrainingSession(LocalDate.of(2026, 1, 1));
        first.addRecord(new TrainingRecord(squat, 60, 8, 3, 7, 0));
        plan.addSession(first);

        TrainingSession second = new TrainingSession(LocalDate.of(2026, 1, 3));
        second.addRecord(new TrainingRecord(bench, 50, 10, 2, 8, 0));
        plan.addSession(second);
        return plan;
    }

    @Test
    void totalVolumeSumsWeightTimesRepsTimesSets() {
        List<TrainingSession> sessions = planWithSessions().getSessions();
        assertEquals(2440.0, statistics.calculateTotalVolume(sessions), 1e-6);
    }

    @Test
    void muscleGroupVolumeIsSplitByGroup() {
        List<TrainingSession> sessions = planWithSessions().getSessions();
        var byGroup = statistics.calculateMuscleGroupVolume(sessions);

        assertEquals(1440.0, byGroup.get(MuscleGroup.LEGS), 1e-6);
        assertEquals(1000.0, byGroup.get(MuscleGroup.CHEST), 1e-6);
    }

    @Test
    void intensityDistributionCountsEverySession() {
        List<TrainingSession> sessions = planWithSessions().getSessions();
        var distribution = statistics.calculateIntensityDistribution(sessions);

        assertFalse(distribution.isEmpty());
        assertEquals(2, distribution.values().stream().mapToInt(Integer::intValue).sum());
    }

    @Test
    void rollingAverageHasOnePointPerSession() {
        List<TrainingSession> sessions = planWithSessions().getSessions();
        var points = statistics.calculateRollingAverage(sessions);

        assertEquals(sessions.size(), points.size());
        assertTrue(points.get(0).getAverage() >= 0);
    }

    @Test
    void emptyInputIsSafe() {
        assertEquals(0.0, statistics.calculateTotalVolume(List.of()), 1e-6);
        assertEquals(0, statistics.calculateIntensityDistribution(List.of()).values().stream()
                .mapToInt(Integer::intValue).sum());
        assertTrue(statistics.calculateRollingAverage(List.of()).isEmpty());
    }
}
