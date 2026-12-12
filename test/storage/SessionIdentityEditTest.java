package storage;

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
import util.StoragePaths;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * V20 会话身份：编辑必须按 uuid/clientId 原位更新，允许改日期，不能按日期合并/覆盖同日其他来源。
 */
class SessionIdentityEditTest {

    private static final LocalDate DAY = LocalDate.of(2026, 3, 10);

    @TempDir
    Path tempDir;

    private TrainingPlan plan;
    private TrainingSessionStorage storage;

    @BeforeEach
    void setUp() throws Exception {
        Path data = tempDir.resolve("data");
        Files.createDirectories(data);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, data.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        plan = new TrainingPlan("Identity Plan");
        plan.addExercise(new Exercise("Bench Press", MuscleGroup.CHEST, ExerciseType.WEIGHTED));
        new DatabaseTrainingPlanStorage().savePlanDefinition(plan);
        storage = new TrainingSessionStorage();
    }

    @AfterEach
    void tearDown() {
        Database.resetForTesting();
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
    }

    @Test
    @DisplayName("同日三个来源会话分别按身份编辑；改期保留来源/计划日期/实际时间/组级证据")
    void editsEachSourceByIdentityWithoutMerging() {
        TrainingSession a = professional("client-a", "uuid-a", "src-a", 2, DAY.minusDays(2), 60);
        TrainingSession b = professional("client-b", "uuid-b", "src-b", 1, DAY.minusDays(1), 70);
        TrainingSession c = free("client-c", "uuid-c", DAY, 40);
        persist(a, b, c);

        TrainingPlan reloaded = reload();
        TrainingSession loadedA = reloaded.findSessionByUuid("uuid-a");
        TrainingSession loadedB = reloaded.findSessionByUuid("uuid-b");
        TrainingSession loadedC = reloaded.findSessionByUuid("uuid-c");
        assertNotNull(loadedA);
        assertNotNull(loadedB);
        assertNotNull(loadedC);

        // 三条同一天：分别编辑标题，必须只改各自对象。
        editTitle(loadedA, "A edited");
        editTitle(loadedB, "B edited");
        editTitle(loadedC, "C edited");
        TrainingPlan afterRename = reload();
        assertEquals(3, afterRename.getSessionsByDate(DAY).size());
        assertEquals("A edited", afterRename.findSessionByUuid("uuid-a").getTitle());
        assertEquals("B edited", afterRename.findSessionByUuid("uuid-b").getTitle());
        assertEquals("C edited", afterRename.findSessionByUuid("uuid-c").getTitle());

        // A 改到另一天：只移动 A，来源/计划日期/时间线/组级证据全部保留。
        TrainingPlan beforeMove = reload();
        TrainingSession originalA = beforeMove.findSessionByUuid("uuid-a");
        LocalDate newDate = DAY.plusDays(5);
        TrainingSession movedA = originalA.copyForEdit(newDate, "A moved", originalA.getRecords());
        storage.updateSessionByIdentity(beforeMove, originalA, movedA);

        TrainingPlan afterMove = reload();
        assertEquals(3, afterMove.getSessions().size(), "改期不能在原日期或新日期产生重复记录");
        TrainingSession moved = afterMove.findSessionByUuid("uuid-a");
        assertNotNull(moved);
        assertEquals(newDate, moved.getDate());
        assertEquals("src-a", moved.getSourceWorkoutUuid());
        assertEquals(2, moved.getSourcePrescriptionRevision());
        assertEquals(DAY.minusDays(2), moved.getSourcePlannedDate());
        assertEquals("2026-03-01T08:00:00Z", moved.getLocalStartedAt());
        assertEquals("2026-03-01T09:00:00Z", moved.getEndedAt());
        assertEquals("Asia/Shanghai", moved.getZoneId());
        assertEquals(3, moved.getRevision());
        TrainingSet movedSet = moved.getRecords().get(0).getSets().get(0);
        assertEquals("set-uuid-a", movedSet.getUuid());
        assertEquals("set-client-a", movedSet.getClientId());
        assertEquals(TrainingSet.STATE_COMPLETED, movedSet.getState());
        assertEquals(2, movedSet.getRevision());
        assertEquals("2026-03-01T08:30:00Z", movedSet.getCompletedAt());
        assertEquals("rec-uuid-a", moved.getRecords().get(0).getUuid());
        // 同日其他来源不受影响。
        assertEquals(2, afterMove.getSessionsByDate(DAY).size());
        assertEquals("src-b", afterMove.findSessionByUuid("uuid-b").getSourceWorkoutUuid());
        assertEquals("B edited", afterMove.findSessionByUuid("uuid-b").getTitle());
        assertNull(afterMove.findSessionByUuid("uuid-c").getSourceWorkoutUuid());
    }

