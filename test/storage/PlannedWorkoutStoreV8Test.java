package storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import application.DomainError;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import service.PlannedWorkoutStore;
import service.PlannedWorkoutStore.NewScheduledWorkout;
import service.PlannedWorkoutStore.PlannedExercise;
import service.PlannedWorkoutStore.PlannedWorkout;
import service.PlannedWorkoutStore.ScheduledWorkout;
import util.StoragePaths;

/**
 * {@link PlannedWorkoutStore} v8 扩展集成测试（M2 TR-01）：uuid/revision/处方 CAS、未来查询、旧接口兼容。
 */
class PlannedWorkoutStoreV8Test {

    private static final String PLAN = "计划A";
    private static final String PRESCRIPTION_1 = "{\"planVersionId\":\"ver-1\",\"exercises\":[]}";
    private static final String PRESCRIPTION_2 = "{\"planVersionId\":\"ver-2\",\"exercises\":[]}";

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() throws Exception {
        Path dataDir = tempDir.resolve("data");
        Files.createDirectories(dataDir);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, dataDir.toString());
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

    private static NewScheduledWorkout workout(LocalDate date) {
        return new NewScheduledWorkout(PLAN, date, "W1D1", "DAY", "ver-1", PRESCRIPTION_1,
                List.of(new PlannedExercise("卧推", 3, 8, 8.0, 60.5)), PlannedWorkoutStore.STATE_PLANNED);
    }

    private static String insert(NewScheduledWorkout workout) {
        return Database.inTransaction(connection -> PlannedWorkoutStore.insertScheduled(connection, workout),
                "测试插入日程失败");
    }

    @Test
    @DisplayName("新写入含 uuid/revision/处方快照，loadScheduled/legacy load 都能读到")
    void insertsAndLoadsScheduledWorkout() {
        LocalDate today = LocalDate.now();
        String uuid1 = insert(workout(today.plusDays(1)));
        String uuid2 = insert(workout(today.plusDays(2)));
        assertNotNull(uuid1);
        assertNotNull(uuid2);

        List<ScheduledWorkout> workouts = PlannedWorkoutStore.loadScheduled(PLAN);
        assertEquals(2, workouts.size());
        ScheduledWorkout first = workouts.get(0);
        assertEquals(uuid1, first.uuid());
        assertEquals(PLAN, first.planName());
        assertEquals(today.plusDays(1), first.date());
        assertEquals("ver-1", first.planVersionId());
        assertEquals(PRESCRIPTION_1, first.prescriptionJson());
        assertEquals(PlannedWorkoutStore.STATE_PLANNED, first.state());
        assertEquals(1, first.revision());
        assertEquals(1, first.exercises().size());
        assertEquals(60.5, first.exercises().get(0).weight(), 1e-9);

        assertEquals(uuid1, PlannedWorkoutStore.findByUuid(uuid1).orElseThrow().uuid());
        assertTrue(PlannedWorkoutStore.findByUuid("missing").isEmpty());

        List<PlannedWorkout> legacy = PlannedWorkoutStore.load(PLAN);
        assertEquals(2, legacy.size(), "旧页面读取路径必须能看到新日程");
        assertEquals(today.plusDays(1), legacy.get(0).date());
        assertEquals("卧推", legacy.get(0).exercises().get(0).name());
        assertTrue(PlannedWorkoutStore.onDate(PLAN, today.plusDays(2)).isPresent());
    }

    @Test
    @DisplayName("updatePrescriptionJson CAS：revision 不匹配抛 CONFLICT 且不改数据")
    void updatesPrescriptionWithCas() {
        LocalDate date = LocalDate.now().plusDays(1);
        String uuid = insert(workout(date));

        assertEquals(2, PlannedWorkoutStore.updatePrescriptionJson(uuid, 1, PRESCRIPTION_2));
        ScheduledWorkout updated = PlannedWorkoutStore.findByUuid(uuid).orElseThrow();
        assertEquals(PRESCRIPTION_2, updated.prescriptionJson());
        assertEquals(2, updated.revision());

        DomainError conflict = assertThrows(DomainError.class,
                () -> PlannedWorkoutStore.updatePrescriptionJson(uuid, 1, PRESCRIPTION_1));
        assertEquals(DomainError.Code.CONFLICT, conflict.getCode());
        ScheduledWorkout stillUpdated = PlannedWorkoutStore.findByUuid(uuid).orElseThrow();
        assertEquals(PRESCRIPTION_2, stillUpdated.prescriptionJson(), "CAS 冲突不得覆盖数据");
        assertEquals(2, stillUpdated.revision());

        DomainError notFound = assertThrows(DomainError.class,
                () -> PlannedWorkoutStore.updatePrescriptionJson("missing", 1, PRESCRIPTION_1));
        assertEquals(DomainError.Code.NOT_FOUND, notFound.getCode());
        DomainError invalid = assertThrows(DomainError.class,
                () -> PlannedWorkoutStore.updatePrescriptionJson(uuid, 0, PRESCRIPTION_1));
        assertEquals(DomainError.Code.INVALID, invalid.getCode());

        assertEquals(3, PlannedWorkoutStore.updatePrescriptionJson(uuid, 2, PRESCRIPTION_1, "ver-2"));
        assertEquals("ver-2", PlannedWorkoutStore.findByUuid(uuid).orElseThrow().planVersionId());
    }

