package application.workout;

import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import org.junit.jupiter.api.Test;
import service.PlannedWorkoutStore;
import service.RpeRules;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * M1-05 专注训练纯模型回归测试。
 *
 * <p>覆盖规范 §3.3 组状态机、E2E-03（交替动作按 setId 撤销）、E2E-04（草稿往返恢复）、
 * 休息计时（结束时刻 + 注入时钟）、RPE/未知值诚实性（M1-07）与非法输入契约。
 * 全部使用合成数据，不接触数据库、文件系统与 JavaFX。
 */
class WorkoutSessionModelTest {

    private static final LocalDate DAY = LocalDate.of(2026, 11, 29);
    /** 固定注入时刻，避免依赖真实时钟。 */
    private static final long T = 1_764_000_000_000L;

    // ------------------------------------------------------------------
    // 构建辅助
    // ------------------------------------------------------------------

    private static Exercise exercise(String name, MuscleGroup group) {
        return new Exercise(name, group, ExerciseType.WEIGHTED);
    }

    private static TrainingPlan plan(Exercise... exercises) {
        TrainingPlan plan = new TrainingPlan("测试计划");
        for (Exercise exercise : exercises) {
            plan.addExercise(exercise);
        }
        return plan;
    }

    private static TrainingSet set(double weight, int reps) {
        return new TrainingSet(weight, reps);
    }

    private static TrainingSet warmupSet(double weight, int reps) {
        TrainingSet set = new TrainingSet(weight, reps);
        set.setWarmup(true);
        return set;
    }

    private static void plannedSets(TrainingPlan plan, String exerciseName, TrainingSet... sets) {
        plan.setPlannedSets(exerciseName, List.of(sets));
    }

    private static WorkoutSessionModel start(TrainingPlan plan) {
        return WorkoutSessionModel.fromPlan(plan, null, DAY);
    }

    private static List<Long> ids(List<WorkoutSessionModel.SetEntry> entries) {
        List<Long> ids = new ArrayList<>();
        for (WorkoutSessionModel.SetEntry entry : entries) {
            ids.add(entry.id());
        }
        return ids;
    }

    private static WorkoutSessionModel.SetEntry entry(WorkoutSessionModel model, long id) {
        return model.entry(id).orElseThrow(() -> new AssertionError("组不存在：" + id));
    }

