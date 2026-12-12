package storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import model.BodyMeasurement;
import model.DietEntry;
import service.RecycleBinService;
import model.FavoriteFood;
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
import util.StoragePaths;

/**
 * 数据库存储层集成测试。
 *
 * <p>用临时数据目录跑真实 SQLite，锁定：
 * <ul>
 *   <li>连接级 PRAGMA：{@code foreign_keys=ON}、{@code busy_timeout}；</li>
 *   <li>索引与唯一约束确实创建；</li>
 *   <li>训练会话/记录/组可以完整保存、加载；</li>
 *   <li>删除计划会级联清理会话与明细，不再产生孤儿数据；</li>
 *   <li>同一日期身体数据是覆盖更新而不是重复插入；</li>
 *   <li>写失败会抛出 {@link StorageException}，不再静默返回 -1。</li>
 * </ul>
 */
class StorageIntegrationTest {

    @TempDir
    static Path tempDir;

    @BeforeAll
    static void setUp() {
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, tempDir.resolve("data").toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        try (Connection conn = Database.getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.executeUpdate("DELETE FROM body_data");
        } catch (Exception e) {
            throw new IllegalStateException("清理测试身体数据失败", e);
        }
    }

    @AfterAll
    static void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
    }

    private static TrainingPlan planWithSession(String planName, LocalDate date) {
        TrainingPlan plan = new TrainingPlan(planName);
        Exercise squat = new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED);
        plan.addExercise(squat);
        TrainingSession session = new TrainingSession(date);
        session.addRecord(new model.TrainingRecord(squat, 100, 5, 3, 8, 0));
        plan.addSession(session);
        return plan;
    }

    private static int count(String sql, String planName) throws Exception {
        try (Connection conn = Database.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {
            stmt.setString(1, planName);
            try (ResultSet rs = stmt.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    @Test
    @DisplayName("连接级 PRAGMA 与索引/唯一约束已生效")
    void pragmasAndIndexes() throws Exception {
        try (Connection conn = Database.getConnection();
             Statement stmt = conn.createStatement()) {
            try (ResultSet rs = stmt.executeQuery("PRAGMA foreign_keys")) {
                assertTrue(rs.next());
                assertEquals(1, rs.getInt(1), "foreign_keys 必须开启");
            }
            List<String> indexes = new ArrayList<>();
            try (ResultSet rs = stmt.executeQuery(
                    "SELECT name FROM sqlite_master WHERE type='index' AND name NOT LIKE 'sqlite_%'")) {
                while (rs.next()) {
                    indexes.add(rs.getString(1));
                }
            }
            assertTrue(indexes.contains("idx_session_plan_date"), "缺少会话索引：" + indexes);
            assertTrue(indexes.contains("idx_record_session"));
            assertTrue(indexes.contains("idx_set_record"));
            assertTrue(indexes.contains("ux_plan_name"));
            assertTrue(indexes.contains("ux_body_user_date"));
        }
        assertEquals("ok", Database.integrityCheck());
    }

    @Test
    @DisplayName("训练会话保存后可完整加载，删除计划会级联删除明细")
    void sessionRoundTripAndCascadeDelete() throws Exception {
        String planName = "集成测试计划A";
        LocalDate date = LocalDate.of(2026, 1, 5);
        TrainingPlan plan = planWithSession(planName, date);
        TrainingSessionStorage sessionStorage = new TrainingSessionStorage();

        int sessionId = sessionStorage.saveSession(plan, plan.getSessions().get(0));
        assertTrue(sessionId > 0, "保存会话应返回有效ID");
        assertTrue(sessionStorage.sessionExists(plan, plan.getSessions().get(0)));

        List<LocalDate> dates = sessionStorage.loadSessionDates(planName);
        assertTrue(dates.contains(date), "应能按计划名加载到会话日期：" + dates);

        TrainingSession loaded = sessionStorage.loadSession(plan, date);
        assertNotNull(loaded);
        assertEquals(1, loaded.getRecords().size());
        assertEquals(3, loaded.getRecords().get(0).getSets().size());
        assertEquals(100, loaded.getRecords().get(0).getSets().get(0).getWeight());

        // 重复保存同一天会话应该是更新而不是新增
        int sameId = sessionStorage.saveSession(plan, plan.getSessions().get(0));
        assertEquals(sessionId, sameId, "同一计划同一天应更新原会话");

        DatabaseTrainingPlanStorage planStorage = new DatabaseTrainingPlanStorage();
        assertTrue(planStorage.planExists(planName));
        assertTrue(planStorage.deletePlanByName(planName));

        assertEquals(0, count("SELECT COUNT(*) FROM training_plan WHERE name = ?", planName));
        assertEquals(0, count(
                "SELECT COUNT(*) FROM training_session s JOIN training_plan p ON s.plan_id = p.id WHERE p.name = ?",
                planName));
        assertEquals(0, count(
                "SELECT COUNT(*) FROM training_record r JOIN training_session s ON r.session_id = s.id "
                        + "JOIN training_plan p ON s.plan_id = p.id WHERE p.name = ?", planName));
        assertEquals(0, count(
                "SELECT COUNT(*) FROM training_set t JOIN training_record r ON t.record_id = r.id "
                        + "JOIN training_session s ON r.session_id = s.id "
                        + "JOIN training_plan p ON s.plan_id = p.id WHERE p.name = ?", planName));
    }

    @Test
    @DisplayName("计划列表批量统计：会话数与文件中的动作数")
    void batchCounts() throws Exception {
        String planName = "批量统计计划";
        TrainingPlan plan = planWithSession(planName, LocalDate.of(2026, 3, 1));
        TrainingSessionStorage sessionStorage = new TrainingSessionStorage();
        sessionStorage.saveSession(plan, plan.getSessions().get(0));

        FileTrainingPlanStorage fileStorage = new FileTrainingPlanStorage();
        fileStorage.savePlan(planName, plan);

        assertEquals(1, sessionStorage.getSessionCountsByPlanName().get(planName));
        assertEquals(1, fileStorage.getAllPlanExerciseCounts().get(planName));
    }

    @Test
    @DisplayName("同一日期身体数据覆盖更新；删除后清空；计划重名写入失败会抛异常")
    void bodyDataUpsertAndWriteErrors() {
        BodyDataStorage bodyStorage = new BodyDataStorage();
        LocalDate date = LocalDate.of(2026, 2, 1);

        BodyMeasurement first = new BodyMeasurement(date);
        first.setWeight(70.0);
        int id = bodyStorage.saveBodyData(first);
        assertTrue(id > 0);

        BodyMeasurement second = new BodyMeasurement(date);
        second.setWeight(71.5);
        assertEquals(id, bodyStorage.saveBodyData(second), "同日期应更新同一条记录");
        assertEquals(71.5, bodyStorage.getBodyDataByDate(date).getWeight(), 1e-9);
        assertEquals(1, bodyStorage.loadAllBodyData().stream().filter(m -> date.equals(m.getDate())).count());

        assertTrue(bodyStorage.deleteBodyData(date));
        assertEquals(0, bodyStorage.loadAllBodyData().stream().filter(m -> date.equals(m.getDate())).count());

        DatabaseTrainingPlanStorage planStorage = new DatabaseTrainingPlanStorage();
        planStorage.savePlan("重名测试计划", null);
        assertThrows(StorageException.class,
                () -> planStorage.savePlan("重名测试计划", null),
                "唯一索引冲突应抛 StorageException 而不是静默返回 -1");
    }

    @Test
    @DisplayName("饮食记录可保存/按日期读取/删除；常吃食物按名称覆盖")
    void dietStorageRoundTrip() {
        DietStorage dietStorage = new DietStorage();
        LocalDate date = LocalDate.of(2026, 4, 1);

        int id = dietStorage.addEntry(DietEntry.newEntry(date, "鸡胸肉", 165, 31, 0, 3.6));
        assertTrue(id > 0, "保存饮食记录应返回有效 ID");
        assertEquals(1, dietStorage.entriesOn(date).size());
        assertEquals("鸡胸肉", dietStorage.entriesOn(date).get(0).name());

        dietStorage.addEntry(DietEntry.newEntry(date.plusDays(1), "米饭", 200, 4, 45, 1));
        assertEquals(2, dietStorage.entriesBetween(date, date.plusDays(1)).size());

        dietStorage.saveFavorite(new FavoriteFood(0, "鸡胸肉", 165, 31, 0, 3.6));
        dietStorage.saveFavorite(new FavoriteFood(0, "鸡胸肉", 170, 33, 0, 3.5));
        assertEquals(1, dietStorage.favorites().size(), "同名常吃食物应覆盖而不是重复插入");
        assertEquals(170, dietStorage.favorites().get(0).calories(), 1e-9);

        assertTrue(dietStorage.deleteEntry(id));
        assertEquals(0, dietStorage.entriesOn(date).size());
        assertEquals(1, dietStorage.entriesBetween(date, date.plusDays(1)).size());
    }

    @Test
    @DisplayName("回收站：捕获训练/身体/饮食数据并可恢复，清空后不可恢复")
    void recycleBinRoundTrip() {
        RecycleBinService recycle = new RecycleBinService();
        TrainingPlan plan = planWithSession("回收站计划", LocalDate.of(2026, 5, 1));
        TrainingSession session = plan.getSessions().get(0);
        recycle.captureTrainingSession(plan, session);

        BodyMeasurement body = new BodyMeasurement(LocalDate.of(2026, 5, 2));
        body.setWeight(72.5);
        recycle.captureBodyMeasurement(body);

        LocalDate dietDate = LocalDate.of(2026, 5, 3);
        recycle.captureDietEntry(DietEntry.newEntry(dietDate, "米饭", 200, 4, 45, 1));

        List<RecycleBinStorage.RecycleItem> items = recycle.list();
        assertEquals(3, items.size(), "应捕获 3 条不同类型数据");

        long bodyId = items.stream().filter(i -> i.type().equals(RecycleBinStorage.TYPE_BODY))
                .findFirst().orElseThrow().id();
        assertTrue(recycle.restore(bodyId, plan));
        assertEquals(72.5, plan.getBodyDataManager().getLatestMeasurement().getWeight(), 1e-9);

        long dietId = items.stream().filter(i -> i.type().equals(RecycleBinStorage.TYPE_DIET))
                .findFirst().orElseThrow().id();
        assertTrue(recycle.restore(dietId, plan));
        assertEquals(1, new DietStorage().entriesOn(dietDate).size());

        plan.removeSession(session);
        long trainingId = items.stream().filter(i -> i.type().equals(RecycleBinStorage.TYPE_TRAINING))
                .findFirst().orElseThrow().id();
        assertTrue(recycle.restore(trainingId, plan), "训练会话应可恢复");
        assertNotNull(plan.getSessionByDate(session.getDate()), "恢复后会话应回到内存计划");
        assertEquals(0, recycle.list().size(), "恢复后回收站应清空对应条目");

        recycle.captureBodyMeasurement(body);
        assertEquals(1, recycle.list().size());
        recycle.clear();
        assertEquals(0, recycle.list().size(), "清空后不可恢复");

        // 清理本用例写入的真实数据，避免影响其它测试
        new BodyDataStorage().deleteBodyData(LocalDate.of(2026, 5, 2));
    }

    @Test
    @DisplayName("同一天不同来源、不同 revision 与自由训练保留为独立会话")
    void sameDateDifferentSourcesStayIndependent() {
        LocalDate date = LocalDate.of(2026, 6, 10);
        TrainingPlan plan = new TrainingPlan("多来源会话计划");
        Exercise squat = new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED);
        plan.addExercise(squat);
        TrainingSessionStorage storage = new TrainingSessionStorage();

        TrainingSession a = new TrainingSession(date, "日程 A");
        a.setClientId("client-a");
        a.setSourceWorkoutUuid("uuid-a");
        a.setSourcePrescriptionRevision(1);
        a.setSourcePlannedDate(date.minusDays(1));
        a.addRecord(new model.TrainingRecord(squat, 100, 5, 3, 8, 0));
        assertTrue(storage.saveSessionIdempotent(plan, a) > 0);

        TrainingSession b = new TrainingSession(date, "日程 B");
        b.setClientId("client-b");
        b.setSourceWorkoutUuid("uuid-b");
        b.setSourcePrescriptionRevision(2);
        b.setSourcePlannedDate(date);
        b.addRecord(new model.TrainingRecord(squat, 90, 6, 3, 8, 0));
        assertTrue(storage.saveSessionIdempotent(plan, b) > 0);

        TrainingSession free = new TrainingSession(date, "自由训练");
        free.setClientId("client-free");
        free.addRecord(new model.TrainingRecord(squat, 80, 8, 2, 8, 0));
        assertTrue(storage.saveSessionIdempotent(plan, free) > 0);

        // 重复保存同一 clientId 必须幂等，不新增行。
        assertEquals(storage.findSessionIdByClientId(plan.getName(), "client-a"),
                storage.saveSessionIdempotent(plan, a));

        TrainingPlan reloaded = new TrainingPlan(plan.getName());
        storage.loadAllSessions(reloaded);
        List<TrainingSession> onDate = reloaded.getSessionsByDate(date);
        assertEquals(3, onDate.size(), "同日三个来源必须全部加载，不能只保留一条");
        TrainingSession loadedA = onDate.stream()
                .filter(session -> "client-a".equals(session.getClientId())).findFirst().orElseThrow();
        TrainingSession loadedB = onDate.stream()
                .filter(session -> "client-b".equals(session.getClientId())).findFirst().orElseThrow();
        TrainingSession loadedFree = onDate.stream()
                .filter(session -> "client-free".equals(session.getClientId())).findFirst().orElseThrow();
        assertEquals("uuid-a", loadedA.getSourceWorkoutUuid());
        assertEquals(1, loadedA.getSourcePrescriptionRevision());
        assertEquals(date.minusDays(1), loadedA.getSourcePlannedDate());
        assertEquals("uuid-b", loadedB.getSourceWorkoutUuid());
        assertEquals(2, loadedB.getSourcePrescriptionRevision());
        assertEquals(date, loadedB.getSourcePlannedDate());
        assertNull(loadedFree.getSourceWorkoutUuid());
        assertEquals(0, loadedFree.getSourcePrescriptionRevision());
        assertNull(loadedFree.getSourcePlannedDate());

        // 删除 B 只能删除 B，不能按日期清空同一天的 A/自由训练。
        assertTrue(storage.deleteSession(plan, loadedB));
        TrainingPlan afterDelete = new TrainingPlan(plan.getName());
        storage.loadAllSessions(afterDelete);
        List<TrainingSession> remaining = afterDelete.getSessionsByDate(date);
        assertEquals(2, remaining.size());
        assertFalse(remaining.stream().anyMatch(session -> "uuid-b".equals(session.getSourceWorkoutUuid())));
        assertTrue(remaining.stream().anyMatch(session -> "uuid-a".equals(session.getSourceWorkoutUuid())));
        assertTrue(remaining.stream().anyMatch(session -> session.getSourceWorkoutUuid() == null));
    }

    @Test
    @DisplayName("数据库结构版本已写入 PRAGMA user_version")
    void schemaVersionIsRecorded() {
        assertEquals(Database.SCHEMA_VERSION, Database.getSchemaVersion());
    }
}
