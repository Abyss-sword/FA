package sync;

import application.backup.crypto.RecoveryCredential;
import application.cloud.api.CloudApiClient;
import application.sync.CloudSyncService;
import application.sync.SyncException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 桌面同步闭环（契约 §5/§6/§7）：真实 HTTP 假服务端 + 真实 SQLite。
 */
class SyncServiceEndToEndTest {

    private static final String PLAN_NAME = "Push A";
    private static final String WORKOUT_UUID = "22222222-3333-4444-5555-666666666666";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-07T09:00:00Z"),
            ZoneOffset.UTC);

    private FakeSyncServer server;
    private CloudSyncService service;
    private final AtomicInteger refreshCallbacks = new AtomicInteger();

    @BeforeEach
    void setUp() throws Exception {
        SyncTestHarness.ensure();
        SyncTestHarness.clearAll();
        deleteSyncState();
        SyncTestHarness.syncKey();
        server = new FakeSyncServer(SyncTestHarness.DEVICE_ID);
        service = newService();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.close();
        }
    }

    private CloudSyncService newService() {
        CloudApiClient api = new CloudApiClient(URI.create(server.baseUri()),
                forceRefresh -> new CloudApiClient.Lease("test-account", "test-token",
                        Instant.now().getEpochSecond() + 3600L))
                .withDeviceKey(SyncTestHarness.DEVICE_ID);
        return new CloudSyncService(SyncTestHarness.dataRoot(), SyncTestHarness.workspace(), api,
                SyncTestHarness.WORKSPACE, SyncTestHarness.protector(), CLOCK,
                refreshCallbacks::incrementAndGet);
    }

    private static void deleteSyncState() throws Exception {
        Path syncDir = SyncTestHarness.workspace().directory().resolve("sync");
        if (Files.isDirectory(syncDir)) {
            try (var paths = Files.walk(syncDir)) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }

    private void seedSchedule() {
        SyncTestHarness.insertPlanVersion("version-1", WORKOUT_UUID, 1, "2026-12-01 08:00:00");
        String prescription = application.planning.PlanSnapshotCodec.encodeWorkout(
                new application.planning.PlanSnapshotCodec.WorkoutPrescription(
                        "version-1", PLAN_NAME, "Push A", "胸", null,
                        List.of(new application.planning.PlanSnapshotCodec.ExercisePrescription(
                                "Bench Press", "CHEST", "WEIGHTED",
                                List.of(new application.planning.PlanSnapshotCodec.SetPrescription(
                                        60.0, 8, null, null, 90, false, false))))));
        SyncTestHarness.insertPlanned(PLAN_NAME, java.time.LocalDate.parse("2026-12-07"),
                "Push A", "version-1", prescription);
    }

    @Test
    void disabledByDefaultNeverTouchesNetwork() {
        assertFalse(service.status().enabled());
        CloudSyncService.SyncOutcome outcome = service.syncNow();
        assertEquals(CloudSyncService.STATE_DISABLED, outcome.stateCode());
        assertEquals(0, server.requestCount(), "默认关闭时不得访问网络");
    }

    @Test
    void enableUploadsEnvelopeIdempotentlyAndBumpsRevisionOnCredentialRotation() {
        RecoveryCredential credential = RecoveryCredential.generate();
        service.enable(credential);
        assertEquals(1, server.recordCount("KEY_ENVELOPE"));
        FakeSyncServer.Stored first = server.records("KEY_ENVELOPE").get(0);
        assertEquals(1, first.revision);
        assertEquals("sync-key-v1", first.entityId);
        service.enable(credential);
        assertEquals(1, server.recordCount("KEY_ENVELOPE"));
        assertEquals(0, server.conflictCount());
        RecoveryCredential rotated = RecoveryCredential.generate();
        service.enable(rotated);
        List<FakeSyncServer.Stored> envelopes = server.records("KEY_ENVELOPE");
        assertEquals(2, envelopes.size());
        assertEquals(2, envelopes.get(1).revision);
        assertNotEquals(envelopes.get(0).payload, envelopes.get(1).payload);
        assertEquals(0, server.conflictCount());
    }

    @Test
    void schedulesAreDeterministicAndDeduplicated() {
        service.enable(RecoveryCredential.generate());
        seedSchedule();
        CloudSyncService.SyncOutcome first = service.syncNow();
        assertEquals(CloudSyncService.STATE_OK, first.stateCode());
        assertEquals(1, first.published());
        assertEquals(1, server.recordCount("SCHEDULE"));
        String firstPayload = server.records("SCHEDULE").get(0).payload;
        CloudSyncService.SyncOutcome second = service.syncNow();
        assertEquals(0, second.published());
        assertEquals(1, second.duplicates());
        assertEquals(1, server.recordCount("SCHEDULE"));
        assertEquals(firstPayload, server.records("SCHEDULE").get(0).payload,
                "同一 (workoutUuid, revision) 的 payload 必须逐字节可复现");
    }

    @Test
    void pullImportsSessionsAcksAndIsIdempotent() throws Exception {
        service.enable(RecoveryCredential.generate());
        byte[] key = SyncTestHarness.syncKey();
        String sessionUuid = "33333333-4444-5555-6666-777777777777";
        String payload = SyncTestHarness.sealSession(key, SyncTestHarness.WORKSPACE,
                SyncTestHarness.sessionRecord(sessionUuid, 60.0, 8), null);
        server.addRecord("SESSION", sessionUuid, 1, payload, "phone-device");

        CloudSyncService.SyncOutcome outcome = service.syncNow();

        assertEquals(CloudSyncService.STATE_OK, outcome.stateCode());
        assertEquals(1, outcome.imported());
        assertEquals(0, outcome.conflicts());
        assertTrue(SyncTestHarness.storage().findSessionIdByUuid(sessionUuid) > 0);
        assertEquals(1, refreshCallbacks.get());
        assertEquals(server.maxSeq(), service.status().lastAckSeq());
        assertEquals(server.maxSeq(), server.lastAckSeq());
        // 模拟“已应用但崩溃未 ack”：把本地游标改回 0，重新 pull 必须幂等跳过。
        String stateText = Files.readString(service.stateFile(), StandardCharsets.UTF_8);
        Files.writeString(service.stateFile(),
                stateText.replaceAll("\"lastAckSeq\":\\d+", "\"lastAckSeq\":0"),
                StandardCharsets.UTF_8);
        // 服务端设备 ack 也要回退，才等价于“应用成功但 ack 未提交”的崩溃窗口。
        server.resetAck(0);
        CloudSyncService.SyncOutcome replay = service.syncNow();
        assertEquals(0, replay.imported(), "收据哈希相同必须幂等跳过，不得重复导入");
        assertEquals(0, replay.conflicts());
        assertTrue(replay.skipped() >= 1);
        assertEquals(1, SyncTestHarness.queryLong("SELECT COUNT(*) FROM training_session"));
        assertEquals(1, refreshCallbacks.get());
    }

    @Test
    void sameSessionUuidDifferentContentKeepsBothSides() {
        service.enable(RecoveryCredential.generate());
        byte[] key = SyncTestHarness.syncKey();
        String sessionUuid = "33333333-4444-5555-6666-777777777777";
        String first = SyncTestHarness.sealSession(key, SyncTestHarness.WORKSPACE,
                SyncTestHarness.sessionRecord(sessionUuid, 60.0, 8), null);
        String second = SyncTestHarness.sealSession(key, SyncTestHarness.WORKSPACE,
                SyncTestHarness.sessionRecord(sessionUuid, 70.0, 5),
                SyncTestHarness.randomNonce());
        server.addRecord("SESSION", sessionUuid, 1, first, "phone-device");
        server.addRecord("SESSION", sessionUuid, 1, second, "phone-device-2");

        CloudSyncService.SyncOutcome outcome = service.syncNow();
        assertEquals(1, outcome.conflicts(), "同 UUID 不同内容必须计入冲突数");
        assertEquals(1, outcome.imported(), "原记录正常导入；冲突副本单独计数");
        assertEquals(2, SyncTestHarness.queryLong("SELECT COUNT(*) FROM training_session"));
        assertEquals(1, service.status().conflictCount());
    }

    @Test
    void serverDisabledIsQuietStateNotException() {
        server.setEnabled(false);
        service.enable(RecoveryCredential.generate());
        CloudSyncService.SyncOutcome outcome = service.syncNow();
        assertEquals(CloudSyncService.STATE_SYNC_NOT_ENABLED, outcome.stateCode());
        assertFalse(outcome.serverAvailable());
        assertEquals("SYNC_NOT_ENABLED", service.status().lastErrorCode());
        assertEquals(Boolean.FALSE, service.status().syncAvailable());
    }

    @Test
    void revokedDeviceMapsToStableCode() {
        server.setRejectDevice(true);
        service.enable(RecoveryCredential.generate());
        SyncException failure = assertThrows(SyncException.class, service::syncNow);
        assertEquals(SyncException.Code.DEVICE_REVOKED, failure.code());
    }

    @Test
    void keyEnvelopePayloadIsPwaDecodable() {
        RecoveryCredential credential = RecoveryCredential.generate();
        service.enable(credential);
        FakeSyncServer.Stored envelope = server.records("KEY_ENVELOPE").get(0);
        byte[] opened = application.sync.SyncEnvelopeCodec.openKeyEnvelope(envelope.payload,
                credential.secretBytes(), SyncTestHarness.WORKSPACE, 1);
        byte[] expected = SyncTestHarness.syncKey();
        org.junit.jupiter.api.Assertions.assertArrayEquals(expected, opened);
        java.util.Map<String, Object> json = util.SimpleJson.asObject(
                util.SimpleJson.parse(envelope.payload));
        assertEquals(210000, ((Number) json.get("iterations")).intValue());
        assertEquals("PBKDF2-HMAC-SHA256", json.get("kdf"));
    }
}
