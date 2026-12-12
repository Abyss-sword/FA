package storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;

import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import util.StoragePaths;

/** 训练计划定义（动作列表）SQLite 持久化测试。 */
class PlanDefinitionStorageTest {

    @TempDir
    static Path tempDir;

    private DatabaseTrainingPlanStorage storage;

    @BeforeEach
    void setUp() {
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, tempDir.resolve("data").toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        try (var connection = Database.getConnection();
             var statement = connection.createStatement()) {
            statement.executeUpdate("DELETE FROM plan_set");
            statement.executeUpdate("DELETE FROM plan_exercise");
            statement.executeUpdate("DELETE FROM training_plan");
        } catch (Exception ignored) {
            // 表不存在时由 Database.initialize 创建
        }
        storage = new DatabaseTrainingPlanStorage();
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    @Test
    @DisplayName("计划定义写入 SQLite 后可完整读回动作顺序、肌群、类型")
    void savesAndLoadsPlanDefinition() {
        TrainingPlan plan = new TrainingPlan("数据库计划");
        plan.addExercise(new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        plan.addExercise(new Exercise("引体向上", MuscleGroup.BACK, ExerciseType.BODYWEIGHT));

        storage.savePlanDefinition(plan);
        TrainingPlan loaded = storage.loadPlanDefinition("数据库计划");

        assertNotNull(loaded);
        assertEquals(2, loaded.getExercises().size());
        assertEquals("卧推", loaded.getExercises().get(0).getName());
        assertEquals(MuscleGroup.CHEST, loaded.getExercises().get(0).getMuscleGroup());
        assertEquals(ExerciseType.WEIGHTED, loaded.getExercises().get(0).getExerciseType());
        assertEquals("引体向上", loaded.getExercises().get(1).getName());
        assertEquals(ExerciseType.BODYWEIGHT, loaded.getExercises().get(1).getExerciseType());
    }

    @Test
    @DisplayName("计划组数据写入 SQLite：热身、RPE、RIR、休息和失败标记可回读")
    void savesPlannedSetDetails() {
        TrainingPlan plan = new TrainingPlan("组数据计划");
        plan.addExercise(new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        TrainingSet warmup = new TrainingSet(20, 12);
        warmup.setWarmup(true);
        TrainingSet work = new TrainingSet(60, 8);
        work.setRpe(8.0);
        work.setRir(2.0);
        work.setRestSeconds(90);
        plan.setPlannedSets("卧推", List.of(warmup, work));

        storage.savePlanDefinition(plan);
        TrainingPlan loaded = storage.loadPlanDefinition("组数据计划");

        assertNotNull(loaded);
        List<TrainingSet> sets = loaded.getPlannedSets("卧推");
        assertEquals(2, sets.size());
        assertTrue(sets.get(0).isWarmup());
        assertEquals(60, sets.get(1).getWeight(), 1e-9);
        assertEquals(8.0, sets.get(1).getRpe(), 1e-9);
        assertEquals(2.0, sets.get(1).getRir(), 1e-9);
        assertEquals(90, sets.get(1).getRestSeconds());
        assertFalse(sets.get(1).isFailed());
    }

    @Test
    @DisplayName("更新计划定义会替换旧动作而不是重复追加")
    void updatesPlanDefinition() {
        TrainingPlan plan = new TrainingPlan("更新计划");
        plan.addExercise(new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED));
        storage.savePlanDefinition(plan);

        plan.clearExercises();
        plan.addExercise(new Exercise("腿举", MuscleGroup.LEGS, ExerciseType.WEIGHTED));
        storage.savePlanDefinition(plan);

        List<Exercise> exercises = storage.loadPlanDefinition("更新计划").getExercises();
        assertEquals(1, exercises.size());
        assertEquals("腿举", exercises.get(0).getName());
    }

    @Test
    @DisplayName("未知计划没有定义时返回 null，便于回退旧计划文件")
    void missingPlanReturnsNull() {
        assertNull(storage.loadPlanDefinition("不存在"));
        assertFalse(storage.planExists("不存在"));
        assertTrue(storage.getAllPlanNames().isEmpty());
    }
}
