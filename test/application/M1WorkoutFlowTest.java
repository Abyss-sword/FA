package application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import application.workout.WorkoutSessionModel;
import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingSession;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import service.PlannedWorkoutStore;
import service.RpeRules;
import storage.Database;
import storage.TrainingSessionStorage;
import util.StoragePaths;

/**
 * M1 纵向切片 E2E（应用层，无 UI）：处方 → 完成/编辑/跳过组 → 草稿恢复 → 幂等保存 → 历史一致。
 *
 * <p>覆盖规范 E2E-01（开始训练，应用层部分）、E2E-02（完成/编辑/跳过→结束→历史一致）、
 * E2E-04（中断恢复草稿后继续完成，已确认组与计时不丢）。合成数据 + 临时 SQLite。
 */
class M1WorkoutFlowTest {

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

    private static TrainingPlan plan(String name) {
        TrainingPlan plan = new TrainingPlan(name);
        plan.addExercise(new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        plan.addExercise(new Exercise("划船", MuscleGroup.BACK, ExerciseType.WEIGHTED));
        return plan;
    }

    private static PlannedWorkoutStore.PlannedWorkout plannedToday(LocalDate date) {
        return new PlannedWorkoutStore.PlannedWorkout(date, "推力", "push", List.of(
                new PlannedWorkoutStore.PlannedExercise("卧推", 3, 8, 8.0, 60),
                new PlannedWorkoutStore.PlannedExercise("划船", 2, 10, 8.0, 50)));
    }

    private static long nextPlanned(WorkoutSessionModel model, String exercise, Set<Long> used) {
        for (WorkoutSessionModel.SetEntry entry : model.entries()) {
            if (entry.isPlanned() && exercise.equals(entry.exerciseName()) && !used.contains(entry.id())) {
                used.add(entry.id());
                return entry.id();
            }
        }
        throw new AssertionError("没有可完成的计划组：" + exercise);
    }

    @Test
    @DisplayName("E2E-01/02/04：计划→完成/编辑/跳过→草稿恢复→幂等保存→历史一致")
    void planToHistoryFlowWithDraftRecoveryAndIdempotentFinish() {
        LocalDate date = LocalDate.of(2026, 11, 29);
        TrainingPlan plan = plan("M1-E2E-" + System.nanoTime());
        WorkoutSessionModel model = WorkoutSessionModel.fromPlan(plan, plannedToday(date), date);
        assertEquals(2, model.actions().size(), "两个动作进入队列");

        Set<Long> used = new HashSet<>();
        long bench1 = nextPlanned(model, "卧推", used);
        model.completeSet(bench1, 60, 10, 2.0, null);
        long bench2 = nextPlanned(model, "卧推", used);
        model.skipSet(bench2);
        long bench3 = nextPlanned(model, "卧推", used);
        model.completeSet(bench3, 62.5, 8, 1.0, 8.5);
        model.editSet(bench3, 62.5, 8, 1.0, 9.0);
        long row1 = nextPlanned(model, "划船", used);
        model.completeSet(row1, 50, 12, null, null);
        model.startRest(90, 1_000_000L);

        String draftKey = "focus:" + plan.getName() + ":" + date;
        TrainingApplicationService service = new TrainingApplicationService();
        long revision = service.saveDraft(draftKey, plan.getName(), model.toDraftPayload());
        assertEquals(1, revision, "首次保存草稿 revision=1");

        // 模拟应用重启：从 DB 草稿恢复模型（E2E-04）
        TrainingApplicationService reopened = new TrainingApplicationService();
        TrainingApplicationService.SessionDraft draft = reopened.loadDraft(draftKey);
        assertNotNull(draft, "草稿必须可恢复");
        WorkoutSessionModel restored = WorkoutSessionModel.fromDraftPayload(plan, draft.payloadJson());
        assertEquals(3, restored.completedSetCount(), "恢复后保留 3 个已完成组");
        assertEquals(3, restored.progress().completedSets());
        assertEquals(1, restored.progress().skippedSets(), "跳过状态也要恢复");
        assertEquals(60, restored.restSecondsRemaining(1_000_000L + 30_000L),
                "休息按结束时刻恢复，30 秒后剩 60 秒");

        TrainingSession session = restored.toTrainingSession(RpeRules.parseSessionOrUnrecorded(""));
        assertEquals(0.0, session.getRecords().get(0).getRpe(), 0.0001, "会话 RPE 未填 = 0 哨兵，不是 8");
        assertNull(session.getRecords().get(0).getSets().get(0).getRpe(), "组级 RPE 未填为 null");
        assertNotNull(session.getClientId(), "会话带稳定 clientId");

        int sessionId = reopened.finishSession(plan, session, draftKey);
        assertTrue(sessionId > 0, "保存返回会话 id");
        assertNull(reopened.loadDraft(draftKey), "保存成功后草稿被删除");

        TrainingSession loaded = new TrainingSessionStorage().loadSession(plan, date);
        assertNotNull(loaded, "历史能读回");
        assertEquals(2, loaded.getRecords().size(), "两个动作的记录");
        int storedSets = loaded.getRecords().stream().mapToInt(record -> record.getSetCount()).sum();
        assertEquals(3, storedSets, "只落已完成组：跳过组不写库");

        // 幂等：同一 clientId 再次 finishSession 不重复入账
        int again = reopened.finishSession(plan, session, draftKey);
        assertEquals(sessionId, again, "同 clientId 返回第一次的 session id");
        TrainingSession afterRetry = new TrainingSessionStorage().loadSession(plan, date);
        assertEquals(3, afterRetry.getRecords().stream().mapToInt(record -> record.getSetCount()).sum(),
                "重复提交不重复写入组");
    }

    @Test
    @DisplayName("E2E-02：编辑与跳过不产生幽灵记录，训练量来自实际完成组")
    void skippedAndPlannedSetsNeverReachPersistence() {
        LocalDate date = LocalDate.of(2026, 11, 28);
        TrainingPlan plan = plan("M1-E2E-skip-" + System.nanoTime());
        WorkoutSessionModel model = WorkoutSessionModel.fromPlan(plan, plannedToday(date), date);
        Set<Long> used = new HashSet<>();
        long bench1 = nextPlanned(model, "卧推", used);
        model.completeSet(bench1, 100, 5, null, 9.0);
        long bench2 = nextPlanned(model, "卧推", used);
        model.skipSet(bench2);
        long bench3 = nextPlanned(model, "卧推", used);
        model.skipSet(bench3);
        TrainingSession session = model.toTrainingSession(8.0);
        TrainingSessionStorage storage = new TrainingSessionStorage();
        storage.saveSession(plan, session);
        TrainingSession loaded = storage.loadSession(plan, date);
        assertNotNull(loaded);
        assertEquals(1, loaded.getRecords().size());
        assertEquals(1, loaded.getRecords().get(0).getSetCount(), "2 个跳过组不写入");
        assertEquals(500.0, loaded.getTotalVolume(), 0.0001, "训练量只算已完成组");
    }
}