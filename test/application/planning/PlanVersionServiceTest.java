package application.planning;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import application.DomainError;
import intelligence.ProgressionRule;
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
import service.PlannedWorkoutStore;
import storage.CycleStorage;
import storage.Database;
import storage.DatabaseTrainingPlanStorage;
import storage.PlanVersionStorage;
import storage.PlanVersionStorage.PlanVersion;
import util.StoragePaths;

/**
 * {@link PlanVersionService} 集成测试（M2 TR-01）：版本不可变、新版本只影响未来未执行日程。
 */
class PlanVersionServiceTest {

    @TempDir
    Path tempDir;

    private DatabaseTrainingPlanStorage planStorage;
    private PlanVersionService versionService;
    private PlanVersionStorage versionStorage;
    private CycleService cycleService;
    private TrainingPlan plan;
    private CycleStorage.Cycle cycle;
    private LocalDate today;

    @BeforeEach
    void setUp() throws Exception {
        Path dataDir = tempDir.resolve("data");
        Files.createDirectories(dataDir);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, dataDir.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        planStorage = new DatabaseTrainingPlanStorage();
        versionService = new PlanVersionService();
        versionStorage = new PlanVersionStorage();
        cycleService = new CycleService();
        today = LocalDate.now();

        plan = new TrainingPlan("未来计划");
        plan.addExercise(new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        plan.setPlannedSets("卧推", List.of(benchSet(60.0)));
        planStorage.savePlanDefinition(plan);

        // 5 周、每周 1 天：[今天-7, 今天, 今天+7, 今天+14, 今天+21]
        cycle = cycleService.createCycle(plan, "5周测试", 5, today.minusDays(7), List.of(0), "增肌",
                ProgressionRule.DOUBLE_PROGRESSION);
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    private static TrainingSet benchSet(double weight) {
        TrainingSet set = new TrainingSet(weight, 8);
        set.setRpe(8.0);
        set.setRir(2.0);
        set.setRestSeconds(90);
        return set;
    }

    private static double snapshotWeight(String snapshotJson) {
        PlanSnapshotCodec.PlanSnapshot snapshot = PlanSnapshotCodec.decodePlan(snapshotJson);
        PlanSnapshotCodec.ExercisePrescription exercise = snapshot.findExercise("卧推");
        assertNotNull(exercise);
        return exercise.plannedSets().get(0).weightKg();
    }

    private PlannedWorkoutStore.ScheduledWorkout workoutOn(LocalDate date) {
        return PlannedWorkoutStore.loadScheduled(plan.getName()).stream()
                .filter(workout -> workout.date().equals(date))
                .findFirst()
                .orElseThrow();
    }

    private static double workoutWeight(PlannedWorkoutStore.ScheduledWorkout workout) {
        PlanSnapshotCodec.WorkoutPrescription prescription =
                PlanSnapshotCodec.decodeWorkout(workout.prescriptionJson());
        return prescription.exercises().get(0).plannedSets().get(0).weightKg();
    }

    private void insertCompletedSession(LocalDate date) {
        Database.inTransaction(connection -> {
            int planId;
            try (PreparedStatement select = connection.prepareStatement(
                    "SELECT id FROM training_plan WHERE uuid = ?")) {
                select.setString(1, plan.getUuid());
                try (ResultSet rs = select.executeQuery()) {
                    rs.next();
                    planId = rs.getInt(1);
                }
            }
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO training_session (user_id, plan_id, training_date, title, status) "
                            + "VALUES (1, ?, ?, ?, ?)")) {
                insert.setInt(1, planId);
                insert.setDate(2, java.sql.Date.valueOf(date));
                insert.setString(3, "");
                insert.setString(4, "COMPLETED");
                insert.executeUpdate();
            }
            return null;
        }, "测试插入已完成训练失败");
    }