    @Test
    @DisplayName("修改历史记录日期时不与目标日期的其他来源合并记录")
    void movingDateDoesNotMergeOtherSources() {
        persist(professional("client-move", "uuid-move", "src-move", 1, DAY.minusDays(3), 80),
                professional("client-target", "uuid-target", "src-target", 1, DAY, 60));
        TrainingPlan before = reload();
        TrainingSession moving = before.findSessionByUuid("uuid-move");
        TrainingSession target = before.findSessionByUuid("uuid-target");
        assertEquals(1, target.getRecords().size());
        int targetRecordSets = target.getRecords().get(0).getSets().size();

        TrainingSession moved = moving.copyForEdit(DAY, "moved", moving.getRecords());
        storage.updateSessionByIdentity(before, moving, moved);

        TrainingPlan after = reload();
        List<TrainingSession> onTargetDay = after.getSessionsByDate(DAY);
        assertEquals(2, onTargetDay.size(), "目标日期应保留两条独立会话");
        TrainingSession targetAfter = after.findSessionByUuid("uuid-target");
        assertEquals("src-target", targetAfter.getSourceWorkoutUuid());
        assertEquals(1, targetAfter.getRecords().size(), "另一来源的记录不得被合并进目标会话");
        assertEquals(targetRecordSets, targetAfter.getRecords().get(0).getSets().size());
        TrainingSession movedAfter = after.findSessionByUuid("uuid-move");
        assertEquals("src-move", movedAfter.getSourceWorkoutUuid());
        assertEquals(1, movedAfter.getRecords().size(), "被编辑会话只保留自己的记录");
    }

    @Test
    @DisplayName("同日两个自由会话按 uuid 独立编辑")
    void sameDayFreeSessionsEditIndependently() {
        persist(free("client-free-1", "uuid-free-1", DAY, 40),
                free("client-free-2", "uuid-free-2", DAY, 50));
        TrainingPlan before = reload();
        TrainingSession second = before.findSessionByUuid("uuid-free-2");
        TrainingSession edited = second.copyForEdit(DAY, "second edited",
                List.of(record("Bench Press", 55, 5)));
        storage.updateSessionByIdentity(before, second, edited);

        TrainingPlan after = reload();
        assertEquals(2, after.getSessionsByDate(DAY).size());
        TrainingSession first = after.findSessionByUuid("uuid-free-1");
        assertEquals(40.0, first.getRecords().get(0).getSets().get(0).getWeight(), 1e-9,
                "同日另一个自由会话不得被覆盖");
        TrainingSession secondAfter = after.findSessionByUuid("uuid-free-2");
        assertEquals("second edited", secondAfter.getTitle());
        assertEquals(55.0, secondAfter.getRecords().get(0).getSets().get(0).getWeight(), 1e-9);
    }

    @Test
    @DisplayName("身份缺失或不存在时拒绝按日期覆盖且不写库")
    void rejectsMissingIdentityWithoutWriting() {
        persist(free("client-existing", "uuid-existing", DAY, 40));
        int before = reload().getSessions().size();
        TrainingSession detached = free("client-detached", null, DAY, 50);
        detached.setClientId(null);
        TrainingSession updated = detached.copyForEdit(DAY.plusDays(1), "nope",
                List.of(record("Bench Press", 50, 5)));
        assertThrows(StorageException.class, () -> storage.updateSessionByIdentity(plan, detached, updated));
        TrainingPlan after = reload();
        assertEquals(before, after.getSessions().size(), "拒绝时不得插入或覆盖任何会话");
        assertNull(after.findSessionByUuid("uuid-detached"));
    }

