package service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import model.DeletedTrainingSession;
import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.Database;
import storage.RecycleBinStorage;
import storage.TrainingSessionStorage;
import util.StoragePaths;

/**
 * 回收站恢复训练会话：按快照自带的稳定身份恢复，不按日期合并；
 * 同一天的其他来源会话保持不变，重复恢复幂等。
 */
class RecycleBinRestoreTest {

    @TempDir
    static Path tempDir;

    private static final LocalDate DATE = LocalDate.of(2026, 7, 8);

    @BeforeAll
    static void setUp() {
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, tempDir.resolve("data").toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
    }

    @AfterAll
    static void tearDown() {
        Database.resetForTesting();
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
    }

    @BeforeEach
    void clearRecycleBin() {
        new RecycleBinService().clear();
    }

    @Test
    @DisplayName("同日专业+自由会话：恢复专业会话不按日期合并，身份与组级证据完整，自由会话不变")
    void restoreKeepsProfessionalIdentityWithoutMergingSameDayFreeSession() {
        String key = "pro-free";
        Fixture fixture = fixture(key);
        TrainingPlan plan = fixture.plan();
        TrainingSession professional = fixture.professional();
        TrainingSession free = fixture.free();
        TrainingSessionStorage sessionStorage = new TrainingSessionStorage();
        assertTrue(sessionStorage.saveSessionIdempotent(plan, professional) > 0);
        assertTrue(sessionStorage.saveSessionIdempotent(plan, free) > 0);
        assertEquals(2, sessionStorage.loadSessions(plan, DATE).size(), "初始应落库两条同日独立会话");

        RecycleBinService recycle = new RecycleBinService();
        recycle.captureTrainingSession(plan, professional);
        assertEquals(1, recycle.list().size(), "专业会话应进入回收站");

        assertTrue(sessionStorage.deleteSession(plan, professional), "应按会话身份删除专业会话");
        assertTrue(plan.removeSession(professional), "内存也应移除专业会话");
        assertEquals(1, plan.getSessionsByDate(DATE).size(), "删除后内存只剩自由会话");

        long itemId = recycle.list().get(0).id();
        assertTrue(recycle.restore(itemId, plan), "专业会话应恢复成功");
        assertEquals(0, recycle.list().size(), "恢复成功后回收站条目应移除");

        // 恢复的是原来的会话身份，而不是合并进同日另一条会话。
        TrainingSession restored = plan.findSessionByUuid("pro-uuid-" + key);
        assertNotNull(restored, "恢复后的会话必须保留原 uuid");
        assertProfessionalEvidence(restored, key);
        assertEquals(2, plan.getSessionsByDate(DATE).size(), "内存同日仍应是两条独立会话");

        TrainingSession freeAfter = plan.findSessionByUuid("free-uuid-" + key);
        assertNotNull(freeAfter, "同日自由会话必须保留");
        assertSame(free, freeAfter, "恢复不应替换同日自由会话对象");
        assertEquals("自由训练", freeAfter.getTitle());
        assertEquals("free-client-" + key, freeAfter.getClientId());
        assertEquals(1, freeAfter.getRecords().size(), "自由会话记录不能被专业会话恢复污染");

        // 数据库里同日仍是两条独立会话，证据逐项保留。
        List<TrainingSession> dbSessions = sessionStorage.loadAllSessionsList(new TrainingPlan(plan.getName()));
        assertEquals(2, dbSessions.size(), "数据库同日仍应是两条独立会话");
        assertProfessionalEvidence(byUuid(dbSessions, "pro-uuid-" + key), key);
        TrainingSession dbFree = byUuid(dbSessions, "free-uuid-" + key);
        assertEquals("free-client-" + key, dbFree.getClientId());
        assertEquals("自由训练", dbFree.getTitle());
        assertEquals(1, dbFree.getRecords().size(), "自由会话的数据库记录不应被合并");
    }

    @Test
    @DisplayName("同一快照重复恢复：restoreSession 返回同一 ID，数据库与内存都不重复")
    void restoreSameSnapshotTwiceKeepsSingleSession() {
        String key = "idem";
        Fixture fixture = fixture(key);
        TrainingPlan plan = fixture.plan();
        TrainingSessionStorage sessionStorage = new TrainingSessionStorage();
        assertTrue(sessionStorage.saveSessionIdempotent(plan, fixture.professional()) > 0);
        assertTrue(sessionStorage.saveSessionIdempotent(plan, fixture.free()) > 0);

        RecycleBinService recycle = new RecycleBinService();
        recycle.captureTrainingSession(plan, fixture.professional());
        RecycleBinStorage.RecycleItem item = recycle.list().get(0);
        DeletedTrainingSession decoded = RecycleBinStorage.decode(item.payload(), DeletedTrainingSession.class);
        assertNotNull(decoded, "回收站快照应可解码");
        TrainingSession snapshot = decoded.session();
        assertNotNull(snapshot);

        assertTrue(sessionStorage.deleteSession(plan, fixture.professional()));
        assertTrue(plan.removeSession(fixture.professional()));
        assertTrue(recycle.restore(item.id(), plan));

        int restoredId = sessionStorage.findSessionIdByClientId(plan.getName(), "pro-client-" + key);
        assertTrue(restoredId > 0, "恢复后应能按 clientId 找到会话");
        // 用同一快照再次恢复：同 uuid/clientId 幂等返回既有 ID，不新增、不合并。
        assertEquals(restoredId, sessionStorage.restoreSession(plan, snapshot));

        List<TrainingSession> dbSessions = sessionStorage.loadAllSessionsList(new TrainingPlan(plan.getName()));
        assertEquals(2, dbSessions.size(), "重复恢复后数据库仍只有两条同日会话");
        assertEquals(1, dbSessions.stream()
                .filter(session -> ("pro-uuid-" + key).equals(session.getUuid())).count());
        assertEquals(2, plan.getSessionsByDate(DATE).size(), "内存不得重复添加同一身份会话");
        assertEquals(0, recycle.list().size(), "恢复成功后回收站条目已移除");
    }

