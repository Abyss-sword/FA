package sync;

import application.analysis.core.UnifiedAnalysisService;
import application.sync.SessionImporter;
import application.sync.SyncConflictStore;
import application.sync.SyncEnvelopeCodec;
import application.sync.SyncSessionRecord;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import storage.TrainingSessionStorage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 契约 §3.3/§6：SESSION 导入必须保留稳定 UUID、来源日程/处方 revision 与全部组级证据；
 * 同 UUID 内容相同幂等跳过，不同内容保留双方（原记录不动 + 派生 UUID + V21 冲突日志），
 * 导入后重建分析缓存。
 */
class SessionImportTest {

    private static final String SESSION_UUID = "33333333-4444-5555-6666-777777777777";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-07T09:00:00Z"),
            ZoneOffset.UTC);

    private SessionImporter importer() {
        return new SessionImporter(SyncTestHarness.storage(),
                version -> SyncTestHarness.syncKey(), new SyncConflictStore(), CLOCK);
    }

    @BeforeEach
    void setUp() {
        SyncTestHarness.clearAll();
        UnifiedAnalysisService.invalidateCache();
    }

    @Test
    void importsStableUuidSourceAndGroupEvidence() {
        byte[] key = SyncTestHarness.syncKey();
        String payload = SyncTestHarness.sealSession(key, SyncTestHarness.WORKSPACE,
                SyncTestHarness.sessionRecord(SESSION_UUID, 60.0, 8), null);
        String sha = SyncEnvelopeCodec.sha256Hex(payload);

        SessionImporter.ImportResult result = importer().importSession(SyncTestHarness.WORKSPACE,
                41L, "SESSION", SESSION_UUID, 1, false, payload, sha);

        assertTrue(result.imported());
        assertFalse(result.skipped());
        assertFalse(result.conflict());
        assertEquals(SESSION_UUID, result.localUuid());
        assertTrue(SyncTestHarness.storage().findSessionIdByUuid(SESSION_UUID) > 0);
        TrainingSession session = loadImportedSession();
        assertEquals(SESSION_UUID, session.getUuid());
        assertEquals(SESSION_UUID, session.getClientId());
        assertEquals(TrainingSession.STATUS_COMPLETED, session.getStatus());
        assertEquals("2026-12-07T08:00:00Z", session.getLocalStartedAt());
        assertEquals("2026-12-07T08:40:00Z", session.getEndedAt());
        assertEquals("Asia/Shanghai", session.getZoneId());
        assertEquals("22222222-3333-4444-5555-666666666666", session.getSourceWorkoutUuid());
        assertEquals(3, session.getSourcePrescriptionRevision());
        assertEquals(LocalDate.parse("2026-12-07"), session.getSourcePlannedDate());
        assertEquals(1, session.getRevision());
        assertEquals(1, session.getRecords().size());
        TrainingRecord record = session.getRecords().get(0);
        assertEquals("Bench Press", record.getExercise().getName());
        assertEquals(1, record.getSets().size());
        TrainingSet set = record.getSets().get(0);
        assertEquals("55555555-6666-7777-8888-999999999999", set.getUuid());
        assertEquals("55555555-6666-7777-8888-999999999999", set.getClientId());
        assertEquals(1, set.getRevision());
        assertEquals(60.0, set.getWeight());
        assertEquals(8, set.getReps());
        assertEquals(8.0, set.getRpe());
        assertEquals(2.0, set.getRir());
        assertEquals("2026-12-07T08:10:00Z", set.getCompletedAt());
        assertFalse(set.isWarmup());
        assertFalse(set.isFailed());
        assertEquals(90, set.getRestSeconds());
        assertEquals(TrainingSet.STATE_COMPLETED, set.getState());
        // 导入收据：幂等重放与冲突判定都依赖它。
        TrainingSessionStorage.SyncReceipt receipt = SyncTestHarness.storage()
                .findSyncReceipt(SESSION_UUID, 1);
        assertNotNull(receipt);
        assertEquals(sha, receipt.payloadHash());
    }

    @Test
    void replayWithSameContentIsIdempotent() {
        byte[] key = SyncTestHarness.syncKey();
        String payload = SyncTestHarness.sealSession(key, SyncTestHarness.WORKSPACE,
                SyncTestHarness.sessionRecord(SESSION_UUID, 60.0, 8), null);
        String sha = SyncEnvelopeCodec.sha256Hex(payload);
        SessionImporter importer = importer();
        assertTrue(importer.importSession(SyncTestHarness.WORKSPACE, 41L, "SESSION",
                SESSION_UUID, 1, false, payload, sha).imported());

        SessionImporter.ImportResult replay = importer.importSession(SyncTestHarness.WORKSPACE,
                41L, "SESSION", SESSION_UUID, 1, false, payload, sha);

        assertFalse(replay.imported());
        assertTrue(replay.skipped());
        assertFalse(replay.conflict());
        assertEquals(1, SyncTestHarness.queryLong(
                "SELECT COUNT(*) FROM training_session WHERE uuid = ?", SESSION_UUID));
        assertEquals(0, SyncTestHarness.queryLong("SELECT COUNT(*) FROM sync_conflict"));
    }

    @Test
    void sameUuidDifferentContentKeepsBothSides() {
        byte[] key = SyncTestHarness.syncKey();
        String firstPayload = SyncTestHarness.sealSession(key, SyncTestHarness.WORKSPACE,
                SyncTestHarness.sessionRecord(SESSION_UUID, 60.0, 8), null);
        String secondPayload = SyncTestHarness.sealSession(key, SyncTestHarness.WORKSPACE,
                SyncTestHarness.sessionRecord(SESSION_UUID, 70.0, 5),
                SyncTestHarness.randomNonce());
        String secondSha = SyncEnvelopeCodec.sha256Hex(secondPayload);
        SessionImporter importer = importer();
        importer.importSession(SyncTestHarness.WORKSPACE, 41L, "SESSION", SESSION_UUID, 1,
                false, firstPayload, SyncEnvelopeCodec.sha256Hex(firstPayload));

        SessionImporter.ImportResult conflict = importer.importSession(SyncTestHarness.WORKSPACE,
                42L, "SESSION", SESSION_UUID, 1, false, secondPayload, secondSha);

        assertTrue(conflict.conflict());
        // 冲突副本是新写入的一行，因此 imported=true 且 conflict=true（两者不互斥）。
        assertTrue(conflict.imported());
        String derived = UUID.nameUUIDFromBytes(("FA-SYNC-CONFLICT|" + SESSION_UUID + "|"
                + secondSha).getBytes(StandardCharsets.UTF_8)).toString();
        assertEquals(derived, conflict.localUuid());
        assertTrue(SyncTestHarness.storage().findSessionIdByUuid(SESSION_UUID) > 0);
        assertTrue(SyncTestHarness.storage().findSessionIdByUuid(derived) > 0);
        assertEquals(2, SyncTestHarness.queryLong("SELECT COUNT(*) FROM training_session"));
        // 原记录不动：仍是 60kg × 8；派生副本保留 70kg × 5 与组级证据。
        TrainingSession original = findByUuid(loadAllSessions(), SESSION_UUID);
        assertEquals(60.0, firstSet(original).getWeight());
        assertEquals(8, firstSet(original).getReps());
        TrainingSession copy = findByUuid(loadAllSessions(), derived);
        assertEquals(70.0, firstSet(copy).getWeight());
        assertEquals(5, firstSet(copy).getReps());
        assertEquals(8.0, firstSet(copy).getRpe());
        assertEquals("2026-12-07T08:10:00Z", firstSet(copy).getCompletedAt());
        assertNotEquals(firstSet(original).getUuid(), firstSet(copy).getUuid());
        assertEquals(3, copy.getSourcePrescriptionRevision());
        // V21 冲突日志：双方 serverSeq/sha256 可审计。
        List<SyncConflictStore.Conflict> conflicts = new SyncConflictStore()
                .list(SyncTestHarness.WORKSPACE, 10);
        assertEquals(1, conflicts.size());
        SyncConflictStore.Conflict logged = conflicts.get(0);
        assertEquals(SyncConflictStore.ENTITY_SESSION, logged.entityType());
        assertEquals(SESSION_UUID, logged.entityId());
        assertEquals(derived, logged.localUuid());
        assertEquals(42L, logged.remoteServerSeq());
        assertEquals(secondSha, logged.remoteSha256());
        assertEquals(SyncConflictStore.REASON_SESSION_CONTENT_MISMATCH, logged.reason());
    }

    @Test
    void localSessionWithoutReceiptIsKeptAsConflict() {
        byte[] key = SyncTestHarness.syncKey();
        String payload = SyncTestHarness.sealSession(key, SyncTestHarness.WORKSPACE,
                SyncTestHarness.sessionRecord(SESSION_UUID, 60.0, 8), null);
        String sha = SyncEnvelopeCodec.sha256Hex(payload);
        SessionImporter importer = importer();
        importer.importSession(SyncTestHarness.WORKSPACE, 41L, "SESSION", SESSION_UUID, 1,
                false, payload, sha);
        // 模拟旧数据/收据丢失：本地有同 UUID 但没有导入收据。
        SyncTestHarness.executeUpdate("DELETE FROM sync_receipt");

        SessionImporter.ImportResult result = importer.importSession(SyncTestHarness.WORKSPACE,
                43L, "SESSION", SESSION_UUID, 1, false, payload, sha);

        assertTrue(result.conflict());
        assertEquals(SyncConflictStore.REASON_LOCAL_EXISTS_WITHOUT_RECEIPT,
                new SyncConflictStore().list(SyncTestHarness.WORKSPACE, 10).get(0).reason());
        assertEquals(2, SyncTestHarness.queryLong("SELECT COUNT(*) FROM training_session"));
    }

    @Test
    void tombstoneIsSkippedWithoutImport() {
        byte[] key = SyncTestHarness.syncKey();
        String payload = SyncTestHarness.sealSession(key, SyncTestHarness.WORKSPACE,
                SyncTestHarness.sessionRecord(SESSION_UUID, 60.0, 8), null);
        SessionImporter.ImportResult result = importer().importSession(
                SyncTestHarness.WORKSPACE, 41L, "SESSION", SESSION_UUID, 1, true, payload,
                SyncEnvelopeCodec.sha256Hex(payload));
        assertTrue(result.skipped());
        assertFalse(result.imported());
        assertEquals(0, SyncTestHarness.queryLong("SELECT COUNT(*) FROM training_session"));
    }

    @Test
    void importRebuildsAnalysisCache() {
        TrainingPlan plan = new TrainingPlan("Push A");
        new UnifiedAnalysisService().dataset(plan);
        assertTrue(UnifiedAnalysisService.cacheSize() > 0, "测试前置：分析数据集缓存应已填充");
        byte[] key = SyncTestHarness.syncKey();
        String payload = SyncTestHarness.sealSession(key, SyncTestHarness.WORKSPACE,
                SyncTestHarness.sessionRecord(SESSION_UUID, 60.0, 8), null);
        importer().importSession(SyncTestHarness.WORKSPACE, 41L, "SESSION", SESSION_UUID, 1,
                false, payload, SyncEnvelopeCodec.sha256Hex(payload));
        assertEquals(0, UnifiedAnalysisService.cacheSize(),
                "导入后必须使统一分析数据集缓存失效，报告/自适应查询立即包含手机记录");
        // 重新加载计划后，数据集包含刚导入的手机会话（组级证据可被分析）。
        TrainingPlan reloaded = new TrainingPlan("Push A");
        new TrainingSessionStorage().loadAllSessions(reloaded);
        assertTrue(reloaded.getSessions().stream()
                .anyMatch(item -> SESSION_UUID.equals(item.getUuid())));
        var dataset = new UnifiedAnalysisService().dataset(reloaded);
        assertTrue(dataset.sets().stream().anyMatch(item -> item.weightKg() == 60.0));
    }

    private TrainingSession loadImportedSession() {
        List<TrainingSession> sessions = loadAllSessions();
        TrainingSession session = findByUuid(sessions, SESSION_UUID);
        assertNotNull(session, "导入后应能按计划名读取会话");
        return session;
    }

    private List<TrainingSession> loadAllSessions() {
        TrainingPlan plan = new TrainingPlan("Push A");
        new TrainingSessionStorage().loadAllSessions(plan);
        return plan.getSessions();
    }

    private static TrainingSession findByUuid(List<TrainingSession> sessions, String uuid) {
        return sessions.stream().filter(item -> uuid.equals(item.getUuid())).findFirst()
                .orElse(null);
    }

    private static TrainingSet firstSet(TrainingSession session) {
        assertNotNull(session);
        assertFalse(session.getRecords().isEmpty());
        return session.getRecords().get(0).getSets().get(0);
    }
}