    @Test
    @DisplayName("发布 v1→修改→发布 v2；v1 快照不变，applyFutureOnly 只改未来 PLANNED 日程")
    void publishesVersionsAndAppliesOnlyToFuturePlanned() {
        String planUuid = plan.getUuid();
        PlanVersion v1 = versionService.currentVersion(plan).orElseThrow();
        assertEquals(1, v1.version());
        assertEquals(cycle.planVersionId(), v1.id());
        assertEquals(60.0, snapshotWeight(versionStorage.getVersionSnapshot(v1.id()).orElseThrow()), 1e-9);

        plan.setPlannedSets("卧推", List.of(benchSet(65.0)));
        planStorage.savePlanDefinition(plan);
        PlanVersion v2 = versionService.publishCurrent(plan, "TEST_V2");
        assertEquals(2, v2.version());
        assertEquals(v1.id(), v2.parentVersionId());
        assertEquals(2, versionService.listVersions(planUuid).size());
        assertEquals(60.0, snapshotWeight(versionStorage.getVersionSnapshot(v1.id()).orElseThrow()), 1e-9,
                "发布 v2 后 v1 快照必须原样保留");
        assertEquals(65.0, snapshotWeight(versionStorage.getVersionSnapshot(v2.id()).orElseThrow()), 1e-9);

        // 今天+7 的日程标记完成；今天+14 有已完成训练会话；这两条即使 >= fromDate 也不能被覆盖。
        PlannedWorkoutStore.ScheduledWorkout completedWorkout = workoutOn(today.plusDays(7));
        PlannedWorkoutStore.updateState(completedWorkout.uuid(), PlannedWorkoutStore.STATE_PLANNED,
                PlannedWorkoutStore.STATE_COMPLETED, completedWorkout.revision());
        insertCompletedSession(today.plusDays(14));

        int affected = versionService.applyFutureOnly(planUuid, v2.id(), today.plusDays(1));
        assertEquals(1, affected, "只有今天+21 一条仍为 PLANNED 且没有已完成训练");

        // 历史（今天-7、今天）不动
        assertEquals(60.0, workoutWeight(workoutOn(today.minusDays(7))), 1e-9);
        assertEquals(60.0, workoutWeight(workoutOn(today)), 1e-9);
        assertEquals(v1.id(), workoutOn(today.minusDays(7)).planVersionId());
        // 已完成的未来日程不动
        assertEquals(60.0, workoutWeight(workoutOn(today.plusDays(7))), 1e-9);
        assertEquals(PlannedWorkoutStore.STATE_COMPLETED, workoutOn(today.plusDays(7)).state());
        // 当天已有完成训练的未来日程不动
        assertEquals(60.0, workoutWeight(workoutOn(today.plusDays(14))), 1e-9);
        assertEquals(v1.id(), workoutOn(today.plusDays(14)).planVersionId());
        // 唯一可更新的未来日程：处方、版本、revision 都更新
        PlannedWorkoutStore.ScheduledWorkout future = workoutOn(today.plusDays(21));
        assertEquals(65.0, workoutWeight(future), 1e-9);
        assertEquals(v2.id(), future.planVersionId());
        assertEquals(2, future.revision());
        assertEquals(PlannedWorkoutStore.STATE_PLANNED, future.state());
    }

    @Test
    @DisplayName("applyFutureOnly 再次应用同版本也只做 revision 递增；历史与完成记录不变")
    void applyFutureOnlyIsRepeatable() {
        PlanVersion v1 = versionService.currentVersion(plan).orElseThrow();
        int first = versionService.applyFutureOnly(plan.getUuid(), v1.id(), today.plusDays(1));
        assertEquals(3, first, "今天+7/+14/+21 三条未来 PLANNED 日程都要更新");
        int second = versionService.applyFutureOnly(plan.getUuid(), v1.id(), today.plusDays(1));
        assertEquals(3, second);
        assertEquals(3, workoutOn(today.plusDays(7)).revision());
        assertEquals(1, workoutOn(today).revision(), "早于 fromDate 的历史日程 revision 不变");
        assertEquals(60.0, workoutWeight(workoutOn(today.plusDays(21))), 1e-9);
    }

    @Test
    @DisplayName("未持久化计划不能发布版本；applyFutureOnly 校验版本归属与参数")
    void validatesPublishAndApplyInputs() {
        TrainingPlan unsaved = new TrainingPlan("未保存计划");
        assertEquals(Optional.empty(), versionService.currentVersion(unsaved));
        DomainError noUuid = assertThrows(DomainError.class,
                () -> versionService.publishCurrent(unsaved, "x"));
        assertEquals(DomainError.Code.INVALID, noUuid.getCode());

        PlanVersion v1 = versionService.currentVersion(plan).orElseThrow();
        DomainError missingVersion = assertThrows(DomainError.class,
                () -> versionService.applyFutureOnly(plan.getUuid(), "missing", today));
        assertEquals(DomainError.Code.NOT_FOUND, missingVersion.getCode());

        TrainingPlan other = new TrainingPlan("另一个计划");
        other.addExercise(new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED));
        other.setPlannedSets("深蹲", List.of(benchSet(100.0)));
        planStorage.savePlanDefinition(other);
        PlanVersion otherVersion = versionService.publishCurrent(other, "OTHER");
        DomainError wrongOwner = assertThrows(DomainError.class,
                () -> versionService.applyFutureOnly(plan.getUuid(), otherVersion.id(), today));
        assertEquals(DomainError.Code.INVALID, wrongOwner.getCode());
        DomainError noDate = assertThrows(DomainError.class,
                () -> versionService.applyFutureOnly(plan.getUuid(), v1.id(), null));
        assertEquals(DomainError.Code.INVALID, noDate.getCode());
    }

    @Test
    @DisplayName("现有版本列表按 v1..vN 升序且 latest 等于最后发布")
    void listsVersionsInOrder() {
        plan.setPlannedSets("卧推", List.of(benchSet(62.5)));
        planStorage.savePlanDefinition(plan);
        PlanVersion v2 = versionService.publishCurrent(plan, "V2");
        List<PlanVersion> versions = versionService.listVersions(plan.getUuid());
        assertEquals(List.of(1, 2), versions.stream().map(PlanVersion::version).toList());
        assertEquals(v2.id(), versions.get(versions.size() - 1).id());
        assertEquals(v2.id(), versionService.currentVersion(plan).orElseThrow().id());
        assertFalse(cycle.planVersionId().isBlank());
        assertNotEquals(cycle.planVersionId(), v2.id());
    }
}