    @Test
    @DisplayName("返回的会话 ID 与身份一致，重复读取不会产生重复记录")
    void updateIsAtomicAndIdempotentRead() {
        persist(free("client-atomic", "uuid-atomic", DAY, 40));
        TrainingPlan before = reload();
        TrainingSession original = before.findSessionByUuid("uuid-atomic");
        TrainingSession updated = original.copyForEdit(DAY, "atomic", List.of(record("Bench Press", 45, 6)));
        int id = storage.updateSessionByIdentity(before, original, updated);
        assertTrue(id > 0);
        List<TrainingSession> sessions = reload().getSessions();
        assertEquals(1, sessions.size());
        assertEquals("uuid-atomic", sessions.get(0).getUuid());
        assertEquals(45.0, sessions.get(0).getRecords().get(0).getSets().get(0).getWeight(), 1e-9);
    }

    private void editTitle(TrainingSession session, String title) {
        TrainingSession updated = session.copyForEdit(session.getDate(), title, session.getRecords());
        storage.updateSessionByIdentity(plan, session, updated);
    }

    private void persist(TrainingSession... sessions) {
        for (TrainingSession session : sessions) {
            assertTrue(storage.saveSessionIdempotent(plan, session) > 0);
        }
    }

    private TrainingPlan reload() {
        TrainingPlan loaded = new TrainingPlan("Identity Plan");
        storage.loadAllSessions(loaded);
        return loaded;
    }

    private static TrainingSession professional(String clientId, String uuid, String sourceUuid,
                                               int sourceRevision, LocalDate plannedDate, double weight) {
        TrainingSession session = new TrainingSession(DAY, "session " + clientId);
        session.setClientId(clientId);
        session.setUuid(uuid);
        session.setStatus(TrainingSession.STATUS_COMPLETED);
        session.setRevision(3);
        session.setSourceWorkoutUuid(sourceUuid);
        session.setSourcePrescriptionRevision(sourceRevision);
        session.setSourcePlannedDate(plannedDate);
        session.setLocalStartedAt("2026-03-01T08:00:00Z");
        session.setEndedAt("2026-03-01T09:00:00Z");
        session.setZoneId("Asia/Shanghai");
        TrainingSet set = new TrainingSet(weight, 8);
        String suffix = uuid.substring(uuid.length() - 1);
        set.setUuid("set-uuid-" + suffix);
        set.setClientId("set-client-" + suffix);
        set.setState(TrainingSet.STATE_COMPLETED);
        set.setRevision(2);
        set.setCompletedAt("2026-03-01T08:30:00Z");
        TrainingRecord record = new TrainingRecord(planExercise(), List.of(set), 8.0, 0.0);
        record.setUuid("rec-uuid-" + suffix);
        session.addRecord(record);
        return session;
    }

    private static TrainingSession free(String clientId, String uuid, LocalDate date, double weight) {
        TrainingSession session = new TrainingSession(date, "free " + clientId);
        session.setClientId(clientId);
        session.setUuid(uuid);
        session.setStatus(TrainingSession.STATUS_COMPLETED);
        session.setRevision(1);
        session.addRecord(record("Bench Press", weight, 8));
        return session;
    }

    private static TrainingSet completedSet(double weight, int reps) {
        TrainingSet set = new TrainingSet(weight, reps);
        set.setState(TrainingSet.STATE_COMPLETED);
        return set;
    }

    private static TrainingRecord record(String exercise, double weight, int reps) {
        return new TrainingRecord(planExercise(), List.of(completedSet(weight, reps)), 8.0, 0.0);
    }

    private static Exercise planExercise() {
        return new Exercise("Bench Press", MuscleGroup.CHEST, ExerciseType.WEIGHTED);
    }
}