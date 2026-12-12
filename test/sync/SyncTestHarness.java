package sync;

import application.backup.crypto.BackupCryptoException;
import application.backup.crypto.LocalKeyProtector;
import application.backup.crypto.WorkspaceKeyStore;
import application.identity.LocalWorkspace;
import application.sync.SyncEnvelopeCodec;
import application.sync.SyncKeyService;
import application.sync.SyncSessionRecord;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Assumptions;
import storage.Database;
import storage.TrainingSessionStorage;
import util.StoragePaths;

/**
 * 同步测试夹具：共享临时 SQLite 数据目录 + 测试用 WMK 保护器；绝不触碰真实 %APPDATA%。
 *
 * <p>与 3.5-A 备份测试相同的隔离方式：系统属性指向临时目录 → StoragePaths 重置 →
 * Database 重置并初始化，因此 v21 迁移会真实执行。</p>
 */
final class SyncTestHarness {

    static final String WORKSPACE = "11111111-2222-3333-4444-555555555555";
    static final String LOCAL_WORKSPACE_ID = "sync-test-workspace";
    static final String DEVICE_ID = "44444444-5555-6666-7777-888888888888";

    private static Path dataDir;
    private static LocalKeyProtector protector;
    private static boolean keyStoreReady;

    private SyncTestHarness() {
    }

    static synchronized void ensure() {
        if (dataDir != null) {
            return;
        }
        try {
            Path target = Path.of(System.getProperty("java.io.tmpdir", "target"));
            Files.createDirectories(target);
            dataDir = Files.createTempDirectory(target, "fa-sync-it-");
        } catch (Exception e) {
            throw new IllegalStateException("无法创建同步测试临时目录", e);
        }
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, dataDir.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        protector = new TestProtector();
    }

    static Path dataRoot() {
        ensure();
        return dataDir;
    }

    static LocalWorkspace workspace() {
        ensure();
        Path directory = dataDir.resolve("workspace-A");
        try {
            Files.createDirectories(directory);
        } catch (Exception e) {
            throw new IllegalStateException("无法创建测试工作区目录", e);
        }
        return new LocalWorkspace(LOCAL_WORKSPACE_ID, "同步测试工作区", directory,
                LocalWorkspace.STATE_VERIFIED, "2026-12-01T00:00:00Z", null,
                Database.SCHEMA_VERSION, null);
    }

    static LocalKeyProtector protector() {
        ensure();
        return protector;
    }

    /** 初始化工作区密钥库（随机 WMK）并返回当前同步密钥副本。 */
    static synchronized byte[] syncKey() {
        ensure();
        try {
            WorkspaceKeyStore store = new WorkspaceKeyStore(dataDir, LOCAL_WORKSPACE_ID,
                    protector);
            if (!keyStoreReady) {
                if (!store.hasKey()) {
                    store.initialize();
                }
                keyStoreReady = true;
            }
            try (SyncKeyService.SyncKey key = new SyncKeyService(dataDir, LOCAL_WORKSPACE_ID,
                    protector).current()) {
                return key.copyKey();
            }
        } catch (RuntimeException e) {
            throw new IllegalStateException("初始化同步测试密钥失败", e);
        }
    }

    static int syncKeyVersion() {
        ensure();
        return new SyncKeyService(dataDir, LOCAL_WORKSPACE_ID, protector).currentKeyVersion();
    }

    /** 清空业务与同步表（保留 schema 与动作库种子）。 */
    static synchronized void clearAll() {
        ensure();
        try (Connection connection = Database.getConnection();
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("DELETE FROM training_set");
            statement.executeUpdate("DELETE FROM training_record");
            statement.executeUpdate("DELETE FROM training_session");
            statement.executeUpdate("DELETE FROM training_plan");
            statement.executeUpdate("DELETE FROM sync_receipt");
            statement.executeUpdate("DELETE FROM sync_conflict");
            statement.executeUpdate("DELETE FROM planned_workout_exercise");
            statement.executeUpdate("DELETE FROM planned_workout");
            statement.executeUpdate("DELETE FROM plan_version");
        } catch (Exception e) {
            throw new IllegalStateException("清理同步测试数据失败", e);
        }
    }

    static TrainingSessionStorage storage() {
        return new TrainingSessionStorage();
    }

    /** 构造契约 §3.3 的 SESSION 记录并加密为服务端 payload。 */
    static String sealSession(byte[] syncKey, String workspaceId, SyncSessionRecord record,
                              byte[] nonce) {
        String plaintext = record.toPlaintextJson();
        return SyncEnvelopeCodec.sealRecordWithNonce(syncKey, workspaceId, "SESSION",
                record.sessionUuid(), 1, syncKeyVersion(),
                plaintext.getBytes(StandardCharsets.UTF_8),
                nonce == null ? randomNonce() : nonce);
    }

