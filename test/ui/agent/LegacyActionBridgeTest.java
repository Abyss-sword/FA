package ui.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.Database;
import storage.DietStorage;
import storage.TrainingSessionStorage;
import util.StoragePaths;
import service.AiAgentParser;
import service.PlannedWorkoutStore;
import ui.AiAgentHandler;

/** 旧 AI APP ACTIONS 兼容桥：只解析允许动作，执行由用户在面板确认后触发。 */
class LegacyActionBridgeTest {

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
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    private static final class FakeHandler implements AiAgentHandler {
        final List<String> calls = new ArrayList<>();
        private final TrainingPlan plan;
        private final boolean appendToFreeSession;

        FakeHandler() {
            this(null, false);
        }

        /** 模拟真实处理器：把新训练记录追加到同日**最后一条自由会话**（证明撤销不依赖“第一条会话”）。 */
        FakeHandler(TrainingPlan plan) {
            this(plan, true);
        }

        private FakeHandler(TrainingPlan plan, boolean appendToFreeSession) {
            this.plan = plan;
            this.appendToFreeSession = appendToFreeSession;
        }

        @Override public String createWeekPlan(String goal, int daysPerWeek, String experience,
                LocalDate startDate, List<PlannedWorkoutStore.PlannedWorkout> customPlan) {
            calls.add("plan:" + goal + ":" + daysPerWeek);
            return "计划已安排";
        }

        @Override public String recordDiet(LocalDate date, String food, double calories,
                double protein, double carbs, double fat) {
            calls.add("diet:" + date + ":" + food + ":" + calories);
            new DietStorage().addEntry(new model.DietEntry(0, date, "lunch", food, calories,
                    protein, carbs, fat, model.DietEntry.BASIS_TOTAL, null,
                    model.DietEntry.COMPLETE, model.DietEntry.PROVENANCE_MANUAL));
            return "饮食已记录";
        }

        @Override public String planDiet(LocalDate date, String meal, String food, double calories,
                double protein, double carbs, double fat) {
            calls.add("meal:" + meal + ":" + food);
            return "饮食已安排";
        }

        @Override public String recordTraining(LocalDate date, String exercise, List<TrainingSet> sets,
                double rpe) {
            calls.add("training:" + exercise + ":" + sets.size());
            if (appendToFreeSession && plan != null) {
                TrainingSession target = null;
                for (TrainingSession candidate : plan.getSessionsByDate(date)) {
                    if (candidate.getSourceWorkoutUuid() == null
                            || candidate.getSourceWorkoutUuid().isBlank()) {
                        target = candidate; // 取最后一条自由会话，特意与“第一条会话”错开
                    }
                }
                if (target != null) {
                    Exercise recordExercise = plan.getExerciseByName(exercise);
                    if (recordExercise == null) {
                        recordExercise = new Exercise(exercise, MuscleGroup.OTHERS, ExerciseType.BODYWEIGHT);
                    }
                    target.addRecord(new TrainingRecord(recordExercise, sets, rpe, 0));
                    new TrainingSessionStorage().updateSessionByIdentity(plan, target, target);
                }
            }
            return "训练已记录";
        }

        @Override public String openFeature(String feature) {
            calls.add("open:" + feature);
            return "已打开";
        }

        @Override public void refresh() {
        }
    }

    @Test
    @DisplayName("解析动作块只保留允许类型；未知动作丢弃")
    void parsesAllowedActionsOnly() {
        String answer = "好的。\n```json\n{\"actions\":["

                + "{\"type\":\"record_diet\",\"date\":\"2026-11-30\",\"food\":\"燕麦\","

                + "\"calories\":300},"

                + "{\"type\":\"shell\",\"command\":\"dir\"}]}\n```";
        var actions = LegacyActionBridge.actions(answer);
        assertEquals(1, actions.size());
        assertEquals("record_diet", actions.get(0).type());
        assertTrue(LegacyActionBridge.describe(actions.get(0)).contains("2026-11-30"));
    }

    @Test
    @DisplayName("确认后执行动作并可用 undo 删除本次新增饮食记录") 
    void undoRemovesNewDietEntry() {
        LocalDate date = LocalDate.of(2026, 11, 30);
        String answer = "```json\n{\"actions\":[{\"type\":\"record_diet\",\"date\":\"2026-11-30\","
                + "\"food\":\"燕麦\",\"calories\":300,\"protein\":10,\"carbs\":50,\"fat\":5}]}\n```";
        var actions = LegacyActionBridge.actions(answer);
        FakeHandler handler = new FakeHandler();
        var result = LegacyActionBridge.executeWithUndo(actions.get(0), handler, new TrainingPlan("t"));
        assertEquals(1, new DietStorage().entriesOn(date).size());
        assertTrue(result.undo() != null);
        result.undo().run();
        assertEquals(0, new DietStorage().entriesOn(date).size());
    }

    @Test
    @DisplayName("用户删除本次记录后 ChangeSet 撤销记冲突且不覆盖") 
    void changeSetConflictAfterUserDeletion() {
        LocalDate date = LocalDate.of(2026, 11, 30);
        String answer = "```json\n{\"actions\":[{\"type\":\"record_diet\",\"date\":\"2026-11-30\","
                + "\"food\":\"燕麦\",\"calories\":300}]}\n```";
        FakeHandler handler = new FakeHandler();
        var result = LegacyActionBridge.executeWithUndo(LegacyActionBridge.actions(answer).get(0),
                handler, new TrainingPlan("t"));
        LegacyChangeSet set = new LegacyChangeSet("cs-bridge");
        set.add(result.change());
        var entries = new DietStorage().entriesOn(date);
        assertEquals(1, entries.size());
        new DietStorage().deleteEntry(entries.get(0).id());
        LegacyChangeSet.UndoOutcome outcome = set.undoAll();
        assertEquals(1, outcome.conflicts());
        assertEquals(0, outcome.undone());
        assertTrue(new DietStorage().entriesOn(date).isEmpty());
    }

