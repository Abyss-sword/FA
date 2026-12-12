package storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import domain.exercise.ExerciseRecord;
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
import storage.migration.MigrationVerifier;
import util.StoragePaths;

/**
 * M2 修复：新写入的训练计划/记录必须接线稳定 exercise_id（不再是只回填历史行）。
 */
class ExerciseIdWiringTest {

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
        Database.resetForTesting();
    }

    private static String exerciseIdInPlan(String planName, String exerciseName) {
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     "SELECT e.exercise_id FROM plan_exercise e JOIN training_plan p ON p.id = e.plan_id"
                             + " WHERE p.name = ? AND e.name = ?")) {
            ps.setString(1, planName);
            ps.setString(2, exerciseName);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private static String exerciseIdInRecord(String planName, String exerciseName) {
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     "SELECT r.exercise_id FROM training_record r"
                             + " JOIN training_session s ON s.id = r.session_id"
                             + " JOIN training_plan p ON p.id = s.plan_id"
                             + " WHERE p.name = ? AND r.exercise_name = ?")) {
            ps.setString(1, planName);
            ps.setString(2, exerciseName);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private static ExerciseRecord customRecord(String name) {
        return new ExerciseStorage().all().stream()
                .filter(record -> name.equals(record.nameZh()))
                .findFirst().orElse(null);
    }

    @Test
    @DisplayName("新写入计划/训练记录都带 exercise_id；未知动作注册确定性 USER 动作且可重复保存")
    void newWritesCarryStableExerciseIds() {
        ExerciseRecord known = new ExerciseStorage().all().get(0);
        String customName = "M2接线自定义动作-" + System.nanoTime();
        TrainingPlan plan = new TrainingPlan("M2动作接线-" + System.nanoTime());
        plan.addExercise(new Exercise(known.nameZh(), known.primaryMuscles().isEmpty()
                ? MuscleGroup.OTHERS : known.primaryMuscles().get(0), ExerciseType.WEIGHTED));
        plan.addExercise(new Exercise(customName, MuscleGroup.OTHERS, ExerciseType.WEIGHTED));

        DatabaseTrainingPlanStorage planStorage = new DatabaseTrainingPlanStorage();
        planStorage.savePlanDefinition(plan);
        assertEquals(known.exerciseId(), exerciseIdInPlan(plan.getName(), known.nameZh()),
                "已知动作应映射到内置 exercise_id");
        String customId = exerciseIdInPlan(plan.getName(), customName);
        assertNotNull(customId, "未知动作也必须注册自定义 exercise_id（不能留 NULL）");
        assertEquals(domain.exercise.ExerciseIds.customId(customName), customId,
                "未知动作应使用确定性 USER 自定义 ID：" + customId);
        assertTrue(domain.exercise.ExerciseIds.isDeterministic(customId),
                "自定义 ID 也应是确定性 UUID：" + customId);
        ExerciseRecord custom = customRecord(customName);
        assertNotNull(custom, "应创建自定义动作行");
        assertTrue(custom.customFlag(), "自定义动作 custom_flag=1");

        // 再次保存：确定性 ID 不漂移、不重复建行
        planStorage.savePlanDefinition(plan);
        assertEquals(customId, exerciseIdInPlan(plan.getName(), customName));
        assertEquals(1, new ExerciseStorage().search(customName, 10).size(), "同名自定义动作只应有一行");

        // 训练记录同样接线
        TrainingSession session = new TrainingSession(LocalDate.now());
        List<TrainingSet> sets = new ArrayList<>();
        sets.add(new TrainingSet(20, 10));
        session.addRecord(new TrainingRecord(new Exercise(customName, MuscleGroup.OTHERS,
                ExerciseType.WEIGHTED), sets, 8, 0));
        TrainingSessionStorage sessionStorage = new TrainingSessionStorage();
        sessionStorage.saveSession(plan, session);
        assertEquals(customId, exerciseIdInRecord(plan.getName(), customName),
                "训练记录应写入同一自定义 exercise_id");

        // 迁移校验器不应把新写入视为未映射
        try (Connection connection = Database.getConnection()) {
            List<String> problems = MigrationVerifier.verify(connection);
            assertTrue(problems.isEmpty(), "迁移校验应通过：" + problems);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
        assertFalse(new ExerciseStorage().findByName(customName).isEmpty());
    }
}