    static SyncSessionRecord sessionRecord(String sessionUuid, double weightKg, int reps) {
        return new SyncSessionRecord(sessionUuid, sessionUuid, LocalDate.parse("2026-12-07"),
                "Push A", "22222222-3333-4444-5555-666666666666", LocalDate.parse("2026-12-07"),
                3, "Push A", "2026-12-07T08:00:00Z", "2026-12-07T08:40:00Z", "Asia/Shanghai",
                DEVICE_ID, "2026-12-07T08:40:05Z",
                List.of(new SyncSessionRecord.Exercise(1, "Bench Press",
                        List.of(new SyncSessionRecord.Set("55555555-6666-7777-8888-999999999999",
                                "55555555-6666-7777-8888-999999999999", 1, weightKg, reps, true,
                                "2026-12-07T08:10:00Z", 8.0, 2.0, false, false, 90)))));
    }

    /** 插入一条计划日程（v8 planned_workout 结构）；返回 workoutUuid。 */
    static String insertPlanned(String planName, LocalDate date, String workoutName,
                                String planVersionId, String prescriptionJson) {
        ensure();
        // 必须走 PlannedWorkoutStore.insertScheduled：workout_date 由驱动 setDate 写入，
        // 与 scheduledBetween 的 setDate 比较保持一致（手写字符串会因存储类型不一致漏读）。
        String[] uuid = new String[1];
        try {
            Database.inTransaction(connection -> {
                uuid[0] = service.PlannedWorkoutStore.insertScheduled(connection,
                        new service.PlannedWorkoutStore.NewScheduledWorkout(planName, date,
                                workoutName, "", planVersionId, prescriptionJson, List.of(),
                                service.PlannedWorkoutStore.STATE_PLANNED));
                try (PreparedStatement update = connection.prepareStatement(
                        "UPDATE planned_workout SET revision = 2 WHERE uuid = ?")) {
                    update.setString(1, uuid[0]);
                    update.executeUpdate();
                }
                return null;
            }, "插入测试日程失败");
        } catch (RuntimeException e) {
            throw e;
        }
        return uuid[0];
    }

    static void insertPlanVersion(String id, String planUuid, int version, String createdAt) {
        ensure();
        executeUpdate("INSERT INTO plan_version(id, plan_id, plan_uuid, version, created_at,"
                + " reason, parent_version_id, snapshot_json, published)"
                + " VALUES(?,?,?,?,?,?,?,?,?)",
                id, null, planUuid, version, createdAt, "MANUAL", null, "{}", 1);
    }

    static void executeUpdate(String sql, Object... parameters) {
        ensure();
        try (Connection connection = Database.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < parameters.length; index++) {
                statement.setObject(index + 1, parameters[index]);
            }
            statement.executeUpdate();
        } catch (Exception e) {
            throw new IllegalStateException("执行测试 SQL 失败：" + sql, e);
        }
    }

    static long queryLong(String sql, Object... parameters) {
        ensure();
        try (Connection connection = Database.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < parameters.length; index++) {
                statement.setObject(index + 1, parameters[index]);
            }
            try (var rs = statement.executeQuery()) {
                return rs.next() ? rs.getLong(1) : -1L;
            }
        } catch (Exception e) {
            throw new IllegalStateException("执行测试查询失败：" + sql, e);
        }
    }

    static String queryString(String sql, Object... parameters) {
        ensure();
        try (Connection connection = Database.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int index = 0; index < parameters.length; index++) {
                statement.setObject(index + 1, parameters[index]);
            }
            try (var rs = statement.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        } catch (Exception e) {
            throw new IllegalStateException("执行测试查询失败：" + sql, e);
        }
    }

    static byte[] randomNonce() {
        byte[] nonce = new byte[12];
        new SecureRandom().nextBytes(nonce);
        return nonce;
    }

    /** 测试用密钥保护器：AES-GCM 固定测试密钥，仅用于测试隔离。 */
    static final class TestProtector implements LocalKeyProtector {
        private static final byte[] KEY = "0123456789abcdef0123456789abcdef"
                .getBytes(StandardCharsets.US_ASCII);

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public String name() {
            return "sync-test-protector";
        }

        @Override
        public byte[] protect(byte[] plaintext) {
            try {
                byte[] iv = new byte[12];
                new SecureRandom().nextBytes(iv);
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(KEY, "AES"),
                        new GCMParameterSpec(128, iv));
                byte[] ciphertext = cipher.doFinal(plaintext);
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                out.write(iv);
                out.write(ciphertext);
                return out.toByteArray();
            } catch (Exception e) {
                throw new BackupCryptoException(BackupCryptoException.Code.INVALID_ARGUMENT,
                        "测试保护失败", e);
            }
        }

        @Override
        public byte[] unprotect(byte[] blob) {
            try {
                byte[] iv = java.util.Arrays.copyOfRange(blob, 0, 12);
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(KEY, "AES"),
                        new GCMParameterSpec(128, iv));
                byte[] plaintext = new byte[blob.length - 12];
                int written = cipher.doFinal(blob, 12, blob.length - 12, plaintext, 0);
                return written == plaintext.length ? plaintext
                        : java.util.Arrays.copyOf(plaintext, written);
            } catch (Exception e) {
                throw new BackupCryptoException(BackupCryptoException.Code.INVALID_ARGUMENT,
                        "测试解保护失败", e);
            }
        }
    }

    static void requireJavaFx(boolean ready) {
        Assumptions.assumeTrue(ready, "当前环境无 JavaFX 显示，跳过 UI 测试");
    }
}
