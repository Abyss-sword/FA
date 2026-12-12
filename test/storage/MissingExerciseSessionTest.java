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

/** 回归测试：动作库缺失时不得丢弃历史训练记录。 */
class MissingExerciseSessionTest {

    @TempDir
    static Path tempDir;

    @BeforeAll
    static void setUp() {
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, tempDir.resolve("data").toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
    }

    @AfterAll
    static void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
    }

    @Test
    @DisplayName("加载历史记录时若动作缺失，创建占位动作并保留记录")
    void keepsRecordWhenExerciseMissing() {
        String planName = "缺动作计划";
        LocalDate date = LocalDate.of(2026, 11, 7);
        Exercise custom = new Exercise("自定义动作", MuscleGroup.OTHERS, ExerciseType.BODYWEIGHT);
        TrainingPlan savedPlan = new TrainingPlan(planName);
        savedPlan.addExercise(custom);
        TrainingSession session = new TrainingSession(date);
        session.addRecord(new TrainingRecord(custom, List.of(new TrainingSet(0, 12)), 8, 0));
        savedPlan.addSession(session);
        new TrainingSessionStorage().saveSession(savedPlan, session);

        TrainingPlan freshPlan = new TrainingPlan(planName);
        TrainingSession loaded = new TrainingSessionStorage().loadSession(freshPlan, date);

        assertNotNull(loaded, "应加载到训练会话");
        assertEquals(1, loaded.getRecords().size(), "动作缺失时记录不应被跳过");
        assertNotNull(freshPlan.getExerciseByName("自定义动作"), "应补回占位动作");
    }
}