    private static TrainingRecord recordOf(TrainingSession session, String exerciseName) {
        for (TrainingRecord record : session.getRecords()) {
            if (record.getExercise().getName().equals(exerciseName)) {
                return record;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------
    // E2E-03：交替动作按 setId 撤销，只影响指定组
    // ------------------------------------------------------------------

    @Test
    void alternatingUndoRemovesOnlyTargetSetAndKeepsCompletionOrder() {
        TrainingPlan plan = plan(exercise("卧推", MuscleGroup.CHEST), exercise("划船", MuscleGroup.BACK));
        plannedSets(plan, "卧推", set(60, 10), set(62.5, 8));
        plannedSets(plan, "划船", set(50, 12));
        WorkoutSessionModel model = start(plan);

        List<WorkoutSessionModel.SetEntry> bench = model.entriesFor("卧推");
        List<WorkoutSessionModel.SetEntry> row = model.entriesFor("划船");
        long a1 = bench.get(0).id();
        long a2 = bench.get(1).id();
        long b1 = row.get(0).id();
        List<Long> structuralOrderBefore = ids(model.entries());

        model.completeSet(a1, 60, 10, 2.0, 8.0, T);
        model.completeSet(b1, 50, 12, 1.0, 7.5, T + 1_000);
        model.completeSet(a2, 62.5, 8, null, null, T + 2_000);
        assertEquals(List.of(a1, b1, a2), ids(model.completedSequence()),
                "完成顺序必须按发生时间记录 A1 → B1 → A2");

        model.undoSet(b1);

        // 只撤销 B1：A1/A2 的状态、实际值与顺序都不变
        assertEquals(List.of(a1, a2), ids(model.completedSequence()),
                "撤销 B1 后完成顺序应为 A1 → A2");
        assertEquals(ids(model.entries()), structuralOrderBefore, "撤销不应重排组行结构");
        assertTrue(entry(model, a1).isCompleted());
        assertEquals(60.0, entry(model, a1).weightKg(), 0.0001);
        assertTrue(entry(model, a2).isCompleted());
        assertEquals(62.5, entry(model, a2).weightKg(), 0.0001);
        assertTrue(entry(model, b1).isPlanned(), "B1 退回 PLANNED");
        assertNull(entry(model, b1).weightKg(), "撤销必须清空实际值");
        assertEquals(0, model.entriesFor("划船").stream().filter(WorkoutSessionModel.SetEntry::isCompleted).count(),
                "B 不应再有已完成组");
        assertEquals(2, model.completedSetCount());
        assertEquals(new WorkoutSessionModel.Progress(2, 3, 0, 67), model.progress());

        TrainingSession session = model.toTrainingSession(0.0, T + 3_000);
        assertEquals(1, session.getRecords().size(), "只有卧推有已完成组，划船不应落库");
        TrainingRecord benchRecord = recordOf(session, "卧推");
        assertNotNull(benchRecord);
        assertEquals(2, benchRecord.getSets().size());
        assertNull(recordOf(session, "划船"));
    }

    @Test
    void undoLatestCompletedSetDoesNotRemoveEarlierSetOfSameExercise() {
        TrainingPlan plan = plan(exercise("卧推", MuscleGroup.CHEST));
        plannedSets(plan, "卧推", set(60, 10), set(62.5, 8));
        WorkoutSessionModel model = start(plan);
        List<WorkoutSessionModel.SetEntry> bench = model.entriesFor("卧推");
        long a1 = bench.get(0).id();
        long a2 = bench.get(1).id();

        model.completeSet(a1, 60, 10, null, null, T);
        model.completeSet(a2, 62.5, 8, null, null, T + 1_000);
        model.undoSet(a2);

        assertTrue(entry(model, a1).isCompleted(), "撤销 A2 不应影响 A1");
        assertTrue(entry(model, a2).isPlanned());
        assertEquals(List.of(a1), ids(model.completedSequence()));
        assertEquals(1, model.completedSetCount());
    }

    // ------------------------------------------------------------------
    // 状态机：complete → edit → undo → redo
    // ------------------------------------------------------------------

    @Test
    void completeEditUndoRedoStateMachine() {
        TrainingPlan plan = plan(exercise("卧推", MuscleGroup.CHEST));
        plannedSets(plan, "卧推", set(60, 10));
        WorkoutSessionModel model = start(plan);
        long id = model.entriesFor("卧推").get(0).id();

        assertEquals(WorkoutSessionModel.SetState.PLANNED, entry(model, id).state());
        model.completeSet(id, 60, 10, 2.0, 8.0, T);
        assertEquals(WorkoutSessionModel.SetState.COMPLETED, entry(model, id).state());
        assertEquals(600.0, model.totalVolume(), 0.0001);

        // 编辑已完成的组：状态保持 COMPLETED，实际值被覆盖
        model.editSet(id, 62.5, 8, 1.0, 9.0);
        assertEquals(WorkoutSessionModel.SetState.COMPLETED, entry(model, id).state());
        assertEquals(62.5, entry(model, id).weightKg(), 0.0001);
        assertEquals(8, entry(model, id).reps());
        assertEquals(1.0, entry(model, id).rir(), 0.0001);
        assertEquals(9.0, entry(model, id).rpe(), 0.0001);
        assertEquals(500.0, model.totalVolume(), 0.0001);

        // 撤销：退回 PLANNED 并清空实际值
        model.undoSet(id);
        assertEquals(WorkoutSessionModel.SetState.PLANNED, entry(model, id).state());
        assertNull(entry(model, id).weightKg());
        assertNull(entry(model, id).reps());
        assertNull(entry(model, id).rir());
        assertNull(entry(model, id).rpe());
        assertTrue(model.completedSequence().isEmpty());
        assertEquals(0, model.completedSetCount());

        // 重新完成
        model.completeSet(id, 65, 6, null, null, T + 5_000);
        assertEquals(WorkoutSessionModel.SetState.COMPLETED, entry(model, id).state());
        assertEquals(390.0, model.totalVolume(), 0.0001);
        assertEquals(List.of(id), ids(model.completedSequence()));
    }

    @Test
    void editUnfinishedSetEntersDraftState() {
        TrainingPlan plan = plan(exercise("卧推", MuscleGroup.CHEST));
        plannedSets(plan, "卧推", set(60, 10));
        WorkoutSessionModel model = start(plan);
        long id = model.entriesFor("卧推").get(0).id();

        model.editSet(id, 55, 12, null, null);
        assertEquals(WorkoutSessionModel.SetState.DRAFT, entry(model, id).state());
        assertEquals(55.0, entry(model, id).weightKg(), 0.0001);
        assertNull(entry(model, id).completedAtEpochMs());
        assertEquals(0, model.completedSetCount(), "DRAFT 不计入完成数");

        model.skipSet(id);
        assertEquals(WorkoutSessionModel.SetState.SKIPPED, entry(model, id).state());
        assertNull(entry(model, id).weightKg(), "跳过必须清空实际值");
    }

    // ------------------------------------------------------------------
    // 跳过语义
    // ------------------------------------------------------------------

    @Test
    void skipCountsSeparatelyAndIsNotPersisted() {
        TrainingPlan plan = plan(exercise("卧推", MuscleGroup.CHEST), exercise("划船", MuscleGroup.BACK));
        plannedSets(plan, "卧推", set(60, 10), set(62.5, 8));
        plannedSets(plan, "划船", set(50, 12));
        WorkoutSessionModel model = start(plan);
        long bench1 = model.entriesFor("卧推").get(0).id();
        long bench2 = model.entriesFor("卧推").get(1).id();
        long row1 = model.entriesFor("划船").get(0).id();

        model.completeSet(bench1, 60, 10, null, null, T);
        model.skipSet(bench2);
        model.skipSet(row1);

        WorkoutSessionModel.Progress progress = model.progress();
        assertEquals(1, progress.completedSets());
        assertEquals(3, progress.plannedSets());
        assertEquals(2, progress.skippedSets());
        assertEquals(33, progress.percent());
        assertEquals(600.0, model.totalVolume(), 0.0001, "跳过组不计训练量");

        TrainingSession session = model.toTrainingSession(0.0, T + 1_000);
        assertEquals(1, session.getRecords().size(), "跳过的动作不落库");
        assertEquals(1, session.getRecords().get(0).getSets().size());
        assertEquals(600.0, session.getTotalVolume(), 0.0001, "只有卧推第一组被保存时训练量应为 600");
    }

    @Test
    void skipCompletedSetClearsItAndRemovesFromCompletionOrder() {
        TrainingPlan plan = plan(exercise("卧推", MuscleGroup.CHEST));
        plannedSets(plan, "卧推", set(60, 10));
        WorkoutSessionModel model = start(plan);
        long id = model.entriesFor("卧推").get(0).id();

        model.completeSet(id, 60, 10, null, null, T);
        model.skipSet(id);

        assertEquals(WorkoutSessionModel.SetState.SKIPPED, entry(model, id).state());
        assertNull(entry(model, id).weightKg());
        assertTrue(model.completedSequence().isEmpty());
        assertEquals(1, model.progress().skippedSets());
        assertEquals(0, model.completedSetCount());
    }

    // ------------------------------------------------------------------
    // 增删组
    // ------------------------------------------------------------------

    @Test
    void addSetAndRemoveSetKeepOrdinalsAndOtherGroupsStable() {
        TrainingPlan plan = plan(exercise("卧推", MuscleGroup.CHEST), exercise("划船", MuscleGroup.BACK));
        plannedSets(plan, "卧推", set(60, 10), set(62.5, 8));
        plannedSets(plan, "划船", set(50, 12));
        WorkoutSessionModel model = start(plan);
        long bench1 = model.entriesFor("卧推").get(0).id();
        long row1 = model.entriesFor("划船").get(0).id();
        model.completeSet(bench1, 60, 10, null, null, T);

        long added = model.addSet("卧推");
        List<WorkoutSessionModel.SetEntry> bench = model.entriesFor("卧推");
        assertEquals(3, bench.size());
        assertEquals(List.of(1, 2, 3), bench.stream().map(WorkoutSessionModel.SetEntry::ordinal).toList());
        assertEquals(added, bench.get(2).id(), "新组追加在该动作末尾");
        assertNull(bench.get(2).targetReps(), "新组目标保持未知（null）");
        assertEquals(4, model.progress().plannedSets());
        assertEquals(1, model.completedSetCount());

        model.removeSet(added);
        assertEquals(2, model.entriesFor("卧推").size());
        assertEquals(List.of(1, 2), model.entriesFor("卧推").stream()
                .map(WorkoutSessionModel.SetEntry::ordinal).toList());
        assertEquals(3, model.progress().plannedSets());
        assertTrue(entry(model, bench1).isCompleted(), "删除其他组不影响已完成组");
        assertEquals(row1, model.entriesFor("划船").get(0).id());

        model.removeSet(row1);
        assertTrue(model.entriesFor("划船").isEmpty());
        assertEquals(0, model.actions().get(1).plannedSets(), "动作仍在队列中，只是组数为 0");
    }

    // ------------------------------------------------------------------
    // 保存映射：只落已完成组；RPE/RIR 未填为 null
    // ------------------------------------------------------------------

    @Test
    void toTrainingSessionWritesOnlyCompletedSetsWithHonestUnknowns() {
        TrainingPlan plan = plan(exercise("卧推", MuscleGroup.CHEST), exercise("划船", MuscleGroup.BACK));
        plannedSets(plan, "卧推", warmupSet(40, 10), set(60, 10), set(62.5, 8));
        plannedSets(plan, "划船", set(50, 12));
        WorkoutSessionModel model = start(plan);
        List<WorkoutSessionModel.SetEntry> bench = model.entriesFor("卧推");
        long warmup = bench.get(0).id();
        long topSet = bench.get(1).id();
        long extra = bench.get(2).id();
        long rowId = model.entriesFor("划船").get(0).id();

        model.completeSet(warmup, 40, 10, null, null, T);
        model.completeSet(topSet, 60, 10, null, null, T + 1_000);
        model.skipSet(extra);
        model.completeSet(rowId, 50, 12, 2.0, 9.0, T + 2_000);
        model.setFailed(rowId, true);

        // 未填会话 RPE：RpeRules 得到 0 哨兵，不回落 8
        double sessionRpe = RpeRules.parseSessionOrUnrecorded("   ");
        assertEquals(RpeRules.UNRECORDED_SESSION, sessionRpe, 0.0001);
        TrainingSession session = model.toTrainingSession(sessionRpe, T + 3_000);
        assertEquals(model.clientId(), session.getClientId());
        assertEquals(TrainingSession.STATUS_COMPLETED, session.getStatus());
        assertNotNull(session.getLocalStartedAt());
        assertNotNull(session.getEndedAt());
        assertNotNull(session.getZoneId());

        TrainingRecord benchRecord = recordOf(session, "卧推");
        assertNotNull(benchRecord);
        assertEquals(0.0, benchRecord.getRpe(), 0.0001, "未填会话 RPE 应为 0 哨兵");
        assertEquals(2, benchRecord.getSets().size(), "跳过的组不落库");
        TrainingSet savedWarmup = benchRecord.getSets().get(0);
        assertTrue(savedWarmup.isWarmup(), "warmup 语义沿用现有模型");
        assertEquals(TrainingSet.STATE_COMPLETED, savedWarmup.getState());
        assertNull(savedWarmup.getRpe(), "组级 RPE 未填必须为 null，不能默认 8");
        assertNull(savedWarmup.getRir(), "组级 RIR 未填必须为 null");
        assertNotNull(savedWarmup.getClientId(), "已完成组应有稳定 clientId");

        TrainingRecord rowRecord = recordOf(session, "划船");
        assertNotNull(rowRecord);
        assertEquals(9.0, rowRecord.getSets().get(0).getRpe(), 0.0001);
        assertEquals(2.0, rowRecord.getSets().get(0).getRir(), 0.0001);
        assertTrue(rowRecord.getSets().get(0).isFailed(), "failed 语义沿用现有模型");

        // 有会话 RPE 时按输入值写入
        TrainingSession rated = model.toTrainingSession(RpeRules.parseSessionOrUnrecorded(" 8.5 "), T + 4_000);
        assertEquals(8.5, recordOf(rated, "卧推").getRpe(), 0.0001);
        assertEquals(8.5, recordOf(rated, "划船").getRpe(), 0.0001);
    }

    @Test
    void toTrainingSessionOnEmptyModelReturnsEmptySession() {
        TrainingPlan plan = plan(exercise("卧推", MuscleGroup.CHEST));
        plannedSets(plan, "卧推", set(60, 10));
        WorkoutSessionModel model = start(plan);

        TrainingSession session = model.toTrainingSession(0.0, T);
        assertTrue(session.isEmpty());
        assertEquals(DAY, session.getDate());
        assertEquals(0.0, session.getTotalVolume(), 0.0001);
        assertFalse(model.entries().isEmpty(), "未完成组仍在界面模型中");
    }

    // ------------------------------------------------------------------
    // 草稿往返（E2E-04）
    // ------------------------------------------------------------------

    @Test
    void draftPayloadRoundTripRestoresStateActualsAndRest() {
        TrainingPlan plan = plan(exercise("卧推", MuscleGroup.CHEST), exercise("划船", MuscleGroup.BACK));
        plannedSets(plan, "卧推", warmupSet(40, 10), set(60, 10), set(62.5, 8));
        plannedSets(plan, "划船", set(50, 12));
        TrainingSession history = new TrainingSession(DAY.minusDays(3));
        history.addRecord(new TrainingRecord(plan.getExerciseByName("卧推"),
                List.of(new TrainingSet(57.5, 10)), 0.0, 0.0));
        plan.addSession(history);

        WorkoutSessionModel model = start(plan);
        List<WorkoutSessionModel.SetEntry> bench = model.entriesFor("卧推");
        long warmup = bench.get(0).id();
        long topSet = bench.get(1).id();
        long removed = bench.get(2).id();
        long rowId = model.entriesFor("划船").get(0).id();

        model.completeSet(warmup, 40, 10, null, null, T);
        model.completeSet(rowId, 50, 12, 2.0, 9.0, T + 1_000);
        model.editSet(topSet, 60, 8, 1.0, 8.5);
        model.skipSet(removed);
        long added = model.addSet("划船");
        model.editSet(added, 55, 10, null, null);
        model.startRest(90, T + 2_000);
        model.setLastRestSeconds(90);
        model.setSessionRpeText("8.5");
        assertTrue(model.selectExercise("划船"));

        String payload = model.toDraftPayload();
        assertTrue(payload.contains("\"version\":1"), "草稿必须带版本号");
        assertFalse(payload.contains("卧推"), "自由文本（动作名）必须 Base64 编码，不能明文出现");

        WorkoutSessionModel restored = WorkoutSessionModel.fromDraftPayload(plan, payload);
        assertEquals(model.date(), restored.date());
        assertEquals(model.title(), restored.title());
        assertEquals(model.clientId(), restored.clientId());
        assertEquals(model.sessionRpeText(), restored.sessionRpeText());
        assertEquals(model.startedAtEpochMs(), restored.startedAtEpochMs());
        assertEquals(model.restEndsAtEpochMs(), restored.restEndsAtEpochMs());
        assertEquals(model.restDurationSeconds(), restored.restDurationSeconds());
        assertEquals(model.lastRestSeconds(), restored.lastRestSeconds());
        assertEquals(model.currentExerciseIndex(), restored.currentExerciseIndex());
        assertEquals(model.progress(), restored.progress());
        assertEquals(ids(model.completedSequence()), ids(restored.completedSequence()));
        assertEquals(ids(model.entries()), ids(restored.entries()));

        List<WorkoutSessionModel.SetEntry> expected = model.entries();
        List<WorkoutSessionModel.SetEntry> actual = restored.entries();
        assertEquals(expected.size(), actual.size());
        for (int i = 0; i < expected.size(); i++) {
            assertEntryEquals(expected.get(i), actual.get(i));
        }
        assertEquals(model.actions(), restored.actions());
        assertEquals(payload, restored.toDraftPayload(), "草稿往返必须稳定一致");

        // 恢复后计时继续按结束时刻计算：T+2s 时刻开始 90 秒，T+32s 应剩 60 秒
        assertTrue(restored.isResting(T + 32_000));
        assertEquals(60, restored.restSecondsRemaining(T + 32_000));
        assertFalse(restored.isResting(T + 92_000));
        assertEquals(0, restored.restSecondsRemaining(T + 92_000));

        // 恢复后的历史提示仍然来自 plan
        Optional<WorkoutSessionModel.LastPerformance> last = restored.lastPerformance("卧推");
        assertTrue(last.isPresent());
        assertEquals(DAY.minusDays(3), last.get().date());
        assertEquals(1, last.get().sets().size());

        // 恢复后继续完成一组，再保存：已确认组不丢失
        restored.completeSet(topSet, 60, 8, null, null, T + 4_000);
        TrainingSession session = restored.toTrainingSession(8.5, T + 5_000);
        assertEquals(2, session.getRecords().size(), "卧推+划船两个动作");
        assertEquals(1, recordOf(session, "划船").getSets().size(), "划船只有 1 组已完成，DRAFT 组不落库");
        assertEquals(2, recordOf(session, "卧推").getSets().size(), "卧推热身组+首个工作组完成");
    }

    @Test
    void badDraftFallsBackSafelyWithoutThrowing() {
        TrainingPlan plan = plan(exercise("卧推", MuscleGroup.CHEST));
        plannedSets(plan, "卧推", set(60, 10), set(62.5, 8));

        String[] broken = {
                null,
                "",
                "   ",
                "not json",
                "{",
                "{}",
                "{\"version\":99}",
                "{\"version\":1,\"date\":\"not-a-date\"}",
                "{\"version\":1,\"sets\":\"wrong-type\"}",
                "{\"version\":1,\"sets\":[{\"id\":\"x\"},{}]}",
                "{\"version\":1,\"exercises\":[{\"name\":123}],\"sets\":[{\"id\":7,\"exercise\":\"\"}]}"
        };
        for (String payload : broken) {
            WorkoutSessionModel model = assertDoesNotThrow(
                    () -> WorkoutSessionModel.fromDraftPayload(plan, payload),
                    "坏草稿不能向 UI 抛异常：" + payload);
            assertNotNull(model);
            assertNotNull(model.date());
            assertNotNull(model.toDraftPayload());
        }

        WorkoutSessionModel fallback = WorkoutSessionModel.fromDraftPayload(plan, "not json");
        assertEquals(1, fallback.actions().size(), "无法解析时退回按计划重新开始");
        assertEquals(2, fallback.entriesFor("卧推").size());
    }

    @Test
    void corruptSetRowsAreSkippedOrDegradedButOtherGroupsSurvive() {
        TrainingPlan plan = plan(exercise("卧推", MuscleGroup.CHEST));
        plannedSets(plan, "卧推", set(60, 10));
        String payload = "{\"version\":1,\"date\":\"2026-11-29\",\"exercises\":[{\"name\":\""
                + base64("卧推") + "\"}],\"sets\":["
                + "{\"id\":1,\"exercise\":\"" + base64("卧推")
                + "\",\"state\":\"COMPLETED\",\"weightKg\":60.0,\"reps\":10},"
                + "{\"id\":2,\"exercise\":\"" + base64("卧推")
                + "\",\"state\":\"BAD_STATE\",\"weightKg\":60.0,\"reps\":10},"
                + "{\"id\":3,\"exercise\":\"" + base64("卧推")
                + "\",\"state\":\"COMPLETED\"},"
                + "{\"id\":1,\"exercise\":\"" + base64("卧推")
                + "\",\"state\":\"COMPLETED\",\"weightKg\":61.0,\"reps\":10}]}";

        WorkoutSessionModel model = WorkoutSessionModel.fromDraftPayload(plan, payload);
        assertEquals(2, model.entries().size(), "未知状态直接跳过；重复 id 只保留第一条");
        long validId = model.entries().get(0).id();
        // 第一条有效（COMPLETED），第二条缺实际值降级为 PLANNED
        assertEquals(1L, validId);
        assertEquals(WorkoutSessionModel.SetState.COMPLETED, entry(model, 1L).state());
        assertEquals(60.0, entry(model, 1L).weightKg(), 0.0001, "重复 id 保留第一条而不是覆盖");
        assertEquals(WorkoutSessionModel.SetState.PLANNED, entry(model, 3L).state());
        assertNull(entry(model, 3L).weightKg(), "缺实际值的已完成组降级为待完成，不伪造 0");
        assertEquals(1, model.completedSetCount());
    }

    // ------------------------------------------------------------------
    // 休息计时
    // ------------------------------------------------------------------

    @Test
    void restTimerUsesInjectedClockAndEndTimestamp() {
        TrainingPlan plan = plan(exercise("卧推", MuscleGroup.CHEST));
        plannedSets(plan, "卧推", set(60, 10));
        WorkoutSessionModel model = start(plan);

        assertEquals(0, model.restSecondsRemaining(T));
        assertFalse(model.isResting(T));
        assertNull(model.restEndsAtEpochMs());

        model.startRest(60, T);
        assertEquals(Long.valueOf(T + 60_000), model.restEndsAtEpochMs());
        assertEquals(60, model.restDurationSeconds());
        assertEquals(60, model.lastRestSeconds());
        assertEquals(60, model.restSecondsRemaining(T));
        assertEquals(2, model.restSecondsRemaining(T + 58_000));
        assertEquals(1, model.restSecondsRemaining(T + 59_000));
        assertEquals(1, model.restSecondsRemaining(T + 59_500), "不足 1 秒按 1 秒显示");
        assertEquals(0, model.restSecondsRemaining(T + 60_000));
        assertFalse(model.isResting(T + 60_000));
        assertTrue(model.isResting(T + 30_000));

        // 时间跳变（睡眠/后台）：仍以结束时刻为准
        assertEquals(0, model.restSecondsRemaining(T + 10 * 60_000L));
        assertFalse(model.isResting(T + 10 * 60_000L));
        // 时钟被往回调也不能超过本次休息总时长
        assertEquals(60, model.restSecondsRemaining(T - 10_000));

        model.stopRest();
        assertNull(model.restEndsAtEpochMs());
        assertEquals(0, model.restSecondsRemaining(T + 1_000));
        assertEquals(60, model.lastRestSeconds(), "停止休息不清除最近一次休息秒数");

        assertThrows(IllegalArgumentException.class, () -> model.startRest(0, T));
        assertThrows(IllegalArgumentException.class, () -> model.startRest(-30, T));
        assertThrows(IllegalArgumentException.class, () -> model.setLastRestSeconds(-1));
    }

    // ------------------------------------------------------------------
    // 计划/日程构建优先级
    // ------------------------------------------------------------------

    @Test
    void buildQueuePrefersTodayScheduleThenPlanDefinitionThenUnknown() {
        TrainingPlan plan = plan(exercise("卧推", MuscleGroup.CHEST));
        plannedSets(plan, "卧推", warmupSet(50, 8), set(60, 8));
        PlannedWorkoutStore.PlannedWorkout today = new PlannedWorkoutStore.PlannedWorkout(
                DAY, "推力日", "胸部",
                List.of(new PlannedWorkoutStore.PlannedExercise("卧推", 3, 10, 8.0, 60.0),
                        new PlannedWorkoutStore.PlannedExercise("上斜哑铃卧推", 2, 12, 0.0, 0.0)));

        WorkoutSessionModel model = WorkoutSessionModel.fromPlan(plan, today, DAY);
        assertEquals("推力日", model.title());
        assertEquals(List.of("卧推", "上斜哑铃卧推"),
                model.actions().stream().map(WorkoutSessionModel.Action::exerciseName).toList());

        List<WorkoutSessionModel.SetEntry> bench = model.entriesFor("卧推");
        assertEquals(3, bench.size(), "按当日日程的组数建组");
        assertEquals(10, bench.get(0).targetReps(), "次数优先取当日日程");
        assertEquals(60.0, bench.get(0).targetWeightKg(), 0.0001, "重量优先取当日日程");
        assertTrue(bench.get(0).isWarmup(), "计划定义里的热身标记沿用");
        assertFalse(bench.get(1).isWarmup());

        List<WorkoutSessionModel.SetEntry> extra = model.entriesFor("上斜哑铃卧推");
        assertEquals(2, extra.size(), "日程里有、计划里没有的动作也要建组");
        assertEquals(12, extra.get(0).targetReps());
        assertNull(extra.get(0).targetWeightKg(), "未知重量保持 null，不写 0");
        assertEquals(MuscleGroup.OTHERS, extra.get(0).exercise().getMuscleGroup());
    }

    @Test
    void planWithoutSetPrescriptionCreatesOnePlannedSetWithUnknownTargets() {
        TrainingPlan plan = plan(exercise("卧推", MuscleGroup.CHEST));
        WorkoutSessionModel model = start(plan);

        List<WorkoutSessionModel.SetEntry> entries = model.entriesFor("卧推");
        assertEquals(1, entries.size());
        assertEquals(WorkoutSessionModel.SetState.PLANNED, entries.get(0).state());
        assertNull(entries.get(0).targetReps(), "没有处方时次数保持未知");
        assertNull(entries.get(0).targetWeightKg(), "没有处方时重量保持未知");
        assertEquals(DAY, model.date());
        assertEquals("测试计划", model.title());
    }

    @Test
    void nullDateDefaultsToTodayAndNullPlanIsRejected() {
        TrainingPlan plan = plan(exercise("卧推", MuscleGroup.CHEST));
        WorkoutSessionModel model = WorkoutSessionModel.fromPlan(plan, null, null);
        assertEquals(LocalDate.now(), model.date());
        assertThrows(IllegalArgumentException.class,
                () -> WorkoutSessionModel.fromPlan(null, null, DAY));
        assertThrows(IllegalArgumentException.class,
                () -> WorkoutSessionModel.fromDraftPayload(null, "{}"));
    }

    // ------------------------------------------------------------------
    // 非法输入统一契约（IllegalArgumentException；未选中动作返回 false）
    // ------------------------------------------------------------------

    @Test
    void invalidArgumentsUseConsistentContract() {
        TrainingPlan plan = plan(exercise("卧推", MuscleGroup.CHEST));
        plannedSets(plan, "卧推", set(60, 10), set(62.5, 8));
        WorkoutSessionModel model = start(plan);
        long id = model.entriesFor("卧推").get(0).id();

        assertThrows(IllegalArgumentException.class,
                () -> model.completeSet(9_999L, 60, 10, null, null), "未知 id");
        assertThrows(IllegalArgumentException.class,
                () -> model.completeSet(id, -1, 10, null, null), "负重");
        assertThrows(IllegalArgumentException.class,
                () -> model.completeSet(id, 60, 0, null, null), "reps<=0");
        assertThrows(IllegalArgumentException.class,
                () -> model.completeSet(id, 60, 10, -1.0, null), "RIR 越界");
        assertThrows(IllegalArgumentException.class,
                () -> model.completeSet(id, 60, 10, null, 10.5), "RPE 越界");
        assertThrows(IllegalArgumentException.class,
                () -> model.completeSet(id, Double.NaN, 10, null, null), "NaN 重量");
        assertThrows(IllegalArgumentException.class,
                () -> model.editSet(9_999L, 60, 10, null, null));
        assertThrows(IllegalArgumentException.class,
                () -> model.skipSet(9_999L));
        assertThrows(IllegalArgumentException.class,
                () -> model.undoSet(9_999L));
        assertThrows(IllegalArgumentException.class,
                () -> model.removeSet(9_999L));
        assertThrows(IllegalArgumentException.class,
                () -> model.addSet("不存在的动作"));
        assertThrows(IllegalArgumentException.class,
                () -> model.addSet("  "));
        assertThrows(IllegalArgumentException.class,
                () -> model.toTrainingSession(-1));
        assertThrows(IllegalArgumentException.class,
                () -> model.toTrainingSession(0.5));
        assertThrows(IllegalArgumentException.class,
                () -> model.toTrainingSession(10.5));
        assertThrows(IllegalArgumentException.class,
                () -> model.toTrainingSession(Double.NaN));

        assertFalse(model.selectExercise("不存在"));
        assertFalse(model.selectExercise(-1));
        assertFalse(model.selectExercise(model.actions().size()));
    }

    @Test
    void selectionAndVolumeStayConsistent() {
        TrainingPlan plan = plan(exercise("卧推", MuscleGroup.CHEST), exercise("划船", MuscleGroup.BACK));
        plannedSets(plan, "卧推", set(60, 10), set(60, 10));
        plannedSets(plan, "划船", set(50, 12));
        WorkoutSessionModel model = start(plan);
        assertEquals("卧推", model.currentExerciseName());
        assertTrue(model.currentAction().orElseThrow().current());
        assertTrue(model.selectExercise("划船"));
        assertEquals("划船", model.currentExerciseName());
        assertEquals(1, model.currentExerciseIndex());
        assertTrue(model.selectExercise(0));
        assertEquals("卧推", model.currentExerciseName());

        long a1 = model.entriesFor("卧推").get(0).id();
        long a2 = model.entriesFor("卧推").get(1).id();
        long b1 = model.entriesFor("划船").get(0).id();
        model.completeSet(a1, 60, 10, null, null, T);
        model.completeSet(a2, 60, 10, null, null, T + 1_000);
        model.completeSet(b1, 50, 12, null, null, T + 2_000);
        assertEquals(1200.0 + 600.0, model.totalVolume(), 0.0001);
        assertEquals(3, model.completedSetCount());
        WorkoutSessionModel.Action benchAction = model.actions().get(0);
        assertEquals(2, benchAction.plannedSets());
        assertEquals(2, benchAction.completedSets());
        assertEquals(0, benchAction.skippedSets());
    }

    // ------------------------------------------------------------------
    // Beta：选中日程对象驱动处方 / 计划日期与实际日期分离 / 草稿来源隔离
    // ------------------------------------------------------------------

    private static PlannedWorkoutStore.ScheduledWorkout scheduled(String uuid, LocalDate plannedDate,
                                                                  int revision, String name,
                                                                  String prescriptionJson) {
        return new PlannedWorkoutStore.ScheduledWorkout(uuid, "测试计划", plannedDate, name, "push",
                "pv-1", prescriptionJson, "PLANNED", revision, List.of());
    }

    private static String benchPrescription(String name, double... weights) {
        List<application.planning.PlanSnapshotCodec.SetPrescription> sets = new ArrayList<>();
        for (double weight : weights) {
            sets.add(new application.planning.PlanSnapshotCodec.SetPrescription(weight, 8, 8.0,
                    null, 90, false, false));
        }
        return application.planning.PlanSnapshotCodec.encodeWorkout(
                new application.planning.PlanSnapshotCodec.WorkoutPrescription("pv-1", "测试计划",
                        name, "push", null,
                        List.of(new application.planning.PlanSnapshotCodec.ExercisePrescription(
                                "卧推", "CHEST", "WEIGHTED", sets))));
    }

    @Test
    void selectedScheduledWorkoutDrivesPrescriptionAndKeepsPlannedDateSeparate() {
        TrainingPlan plan = plan(exercise("卧推", MuscleGroup.CHEST));
        plannedSets(plan, "卧推", set(40, 10), set(40, 10), set(40, 10));
        LocalDate plannedDate = DAY.minusDays(3);
        PlannedWorkoutStore.ScheduledWorkout selected = scheduled("uuid-a", plannedDate, 7,
                "选择的具体日程", benchPrescription("选择的具体日程", 60, 62.5));
        WorkoutSessionModel model = WorkoutSessionModel.fromScheduled(plan, selected, DAY);

        assertEquals("选择的具体日程", model.title());
        assertEquals("uuid-a", model.sourceWorkoutUuid());
        assertEquals(7, model.sourcePrescriptionRevision());
        assertEquals(plannedDate, model.sourcePlannedDate());
        assertEquals(DAY, model.date(), "实际训练日期不能被计划日期替代");
        List<WorkoutSessionModel.SetEntry> bench = model.entriesFor("卧推");
        assertEquals(2, bench.size(), "必须使用选中日程的处方组数，而不是计划默认组数");
        assertEquals(60.0, bench.get(0).targetWeightKg(), 1e-9);
        assertEquals(62.5, bench.get(1).targetWeightKg(), 1e-9);
        assertEquals(8, bench.get(0).targetReps());
    }

    @Test
    void draftRoundTripPreservesSourceAndPlannedDateAndSourceMatching() {
        TrainingPlan plan = plan(exercise("卧推", MuscleGroup.CHEST));
        PlannedWorkoutStore.ScheduledWorkout selected = scheduled("uuid-b", DAY.minusDays(2), 3,
                "B 日程", benchPrescription("B 日程", 70));
        WorkoutSessionModel model = WorkoutSessionModel.fromScheduled(plan, selected, DAY);
        long id = model.entriesFor("卧推").get(0).id();
        model.completeSet(id, 70, 8, null, null, T);

        WorkoutSessionModel restored = WorkoutSessionModel.fromDraftPayload(plan, model.toDraftPayload());
        assertEquals("uuid-b", restored.sourceWorkoutUuid());
        assertEquals(3, restored.sourcePrescriptionRevision());
        assertEquals(DAY.minusDays(2), restored.sourcePlannedDate());
        assertEquals(DAY, restored.date());
        assertEquals(1, restored.completedSetCount());
        assertTrue(restored.matchesSource("uuid-b", 3));
        assertFalse(restored.matchesSource("uuid-c", 3), "不同日程 UUID 不能匹配同一草稿");
        assertFalse(restored.matchesSource("uuid-b", 4), "不同 revision 不能匹配同一草稿");

        TrainingSession session = restored.toTrainingSession(8);
        assertEquals("uuid-b", session.getSourceWorkoutUuid());
        assertEquals(3, session.getSourcePrescriptionRevision());
        assertEquals(DAY.minusDays(2), session.getSourcePlannedDate());
        assertEquals(DAY, session.getDate());
    }

    @Test
    void freeContextDoesNotAttachScheduleOrPlannedDate() {
        TrainingPlan plan = plan(exercise("卧推", MuscleGroup.CHEST));
        WorkoutLaunchContext context = WorkoutLaunchContext.free(plan.getName(), DAY);
        WorkoutSessionModel model = WorkoutSessionModel.fromContext(plan, context);
        assertNull(model.sourceWorkoutUuid());
        assertEquals(0, model.sourcePrescriptionRevision());
        assertNull(model.sourcePlannedDate());
        assertEquals(DAY, model.date());
        assertTrue(model.matchesSource(null, 0));
        assertFalse(model.matchesSource("uuid-a", 7));
    }

    @Test
    void draftKeySeparatesSameDaySchedulesRevisionsAndFreeWorkout() {
        PlannedWorkoutStore.ScheduledWorkout a = scheduled("uuid-a", DAY, 1, "A", null);
        PlannedWorkoutStore.ScheduledWorkout b = scheduled("uuid-b", DAY, 1, "B", null);
        PlannedWorkoutStore.ScheduledWorkout a2 = scheduled("uuid-a", DAY, 2, "A", null);
        String keyA = WorkoutLaunchContext.scheduled(a, DAY).draftKey();
        String keyB = WorkoutLaunchContext.scheduled(b, DAY).draftKey();
        String keyA2 = WorkoutLaunchContext.scheduled(a2, DAY).draftKey();
        String keyFree = WorkoutLaunchContext.free("测试计划", DAY).draftKey();
        assertFalse(keyA.equals(keyB), "同日不同日程必须有不同草稿键");
        assertFalse(keyA.equals(keyA2), "同一日程不同 revision 必须有不同草稿键");
        assertFalse(keyA.equals(keyFree), "自由训练不能与日程共用一个草稿键");
        assertTrue(keyA.contains("uuid-a"));
    }

    // ------------------------------------------------------------------
    // 断言辅助
    // ------------------------------------------------------------------

    private static String base64(String text) {
        return java.util.Base64.getEncoder().encodeToString(
                text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static void assertEntryEquals(WorkoutSessionModel.SetEntry expected,
                                          WorkoutSessionModel.SetEntry actual) {
        assertEquals(expected.id(), actual.id());
        assertEquals(expected.exerciseName(), actual.exerciseName());
        assertEquals(expected.ordinal(), actual.ordinal());
        assertEquals(expected.state(), actual.state());
        assertEquals(expected.targetReps(), actual.targetReps());
        assertEquals(expected.targetWeightKg(), actual.targetWeightKg());
        assertEquals(expected.weightKg(), actual.weightKg());
        assertEquals(expected.reps(), actual.reps());
        assertEquals(expected.rir(), actual.rir());
        assertEquals(expected.rpe(), actual.rpe());
        assertEquals(expected.isWarmup(), actual.isWarmup());
        assertEquals(expected.isFailed(), actual.isFailed());
        assertEquals(expected.completedAtEpochMs(), actual.completedAtEpochMs());
        assertEquals(expected.clientId(), actual.clientId());
    }
}