    @Test
    @DisplayName("updateState CAS：期望状态/revision 同时校验")
    void updatesStateWithCas() {
        LocalDate date = LocalDate.now().plusDays(1);
        String uuid = insert(workout(date));

        assertEquals(2, PlannedWorkoutStore.updateState(uuid, PlannedWorkoutStore.STATE_PLANNED,
                PlannedWorkoutStore.STATE_COMPLETED, 1));
        assertEquals(PlannedWorkoutStore.STATE_COMPLETED,
                PlannedWorkoutStore.findByUuid(uuid).orElseThrow().state());

        DomainError wrongState = assertThrows(DomainError.class,
                () -> PlannedWorkoutStore.updateState(uuid, PlannedWorkoutStore.STATE_PLANNED,
                        PlannedWorkoutStore.STATE_SKIPPED, 2));
        assertEquals(DomainError.Code.CONFLICT, wrongState.getCode());
        assertEquals(PlannedWorkoutStore.STATE_COMPLETED,
                PlannedWorkoutStore.findByUuid(uuid).orElseThrow().state(), "冲突不得改状态");

        DomainError wrongRevision = assertThrows(DomainError.class,
                () -> PlannedWorkoutStore.updateState(uuid, PlannedWorkoutStore.STATE_COMPLETED,
                        PlannedWorkoutStore.STATE_CANCELED, 1));
        assertEquals(DomainError.Code.CONFLICT, wrongRevision.getCode());

        DomainError notFound = assertThrows(DomainError.class,
                () -> PlannedWorkoutStore.updateState("missing", PlannedWorkoutStore.STATE_PLANNED,
                        PlannedWorkoutStore.STATE_SKIPPED, 1));
        assertEquals(DomainError.Code.NOT_FOUND, notFound.getCode());
    }

    @Test
    @DisplayName("futureOnOrAfter 只返回 fromDate 起仍为 PLANNED 的日程")
    void queriesFuturePlannedWorkouts() {
        LocalDate today = LocalDate.now();
        String uuid1 = insert(workout(today.plusDays(1)));
        String uuid2 = insert(workout(today.plusDays(2)));
        insert(workout(today.minusDays(5)));
        PlannedWorkoutStore.updateState(uuid2, PlannedWorkoutStore.STATE_PLANNED,
                PlannedWorkoutStore.STATE_COMPLETED, 1);

        List<ScheduledWorkout> future = PlannedWorkoutStore.futureOnOrAfter(PLAN, today);
        assertEquals(1, future.size());
        assertEquals(uuid1, future.get(0).uuid());
        assertTrue(PlannedWorkoutStore.futureOnOrAfter(PLAN, today.plusDays(10)).isEmpty());
    }

    @Test
    @DisplayName("旧 save/load/onDate 行为不变；旧行由触发器补 uuid 并按 PLANNED/revision=1 读取")
    void legacySaveStillWorks() {
        LocalDate date = LocalDate.now().plusDays(3);
        PlannedWorkoutStore.save(PLAN, List.of(new PlannedWorkout(date, "push",
                List.of(new PlannedExercise("深蹲", 4, 5, 8.5, 100)))));

        List<PlannedWorkout> legacy = PlannedWorkoutStore.load(PLAN);
        assertEquals(1, legacy.size());
        assertEquals(date, legacy.get(0).date());
        assertEquals("push", legacy.get(0).focus());
        assertTrue(PlannedWorkoutStore.onDate(PLAN, date).isPresent());

        List<ScheduledWorkout> scheduled = PlannedWorkoutStore.loadScheduled(PLAN);
        assertEquals(1, scheduled.size());
        assertNotNull(scheduled.get(0).uuid(), "v8 触发器应为旧 INSERT 补 uuid");
        assertEquals(PlannedWorkoutStore.STATE_PLANNED, scheduled.get(0).state());
        assertEquals(1, scheduled.get(0).revision());
        assertNull(scheduled.get(0).prescriptionJson(), "旧写入没有处方快照");
    }

    @Test
    @DisplayName("同一计划同一天允许存在多条日程（各自稳定 UUID/revision）")
    void allowsMultipleSchedulesOnSameDate() {
        LocalDate date = LocalDate.now().plusDays(1);
        String first = insert(workout(date));
        String second = insert(workout(date));
        assertNotEquals(first, second, "同日两条日程必须各自有独立 UUID");
        List<ScheduledWorkout> scheduled = PlannedWorkoutStore.loadScheduled(PLAN);
        assertEquals(2, scheduled.size());
        assertEquals(2, scheduled.stream().map(ScheduledWorkout::uuid).distinct().count());
        assertTrue(scheduled.stream().allMatch(item -> date.equals(item.date())));
    }

    @Test
    @DisplayName("deleteScheduled 同时删除旧动作镜像")
    void deletesScheduledWithLegacyExercises() {
        LocalDate date = LocalDate.now().plusDays(1);
        String uuid = insert(workout(date));
        boolean deleted = Database.inTransaction(
                connection -> PlannedWorkoutStore.deleteScheduled(connection, uuid), "测试删除失败");
        assertTrue(deleted);
        assertTrue(PlannedWorkoutStore.findByUuid(uuid).isEmpty());
        boolean secondDelete = Database.inTransaction(
                connection -> PlannedWorkoutStore.deleteScheduled(connection, uuid), "测试删除失败");
        assertFalse(secondDelete);
        assertTrue(PlannedWorkoutStore.load(PLAN).isEmpty());
    }
}