    @Test
    @DisplayName("内存已存在同一身份时恢复不重复添加，只重建数据库会话")
    void restoreDoesNotDuplicateIdentityAlreadyInPlanMemory() {
        String key = "mem";
        Fixture fixture = fixture(key);
        TrainingPlan plan = fixture.plan();
        TrainingSessionStorage sessionStorage = new TrainingSessionStorage();
        assertTrue(sessionStorage.saveSessionIdempotent(plan, fixture.professional()) > 0);
        assertTrue(sessionStorage.saveSessionIdempotent(plan, fixture.free()) > 0);

        RecycleBinService recycle = new RecycleBinService();
        recycle.captureTrainingSession(plan, fixture.professional());
        long itemId = recycle.list().get(0).id();
        assertTrue(sessionStorage.deleteSession(plan, fixture.professional()));
        // 故意保留内存中的专业会话：恢复只补数据库，不得重复加入 plan。
        assertTrue(recycle.restore(itemId, plan));

        assertEquals(2, plan.getSessionsByDate(DATE).size(), "内存已存在同一身份时不得重复添加");
        assertEquals(1, plan.getSessionsByDate(DATE).stream()
                .filter(session -> ("pro-uuid-" + key).equals(session.getUuid())).count());
        assertEquals(2, sessionStorage.loadAllSessionsList(new TrainingPlan(plan.getName())).size());
    }

    @Test
    @DisplayName("恢复失败时保留回收站条目，不因异常删除快照")
    void failedRestoreKeepsRecycleItem() {
        TrainingPlan plan = new TrainingPlan("回收站恢复测试-fail");
        // 空会话无法恢复：restoreSession 抛异常，回收站条目必须原样保留。
        new RecycleBinStorage().add(RecycleBinStorage.TYPE_TRAINING, "空会话",
                new DeletedTrainingSession(plan.getName(), new TrainingSession(DATE, "空会话")));
        RecycleBinService recycle = new RecycleBinService();
        long itemId = recycle.list().get(0).id();

        assertFalse(recycle.restore(itemId, plan), "空快照不应恢复成功");
        assertEquals(1, recycle.list().size(), "恢复失败不得删除回收站条目");
    }

    @Test
    @DisplayName("UI 删除顺序：删库成功后捕获快照，恢复仍保留原身份与组级证据")
    void captureAfterDeleteInUiOrderRestoresIdentity() {
        String key = "ui-order";
        Fixture fixture = fixture(key);
        TrainingPlan plan = fixture.plan();
        TrainingSession professional = fixture.professional();
        TrainingSessionStorage sessionStorage = new TrainingSessionStorage();
        assertTrue(sessionStorage.saveSessionIdempotent(plan, professional) > 0);
        assertTrue(sessionStorage.saveSessionIdempotent(plan, fixture.free()) > 0);

        // MainView 删除路径：先按身份删库，成功后才把内存快照放进回收站。
        assertTrue(sessionStorage.deleteSession(plan, professional));
        assertTrue(plan.removeSession(professional));
        RecycleBinService recycle = new RecycleBinService();
        recycle.captureTrainingSession(plan, professional);
        assertEquals(1, recycle.list().size());

        assertTrue(recycle.restore(recycle.list().get(0).id(), plan));
        TrainingSession restored = plan.findSessionByUuid("pro-uuid-" + key);
        assertNotNull(restored, "按 UI 顺序捕获的快照也必须能按原身份恢复");
        assertProfessionalEvidence(restored, key);
        List<TrainingSession> dbSessions = sessionStorage.loadAllSessionsList(new TrainingPlan(plan.getName()));
        assertEquals(2, dbSessions.size(), "恢复后数据库仍应是同日两条独立会话");
        assertProfessionalEvidence(byUuid(dbSessions, "pro-uuid-" + key), key);
    }

    /** 同一计划里构造「同日专业干预 + 自由训练」两条会话，key 保证身份在整库唯一。 */
    private static Fixture fixture(String key) {
        TrainingPlan plan = new TrainingPlan("回收站恢复测试-" + key);
        Exercise squat = new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED);
        plan.addExercise(squat);

