package storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import util.StoragePaths;

/** 小数重量（如 2.5kg）在数据库与计划文件中的持久化测试。 */
class DecimalWeightPersistenceTest {

    @TempDir
    static Path tempDir;

    @BeforeAll
    static void setUp() {
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, tempDir.resolve("data").toString());
        StoragePaths.resetForTesting();
        // 必须同时重置 Database 的 initialized 标记，否则前一个测试类切换数据目录后本类会连到空库。
        Database.resetForTesting();
        Database.initialize();
    }

    @AfterAll
    static void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
    }

    private static TrainingPlan samplePlan() {
        TrainingPlan plan = new TrainingPlan("小数重量计划");
        Exercise bench = new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED);
        plan.addExercise(bench);
        TrainingSession session = new TrainingSession(LocalDate.of(2026, 11, 8));
        session.addRecord(new TrainingRecord(bench,
                List.of(new TrainingSet(62.5, 8), new TrainingSet(65.0, 6)), 8, 0));
        plan.addSession(session);
        return plan;
    }

    @Test
    @DisplayName("数据库保存/加载 2.5kg 重量不丢失")
    void databaseKeepsDecimalWeight() {
        TrainingPlan plan = samplePlan();
        TrainingSession session = plan.getSessions().get(0);
        new TrainingSessionStorage().saveSession(plan, session);

        TrainingPlan fresh = new TrainingPlan(plan.getName());
        fresh.addExercise(new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        TrainingSession loaded = new TrainingSessionStorage().loadSession(fresh, session.getDate());
        assertNotNull(loaded);
        assertEquals(62.5, loaded.getRecords().get(0).getSets().get(0).getWeight(), 1e-9);
        assertEquals(65.0, loaded.getRecords().get(0).getSets().get(1).getWeight(), 1e-9);
    }

    @Test
    @DisplayName("训练计划文件序列化保留小数重量")
    void planFileKeepsDecimalWeight() throws Exception {
        TrainingPlan plan = samplePlan();
        String file = tempDir.resolve("decimal-plans.dat").toString();
        FileTrainingPlanStorage storage = new FileTrainingPlanStorage(file);
        storage.savePlan(plan.getName(), plan);

        TrainingPlan loaded = storage.loadPlan(plan.getName());
        assertNotNull(loaded);
        TrainingSet set = loaded.getSessions().get(0).getRecords().get(0).getSets().get(0);
        assertEquals(62.5, set.getWeight(), 1e-9);
    }
}