    @Test
    @DisplayName("确认后执行对应应用操作；未知动作拒绝")
    void executesConfirmedActions() {
        String answer = "```json\n{\"actions\":["

                + "{\"type\":\"record_diet\",\"date\":\"2026-11-30\",\"food\":\"燕麦\","

                + "\"calories\":300,\"protein\":10,\"carbs\":50,\"fat\":5},"

                + "{\"type\":\"open_feature\",\"feature\":\"plan\"}]}\n```";
        var actions = LegacyActionBridge.actions(answer);
        FakeHandler handler = new FakeHandler();
        for (AiAgentParser.Action action : actions) {
            assertTrue(LegacyActionBridge.execute(action, handler, new TrainingPlan("t")).length() > 0);
        }
        assertEquals(2, handler.calls.size());
        assertTrue(handler.calls.get(0).startsWith("diet:2026-11-30:燕麦:300"));
        assertEquals("open:plan", handler.calls.get(1));
        assertFalse(LegacyActionBridge.execute(new AiAgentParser.Action("shell", Map.of()),
                handler, new TrainingPlan("t")).contains("已"));
    }

    @Test
    @DisplayName("同日多会话：record_training 只进自由会话，undo 只撤销新建记录并保留其他会话")
    void undoUsesCapturedSessionAndRecordIdentity() {
        LocalDate date = LocalDate.of(2026, 12, 5);
        TrainingPlan plan = new TrainingPlan("桥接同日身份");
        Exercise bench = new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED);
        Exercise squat = new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED);
        plan.addExercise(bench);
        plan.addExercise(squat);

        TrainingSession scheduled = new TrainingSession(date, "专业日程");
        scheduled.setSourceWorkoutUuid("sched-uuid-1");
        scheduled.setSourcePrescriptionRevision(1);
        scheduled.addRecord(new TrainingRecord(bench, 60, 8, 2, 8, 0));
        plan.addSession(scheduled);
        new TrainingSessionStorage().saveSession(plan, scheduled);

        TrainingSession freeOne = new TrainingSession(date, "自由一");
        freeOne.setClientId(UUID.randomUUID().toString());
        freeOne.addRecord(new TrainingRecord(squat, 80, 5, 1, 8, 0));
        plan.addSession(freeOne);
        new TrainingSessionStorage().saveSessionIdempotent(plan, freeOne);

        TrainingSession freeTwo = new TrainingSession(date, "自由二");
        freeTwo.setClientId(UUID.randomUUID().toString());
        freeTwo.addRecord(new TrainingRecord(squat, 90, 5, 1, 8, 0));
        plan.addSession(freeTwo);
        new TrainingSessionStorage().saveSessionIdempotent(plan, freeTwo);

        String answer = "```json\n{\"actions\":[{\"type\":\"record_training\","
                + "\"date\":\"2026-12-05\",\"exercise\":\"卧推\","
                + "\"sets\":[{\"weight\":70,\"reps\":8}],\"rpe\":8}]}\n```";
        FakeHandler handler = new FakeHandler(plan);
        var result = LegacyActionBridge.executeWithUndo(
                LegacyActionBridge.actions(answer).get(0), handler, plan);

        assertEquals(3, plan.getSessionsByDate(date).size(), "不得按日期新建或合并会话");
        assertEquals(2, freeTwo.getRecords().size(), "新记录应落在自由会话上");
        assertEquals(1, scheduled.getRecords().size(), "专业日程会话不得被写入");
        assertEquals(1, freeOne.getRecords().size(), "其他自由会话不得被写入");
        assertTrue(result.change().precondition().getAsBoolean(), "撤销前前置条件应成立");

        result.undo().run();

        assertEquals(1, freeTwo.getRecords().size(), "undo 只撤销本次新建记录");
        assertEquals("深蹲", freeTwo.getRecords().get(0).getExercise().getName(),
                "原有记录必须保留");
        assertEquals(1, scheduled.getRecords().size(), "专业日程会话必须保留");
        assertEquals(1, freeOne.getRecords().size(), "其他自由会话必须保留");
        assertFalse(result.change().precondition().getAsBoolean(), "撤销后前置条件不再成立");

        List<TrainingSession> reloaded = new TrainingSessionStorage().loadSessions(plan, date);
        assertEquals(3, reloaded.size(), "数据库仍保留三条不同来源会话");
        assertEquals(1, reloaded.stream()
                .filter(session -> "sched-uuid-1".equals(session.getSourceWorkoutUuid())).count());
        TrainingSession reloadedFreeTwo = reloaded.stream()
                .filter(session -> freeTwo.getClientId().equals(session.getClientId()))
                .findFirst().orElseThrow();
        assertEquals(1, reloadedFreeTwo.getRecords().size(), "undo 撤销在数据库同样精确");
        assertEquals("深蹲", reloadedFreeTwo.getRecords().get(0).getExercise().getName());
    }
}