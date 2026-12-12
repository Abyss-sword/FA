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
import model.TrainingPlanTemplate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import util.StoragePaths;

/** 自定义模板 SQLite 持久化测试。 */
class TemplateStorageTest {

    @TempDir
    static Path tempDir;

    private TemplateStorage storage;

    @BeforeEach
    void setUp() {
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, tempDir.resolve("data").toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        try (var connection = Database.getConnection();
             var statement = connection.createStatement()) {
            statement.executeUpdate("DELETE FROM template_exercise");
            statement.executeUpdate("DELETE FROM template");
        } catch (Exception ignored) {
            // 表由 Database.initialize 创建
        }
        storage = new TemplateStorage();
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    @Test
    @DisplayName("自定义模板写入 SQLite 后可读回，更新覆盖动作列表")
    void savesLoadsUpdatesAndDeletesTemplate() throws Exception {
        TrainingPlanTemplate template = new TrainingPlanTemplate(
                "我的推日", "胸肩三头", TrainingPlanTemplate.TemplateType.CUSTOM);
        template.addExercise(new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        template.addExercise(new Exercise("推举", MuscleGroup.SHOULDERS, ExerciseType.WEIGHTED));
        storage.saveTemplate(template);

        TrainingPlanTemplate loaded = storage.loadTemplate("我的推日");
        assertNotNull(loaded);
        assertEquals(2, loaded.getExercises().size());
        assertEquals(MuscleGroup.CHEST, loaded.getExercises().get(0).getMuscleGroup());
        assertTrue(storage.templateExists("我的推日"));

        template.setExercises(List.of(new Exercise("双杠臂屈伸", MuscleGroup.ARMS, ExerciseType.BODYWEIGHT)));
        storage.saveTemplate(template);
        assertEquals(1, storage.loadTemplate("我的推日").getExercises().size());
        assertEquals(1, storage.loadAllTemplates().size());

        assertTrue(storage.deleteTemplate("我的推日"));
        assertNull(storage.loadTemplate("我的推日"));
        assertFalse(storage.templateExists("我的推日"));
    }
}