        TrainingSession professional = new TrainingSession(DATE, "专业干预 · 下肢");
        professional.setUuid("pro-uuid-" + key);
        professional.setClientId("pro-client-" + key);
        professional.setStatus(TrainingSession.STATUS_COMPLETED);
        professional.setLocalStartedAt(DATE + "T08:00:00+08:00");
        professional.setEndedAt(DATE + "T09:15:00+08:00");
        professional.setZoneId("Asia/Shanghai");
        professional.setRevision(3);
        professional.setSourceWorkoutUuid("workout-uuid-" + key);
        professional.setSourcePrescriptionRevision(2);
        professional.setSourcePlannedDate(DATE.minusDays(1));
        TrainingRecord record = new TrainingRecord(squat, List.of(
                completedSet(100.0, 5, "set-uuid-1-" + key, "set-client-1-" + key, DATE + "T08:30:00+08:00"),
                completedSet(105.0, 3, "set-uuid-2-" + key, "set-client-2-" + key, DATE + "T08:50:00+08:00")),
                8.0, 0.0);
        record.setUuid("record-uuid-" + key);
        record.setRestSeconds(120);
        professional.addRecord(record);
        plan.addSession(professional);

        TrainingSession free = new TrainingSession(DATE, "自由训练");
        free.setUuid("free-uuid-" + key);
        free.setClientId("free-client-" + key);
        free.addRecord(new TrainingRecord(squat, 80.0, 8, 2, 8.0, 0.0));
        plan.addSession(free);

        return new Fixture(plan, professional, free);
    }

    private static TrainingSet completedSet(double weight, int reps, String uuid, String clientId,
                                           String completedAt) {
        TrainingSet set = new TrainingSet(weight, reps);
        set.setUuid(uuid);
        set.setClientId(clientId);
        set.setState(TrainingSet.STATE_COMPLETED);
        set.setRevision(2);
        set.setCompletedAt(completedAt);
        set.setRpe(8.5);
        set.setRir(1.0);
        set.setRestSeconds(120);
        return set;
    }

    /** 逐项核对专业干预会话的来源、时间线、会话身份与组级证据。 */
    private static void assertProfessionalEvidence(TrainingSession session, String key) {
        assertEquals("pro-uuid-" + key, session.getUuid(), "恢复后 uuid 必须保持不变");
        assertEquals("pro-client-" + key, session.getClientId(), "恢复后 clientId 必须保持不变");
        assertEquals(DATE, session.getDate());
        assertEquals("专业干预 · 下肢", session.getTitle());
        assertEquals(TrainingSession.STATUS_COMPLETED, session.getStatus());
        assertEquals("workout-uuid-" + key, session.getSourceWorkoutUuid());
        assertEquals(2, session.getSourcePrescriptionRevision());
        assertEquals(DATE.minusDays(1), session.getSourcePlannedDate());
        assertEquals(DATE + "T08:00:00+08:00", session.getLocalStartedAt());
        assertEquals(DATE + "T09:15:00+08:00", session.getEndedAt());
        assertEquals("Asia/Shanghai", session.getZoneId());
        assertEquals(3, session.getRevision());

        assertEquals(1, session.getRecords().size());
        TrainingRecord record = session.getRecords().get(0);
        assertEquals("record-uuid-" + key, record.getUuid());
        assertEquals("深蹲", record.getExercise().getName());
        assertEquals(8.0, record.getRpe(), 1e-9);
        assertEquals(120, record.getRestSeconds());
        assertEquals(2, record.getSets().size());
        assertCompletedSet(record.getSets().get(0), "set-uuid-1-" + key, "set-client-1-" + key,
                100.0, 5, DATE + "T08:30:00+08:00");
        assertCompletedSet(record.getSets().get(1), "set-uuid-2-" + key, "set-client-2-" + key,
                105.0, 3, DATE + "T08:50:00+08:00");
    }

    private static void assertCompletedSet(TrainingSet set, String uuid, String clientId,
                                           double weight, int reps, String completedAt) {
        assertEquals(uuid, set.getUuid());
        assertEquals(clientId, set.getClientId());
        assertEquals(TrainingSet.STATE_COMPLETED, set.getState());
        assertEquals(2, set.getRevision());
        assertEquals(completedAt, set.getCompletedAt());
        assertEquals(weight, set.getWeight(), 1e-9);
        assertEquals(reps, set.getReps());
        assertEquals(8.5, set.getRpe(), 1e-9);
        assertEquals(1.0, set.getRir(), 1e-9);
        assertEquals(120, set.getRestSeconds());
    }

    private static TrainingSession byUuid(List<TrainingSession> sessions, String uuid) {
        return sessions.stream().filter(session -> uuid.equals(session.getUuid())).findFirst()
                .orElseThrow(() -> new AssertionError("找不到会话：" + uuid));
    }

    /** 测试夹具：同一计划、同一天的一条专业干预会话与一条自由训练会话。 */
    private record Fixture(TrainingPlan plan, TrainingSession professional, TrainingSession free) {
    }
}
