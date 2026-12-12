package application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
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
import storage.TrainingSessionStorage;
import util.StoragePaths;

/**
 * {@link TrainingApplicationService} 集成测试（M1-04）：真实临时 SQLite。
 *
 * <p>覆盖：
 * <ul>
 *   <li>草稿 upsert + revision 递增、load/delete；</li>
 *   <li>expectedRevision 不匹配 → {@link DomainError.Code#CONFLICT} 且不写入内容；</li>
 *   <li>finishSession 同一 clientId 调两次只落一个会话（记录/组不重复），成功后删草稿；</li>
 *   <li>没有 clientId 的旧调用仍按「计划 + 日期」覆盖。</li>
 * </ul>
 */
class TrainingApplicationServiceTest {

    @TempDir
    Path tempDir;

    private TrainingApplicationService service;

    @BeforeEach
    void setUp() throws Exception {
        Path dataDir = tempDir.resolve("data");
        Files.createDirectories(dataDir);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, dataDir.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        service = new TrainingApplicationService(new TrainingSessionStorage());
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    @Test
    @DisplayName("草稿 upsert revision 递增、load/delete 往返")
    void draftUpsertLoadDelete() {
        assertEquals(1L, service.saveDraft("draft-1", "计划A", "{\"v\":1}"));
        assertEquals(2L, service.saveDraft("draft-1", "计划A", "{\"v\":2}"));

        TrainingApplicationService.SessionDraft draft = service.loadDraft("draft-1");
        assertNotNull(draft);
        assertEquals("draft-1", draft.sessionKey());
        assertEquals("计划A", draft.planName());
        assertEquals("{\"v\":2}", draft.payloadJson());
        assertEquals(2L, draft.revision());
        assertNotNull(draft.updatedAt());

        assertNull(service.loadDraft("missing"), "不存在的草稿应返回 null");
        assertTrue(service.deleteDraft("draft-1"));
        assertFalse(service.deleteDraft("draft-1"), "重复删除不应抛异常");
        assertNull(service.loadDraft("draft-1"));
    }

    @Test
    @DisplayName("expectedRevision 不匹配 → CONFLICT，且失败不会覆盖已有草稿")
    void expectedRevisionMismatchThrowsConflict() {
        assertEquals(1L, service.saveDraft("draft-2", "计划B", "{\"v\":1}"));
        assertEquals(2L, service.saveDraft("draft-2", "计划B", "{\"v\":2}", 1L));

        DomainError conflict = assertThrows(DomainError.class,
                () -> service.saveDraft("draft-2", "计划B", "{\"v\":3}", 1L));
        assertEquals(DomainError.Code.CONFLICT, conflict.getCode());
        assertEquals(409, conflict.httpStatus());

        TrainingApplicationService.SessionDraft unchanged = service.loadDraft("draft-2");
        assertNotNull(unchanged);
        assertEquals("{\"v\":2}", unchanged.payloadJson(), "冲突时不得写入新 payload");
        assertEquals(2L, unchanged.revision());

        DomainError notFound = assertThrows(DomainError.class,
                () -> service.saveDraft("draft-missing", "计划B", "{\"v\":3}", 1L));
        assertEquals(DomainError.Code.NOT_FOUND, notFound.getCode());
        assertEquals(404, notFound.httpStatus());
    }

    @Test
    @DisplayName("finishSession 同 clientId 调两次只落一个会话，字段完整且草稿被删除")
    void finishSessionIsIdempotentPerClientId() throws Exception {
        service.saveDraft("draft-finish", "幂等计划", "{\"steps\":2}");

        TrainingPlan plan = new TrainingPlan("幂等计划");
        Exercise squat = new Exercise("深蹲", MuscleGroup.LEGS, ExerciseType.WEIGHTED);
        plan.addExercise(squat);

        TrainingSession session = new TrainingSession(LocalDate.of(2026, 11, 20));
        session.setClientId("session-client-1");
        session.setStatus(TrainingSession.STATUS_COMPLETED);
        session.setLocalStartedAt("2026-11-20T18:00:00+08:00");
        session.setEndedAt("2026-11-20T19:00:00+08:00");
        session.setZoneId("Asia/Shanghai");
        session.setRevision(3);

        TrainingSet first = new TrainingSet(100.0, 5);
        first.setClientId("set-client-1");
        first.setState(TrainingSet.STATE_COMPLETED);
        first.setRevision(2);
        first.setCompletedAt("2026-11-20T18:05:00+08:00");
        TrainingSet second = new TrainingSet(100.0, 5);
        second.setClientId("set-client-2");
        second.setState(TrainingSet.STATE_SKIPPED);

        TrainingRecord record = new TrainingRecord(squat, List.of(first, second), 8, 0);
        session.addRecord(record);
        plan.addSession(session);

        int firstId = service.finishSession(plan, session, "draft-finish");
        int secondId = service.finishSession(plan, session, "draft-finish");
        assertTrue(firstId > 0, "finishSession 应返回有效会话 ID");
        assertEquals(firstId, secondId, "同一 clientId 重复 finish 必须返回同一会话 ID");

        assertEquals(1, count("SELECT COUNT(*) FROM training_session"));
        assertEquals(1, count("SELECT COUNT(*) FROM training_record"));
        assertEquals(2, count("SELECT COUNT(*) FROM training_set"));
        assertNull(service.loadDraft("draft-finish"), "finish 成功后应删除草稿");

        TrainingSessionStorage storage = new TrainingSessionStorage();
        TrainingSession loaded = storage.loadSession(plan, session.getDate());
        assertNotNull(loaded);
        assertEquals("session-client-1", loaded.getClientId());
        assertEquals(TrainingSession.STATUS_COMPLETED, loaded.getStatus());
        assertEquals("2026-11-20T18:00:00+08:00", loaded.getLocalStartedAt());
        assertEquals("2026-11-20T19:00:00+08:00", loaded.getEndedAt());
        assertEquals("Asia/Shanghai", loaded.getZoneId());
        assertEquals(3, loaded.getRevision());

        TrainingSet loadedFirst = loaded.getRecords().get(0).getSets().get(0);
        TrainingSet loadedSecond = loaded.getRecords().get(0).getSets().get(1);
        assertEquals("set-client-1", loadedFirst.getClientId());
        assertEquals(TrainingSet.STATE_COMPLETED, loadedFirst.getState());
        assertEquals(2, loadedFirst.getRevision());
        assertEquals("2026-11-20T18:05:00+08:00", loadedFirst.getCompletedAt());
        assertEquals("set-client-2", loadedSecond.getClientId());
        assertEquals(TrainingSet.STATE_SKIPPED, loadedSecond.getState());

        assertEquals(firstId, storage.findSessionIdByClientId("幂等计划", "session-client-1"));
        assertEquals(-1, storage.findSessionIdByClientId("幂等计划", "not-exists"));
        assertEquals(-1, storage.findSessionIdByClientId(null, "session-client-1"));
    }

    @Test
    @DisplayName("空会话 finish 抛 INVALID，不会落库")
    void finishEmptySessionThrowsInvalid() {
        TrainingPlan plan = new TrainingPlan("空计划");
        TrainingSession empty = new TrainingSession(LocalDate.of(2026, 11, 21));
        empty.setClientId("empty-client");

        DomainError error = assertThrows(DomainError.class,
                () -> service.finishSession(plan, empty, null));
        assertEquals(DomainError.Code.INVALID, error.getCode());
        assertEquals(0, count("SELECT COUNT(*) FROM training_session"));
    }

    @Test
    @DisplayName("没有 clientId 的旧调用仍按计划+日期覆盖（saveSessionIdempotent 兼容回退）")
    void idempotentSaveWithoutClientIdFallsBackToLegacyUpsert() {
        TrainingPlan plan = new TrainingPlan("旧路径计划");
        Exercise bench = new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED);
        plan.addExercise(bench);
        TrainingSession session = new TrainingSession(LocalDate.of(2026, 11, 22));
        session.addRecord(new TrainingRecord(bench, 80.0, 5, 3, 8, 0));
        plan.addSession(session);

        TrainingSessionStorage storage = new TrainingSessionStorage();
        int firstId = storage.saveSessionIdempotent(plan, session);
        int secondId = storage.saveSessionIdempotent(plan, session);
        assertTrue(firstId > 0);
        assertEquals(firstId, secondId, "没有 client_id 时应保持旧 saveSession 的按日期覆盖语义");
        assertEquals(1, count("SELECT COUNT(*) FROM training_session"));
    }

    private static int count(String sql) {
        try (Connection conn = Database.getConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            return rs.next() ? rs.getInt(1) : 0;
        } catch (SQLException e) {
            throw new IllegalStateException("测试查询失败：" + sql, e);
        }
    }
}
