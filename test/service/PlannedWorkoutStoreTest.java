package service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.List;

import model.TrainingPlan;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.Database;
import storage.MemoryTrainingPlanStorage;
import util.StoragePaths;

import java.nio.file.Path;

/** 训练日程持久化测试。 */
class PlannedWorkoutStoreTest {

    @TempDir
    static Path tempDir;

    private TrainingPlan plan;

    @BeforeEach
    void setUp() {
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, tempDir.resolve("data").toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        plan = new MemoryTrainingPlanStorage().getDemoPlan();
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
    }

    @Test
    @DisplayName("周计划绑定日期后可读取并保留动作/组次/RPE")
    void savesAndLoadsSchedule() {
        PlanGenerator.Week week = PlanGenerator.generate(plan, PlanGenerator.Goal.MUSCLE_GAIN,
                3, PlanGenerator.Experience.BEGINNER);
        LocalDate start = LocalDate.of(2026, 11, 8);
        PlannedWorkoutStore.save(plan.getName(), week, start);

        List<PlannedWorkoutStore.PlannedWorkout> loaded = PlannedWorkoutStore.load(plan);
        assertEquals(3, loaded.size());
        assertEquals(start, loaded.get(0).date());
        assertEquals(start.plusDays(2), loaded.get(2).date());
        assertTrue(loaded.get(0).exercises().size() > 0);
        assertEquals(week.days().get(0).exercises().get(0).name(),
                loaded.get(0).exercises().get(0).name());
        assertTrue(PlannedWorkoutStore.onDate(plan.getName(), start.plusDays(1)).isPresent());

        PlannedWorkoutStore.save(plan.getName(), List.of(new PlannedWorkoutStore.PlannedWorkout(
                start, "push", List.of(new PlannedWorkoutStore.PlannedExercise("卧推", 3, 8, 8, 60)))));
        PlannedWorkoutStore.PlannedWorkout weightWorkout =
                PlannedWorkoutStore.load(plan).get(0);
        assertEquals(60, weightWorkout.exercises().get(0).weight(), 0.001);
    }
}
