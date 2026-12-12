package ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.Database;
import storage.DatabaseTrainingPlanStorage;
import storage.TrainingSessionStorage;
import util.LanguageManager;
import util.StoragePaths;

/**
 * 旧 Agent 训练记录路径的身份规则：只追加同日自由会话，重复调用不按日期新建/合并。
 */
class MainViewAgentActionsIdentityTest {

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() throws Exception {
        Path data = tempDir.resolve("data");
        Files.createDirectories(data);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, data.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        LanguageManager.resetForTesting();
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        LanguageManager.resetForTesting();
    }

    private static MainViewAgentActions newActions(TrainingPlan plan) {
        return new MainViewAgentActions(plan, new DatabaseTrainingPlanStorage(),
                new TrainingSessionStorage(), LanguageManager.getInstance(),
                () -> { }, () -> { }, () -> { }, feature -> { });
    }

    private static TrainingSession freeSession(List<TrainingSession> sessions) {
        return sessions.stream()
                .filter(session -> session.getSourceWorkoutUuid() == null
                        || session.getSourceWorkoutUuid().isBlank())
                .findFirst()
                .orElse(null);
    }

    @Test
    @DisplayName("recordTraining 只追加同日自由会话，专业日程会话保持隔离且重复调用不建重复会话")
    void appendsToFreeSessionWithoutDuplicating() {
        LocalDate date = LocalDate.of(2026, 12, 5);
        TrainingPlan plan = new TrainingPlan("身份化计划");
        plan.addExercise(new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        plan.addExercise(new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED));

        TrainingSession scheduled = new TrainingSession(date, "专业日程");
        scheduled.setSourceWorkoutUuid("schedule-uuid-1");
        scheduled.setSourcePrescriptionRevision(2);
        scheduled.addRecord(new TrainingRecord(plan.getExerciseByName("卧推"), 80, 5, 2, 8, 0));
        plan.addSession(scheduled);
        new TrainingSessionStorage().saveSession(plan, scheduled);

        MainViewAgentActions actions = newActions(plan);
        assertNotNull(actions.recordTraining(date, "卧推", List.of(new TrainingSet(60, 8)), 8));

        List<TrainingSession> onDate = plan.getSessionsByDate(date);
        assertEquals(2, onDate.size(), "应新增一条自由会话而不是并入专业会话");
        TrainingSession free = freeSession(onDate);
        assertNotNull(free, "自由会话必须存在");
        assertNull(free.getSourceWorkoutUuid());
        assertNotNull(free.getClientId(), "新建自由会话必须带稳定 clientId");
        assertEquals(1, scheduled.getRecords().size(), "专业日程会话不得被写入");
        assertEquals(1, free.getRecords().size());
        assertEquals("卧推", free.getRecords().get(0).getExercise().getName());

        String clientId = free.getClientId();
        List<TrainingSession> persisted = new TrainingSessionStorage().loadSessions(plan, date);
        assertEquals(2, persisted.size(), "数据库应保留两条不同来源会话");
        TrainingSession persistedFree = freeSession(persisted);
        assertNotNull(persistedFree);
        assertEquals(clientId, persistedFree.getClientId());

        // 第二次记录：应命中已有自由会话原位更新，而不是再新建一条。
        assertNotNull(actions.recordTraining(date, "深蹲", List.of(new TrainingSet(100, 5)), 8));
        assertEquals(2, plan.getSessionsByDate(date).size(), "重复调用不得新建重复会话");
        assertEquals(clientId, free.getClientId());
        assertEquals(2, free.getRecords().size());
        assertEquals(1, scheduled.getRecords().size(), "专业日程会话仍不得被写入");

        List<TrainingSession> persistedAfter = new TrainingSessionStorage().loadSessions(plan, date);
        assertEquals(2, persistedAfter.size());
        TrainingSession persistedFreeAfter = freeSession(persistedAfter);
        assertNotNull(persistedFreeAfter);
        assertEquals(2, persistedFreeAfter.getRecords().size());
        assertEquals("深蹲", persistedFreeAfter.getRecords().get(1).getExercise().getName());
    }

    @Test
    @DisplayName("自由会话缺少持久身份时记录回滚且不影响专业会话")
    void rollsBackRecordWhenFreeSessionHasNoIdentity() {
        LocalDate date = LocalDate.of(2026, 12, 6);
        TrainingPlan plan = new TrainingPlan("无身份回滚计划");
        plan.addExercise(new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED));

        TrainingSession scheduled = new TrainingSession(date, "专业日程");
        scheduled.setSourceWorkoutUuid("schedule-uuid-2");
        scheduled.setSourcePrescriptionRevision(1);
        scheduled.addRecord(new TrainingRecord(plan.getExerciseByName("卧推"), 70, 6, 2, 8, 0));
        plan.addSession(scheduled);
        new TrainingSessionStorage().saveSession(plan, scheduled);

        // 旧内存会话没有 uuid/clientId：无法按身份定位，必须整条回滚而不是按日期覆盖。
        TrainingSession legacyFree = new TrainingSession(date, "历史自由会话");
        plan.addSession(legacyFree);

        MainViewAgentActions actions = newActions(plan);
        String message = actions.recordTraining(date, "卧推", List.of(new TrainingSet(60, 8)), 8);

        assertTrue(message.contains(LanguageManager.getInstance().getString("ai.chat.agent.failed")),
                "失败时应返回本地化失败前缀：" + message);
        assertEquals(0, legacyFree.getRecords().size(), "失败必须回滚本次新增记录");
        assertEquals(1, scheduled.getRecords().size(), "专业日程会话不得被写入");
        assertEquals(1, new TrainingSessionStorage().loadSessions(plan, date).size(),
                "数据库仍只有原专业会话");
    }
}
