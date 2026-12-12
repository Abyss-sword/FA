package e2e;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import application.backup.BackupException;
import application.backup.BackupProgressListener;
import application.backup.BackupRestoreCoordinator;
import application.backup.BackupScope;
import application.backup.CancellationToken;
import application.backup.CloudBackupService;
import application.cloud.api.CloudApiClient;
import application.cloud.api.CloudApiErrorCode;
import application.cloud.api.CloudApiResult;
import application.cloud.api.CloudBackupCreateRequest;
import application.cloud.api.CloudBackupDetail;
import application.cloud.api.CloudBackupPolicy;
import application.cloud.api.CloudBackupQuota;
import application.cloud.api.CloudBackupSummary;
import application.cloud.api.CloudBackupUpload;
import application.cloud.api.CloudDevice;
import application.cloud.api.CloudEntitlement;
import application.cloud.api.CloudKeyEnvelope;
import application.cloud.api.CloudWorkspace;
import application.identity.LocalWorkspace;
import application.identity.WorkspaceRegistry;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import storage.Database;
import storage.identity.IdentityDatabase;
import util.SimpleJson;
import util.StoragePaths;

/**
 * 3.5-A 真实联调：本地 Keycloak + PostgreSQL + Cloud Server + LocalFileBackupObjectStore。
 *
 * <p>流程：客户端 A 创建合成业务数据 → 登录/绑定/设备登记/授予 CLOUD_BACKUP →
 * 初始化恢复凭据 → 加密上传 → 客户端 B（独立数据根/设备键）登录同账号 →
 * 无凭据/错凭据失败 → 正确凭据解密 → 恢复至新工作区 → 校验训练/饮食/身体/
 * 决策/照片一致；再验证越权、撤销设备、幂等/冲突、工作区解绑清理。</p>
 *
 * <p>默认跳过；设置 FA_E2E=1 且本地环境已启动时运行。测试不写 %APPDATA%，
 * 全部数据在 @TempDir；证据写到 target/e2e-3.5a/。</p>
 */
@EnabledIfEnvironmentVariable(named = "FA_E2E_BACKUP", matches = "1")
class RealCloudBackupE2ETest {

    private static final String CLOUD_BASE = env("FA_E2E_CLOUD_BASE", "http://127.0.0.1:8081");
    private static final String ISSUER = env("FA_OIDC_ISSUER_URI",
            "http://127.0.0.1:8180/realms/fitnessanalyzer");
    private static final String CLIENT_ID = env("FA_TEST_CLIENT_ID", "fitnessanalyzer-desktop");
    private static final String USER_A = env("FA_TEST_USER_A", "fa.test.a@fitnessanalyzer.example");
    private static final String PASSWORD_A = env("FA_TEST_PASSWORD_A", "FaTestA!2345");
    private static final String USER_B = env("FA_TEST_USER_B", "fa.test.b@fitnessanalyzer.example");
    private static final String PASSWORD_B = env("FA_TEST_PASSWORD_B", "FaTestB!2345");
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10)).build();

    @TempDir
    Path temp;

    private final List<String> evidence = new ArrayList<>();

    @Test
    void realCloudBackupEncryptUploadAndRestoreOnSecondClient() throws Exception {
        assumeEnvironmentUp();
        Path rootA = Files.createDirectories(temp.resolve("client-a"));
        Path rootB = Files.createDirectories(temp.resolve("client-b"));
        String localWorkspaceId = "ws-e2e-" + UUID.randomUUID();
        Path workspaceA = Files.createDirectories(rootA.resolve("workspaces").resolve(localWorkspaceId));
        createAndSeedWorkspaceA(workspaceA);
        LocalWorkspace workspaceAObj = new LocalWorkspace(localWorkspaceId, "E2E 客户端 A",
                workspaceA, LocalWorkspace.STATE_VERIFIED, Instant.now().toString(),
                Instant.now().toString(), Database.SCHEMA_VERSION, null);

        String tokenA = login(USER_A, PASSWORD_A);
        String deviceKeyA = UUID.randomUUID().toString();
        CloudApiClient clientA = new CloudApiClient(URI.create(CLOUD_BASE), new StaticTokenSource(tokenA))
                .withDeviceKey(deviceKeyA);
        CloudWorkspace remote = require(clientA.registerWorkspace(localWorkspaceId,
                "E2E 真实联调", Database.SCHEMA_VERSION), "register workspace");
        String remoteWorkspaceId = remote.id();
        record("workspace registered: " + remoteWorkspaceId);
        CloudDevice deviceA = require(clientA.registerDevice(remoteWorkspaceId, deviceKeyA,
                "E2E 客户端 A", "WINDOWS"), "register device A");
        record("device A registered: " + deviceA.id());
        grantBackupEntitlement(remoteWorkspaceId);

        CloudBackupService serviceA = new CloudBackupService(rootA, workspaceAObj, clientA,
                remoteWorkspaceId, new application.cloud.credentials.WindowsDpapiKeyProtector());
        CloudBackupService.RecoverySetup recovery = serviceA.initializeRecoveryCredential("E2E A");
        assertNotNull(recovery.displayForm());
        assertTrue(recovery.displayForm().split("-").length >= 7);
        serviceA.enable(new BackupScope(true, true, true));
        CloudBackupService.CloudBackupStatus enabled = serviceA.status();
        assertTrue(enabled.entitlementActive(), "CLOUD_BACKUP 权益未生效");
        record("recovery credential initialized: keyVersion=" + recovery.keyVersion());

        CloudBackupService.CloudBackupRun run = serviceA.backupNow(BackupProgressListener.NOOP,
                CancellationToken.never());
        assertNotNull(run);
        assertTrue(run.containerBytes() > 0);
        List<CloudBackupSummary> history = serviceA.history();
        assertFalse(history.isEmpty(), "云端历史为空");
        String backupId = history.get(0).backupId();
        CloudBackupDetail detail = serviceA.detail(backupId);
        assertEquals(1, detail.keyVersion());
        assertEquals(Database.SCHEMA_VERSION, detail.schemaVersion());
        assertTrue(detail.ciphertextBytes() > 0);
        record("backup committed: " + backupId + " containerBytes=" + run.containerBytes()
                + " chunks=" + detail.chunkCount());
        CloudBackupQuota quota = serviceA.quota();
        assertTrue(quota.usedBytes() > 0, "云端配额未计入备份");
        assertTrue(quota.quotaBytes() > quota.usedBytes());
        CloudBackupPolicy policy = serviceA.policy();
        assertEquals(10, policy.maxVersions());

        // 幂等：同一 clientBackupId 再创建上传会话应返回同一个 uploadId。
        String clientBackupUuid = UUID.randomUUID().toString();
        Map<String, Object> manifest = publicManifest(2048, 65536, 64);
        CloudBackupUpload first = require(clientA.createBackupUpload(remoteWorkspaceId,
                new CloudBackupCreateRequest(clientBackupUuid, manifest)), "create upload");
        CloudBackupUpload second = require(clientA.createBackupUpload(remoteWorkspaceId,
                new CloudBackupCreateRequest(clientBackupUuid, manifest)), "replay create upload");
        assertEquals(first.uploadId(), second.uploadId(), "上传会话不幂等");
        CloudApiResult<Void> cancelled = clientA.cancelBackupUpload(remoteWorkspaceId,
                first.uploadId());
        assertTrue(cancelled.isSuccess());
        // 非法 manifest（chunkCount 与 ciphertextBytes 不满足 ceil）应被服务端拒绝。
        Map<String, Object> bad = publicManifest(2048, 65536, 64);
        bad.put("chunkCount", 99);
        CloudApiResult<CloudBackupUpload> badRequest = clientA.createBackupUpload(remoteWorkspaceId,
                new CloudBackupCreateRequest(UUID.randomUUID().toString(), bad));
        assertTrue(badRequest.isFailure(), "非法 chunkCount 未被拒绝");
        record("idempotency and manifest validation verified");

        // 客户端 B：独立数据根 + 独立设备键 + 新登录会话。
        String tokenA2 = login(USER_A, PASSWORD_A);
        String deviceKeyB = UUID.randomUUID().toString();
        CloudApiClient clientB = new CloudApiClient(URI.create(CLOUD_BASE), new StaticTokenSource(tokenA2))
                .withDeviceKey(deviceKeyB);
        CloudDevice deviceB = require(clientB.registerDevice(remoteWorkspaceId, deviceKeyB,
                "E2E 客户端 B", "WINDOWS"), "register device B");
        Path restoreRootB = Files.createDirectories(rootB.resolve("workspaces").resolve("ws-e2e-target"));
        LocalWorkspace workspaceBObj = new LocalWorkspace("ws-e2e-target", "E2E 客户端 B",
                restoreRootB, LocalWorkspace.STATE_PROVISIONING, Instant.now().toString(),
                Instant.now().toString(), 0, null);
        CloudBackupService serviceB = new CloudBackupService(rootB, workspaceBObj, clientB,
                remoteWorkspaceId, new application.cloud.credentials.WindowsDpapiKeyProtector());
        BackupException wrong = assertThrows(BackupException.class, () ->
                serviceB.prepareRestore(backupId, "AAAA-BBBB-CCCC-DDDD-EEEE-FFFF-GGGG-HHHH",
                        BackupProgressListener.NOOP, CancellationToken.never()));
        assertEquals(BackupException.Code.WRONG_RECOVERY_CREDENTIAL, wrong.code());
        record("client B rejected wrong recovery credential");

        BackupRestoreCoordinator.RestoreSession session = serviceB.prepareRestore(backupId,
                recovery.displayForm(), BackupProgressListener.NOOP, CancellationToken.never());
        try {
            assertEquals(2, session.preview().tableCounts().get("training_session").intValue());
            assertEquals(1, session.preview().tableCounts().get("diet_entry").intValue());
            assertEquals(1, session.preview().tableCounts().get("body_data").intValue());
            assertEquals(1, session.preview().tableCounts().get("recommendation").intValue());
            assertEquals(1, session.preview().tableCounts().get("action_proposal").intValue());
            assertEquals(1, session.preview().tableCounts().get("ai_message").intValue());
            assertEquals(1, session.preview().tableCounts().get("agent_memory").intValue());
            assertEquals(1, session.preview().photoCount());
            WrappedRegistry registryB = registry(rootB);
            LocalWorkspace restored = serviceB.restoreToNewWorkspace(session, registryB.registry,
                    "E2E 恢复工作区", null);
            assertTrue(restored.verified());
            Path db = restored.directory().resolve("fitness_analyzer.db");
            assertEquals(2, count(db, "training_session"));
            assertEquals(1, count(db, "diet_entry"));
            assertEquals(1, count(db, "body_data"));
            assertEquals(1, count(db, "recommendation"));
            assertEquals(1, count(db, "action_proposal"));
            assertEquals(1, count(db, "ai_message"));
            assertEquals(1, count(db, "agent_memory"));
            assertEquals("80.5", scalar(db, "SELECT weight FROM body_data LIMIT 1"));
            assertEquals("深蹲", scalar(db, "SELECT exercise_name FROM training_record LIMIT 1"));
            assertTrue(Files.isRegularFile(restored.directory()
                    .resolve("photos/vault/photo-1.fapv")));
            assertEquals(37, Files.size(restored.directory().resolve("vault/photo.key")));
            assertTrue(Files.isRegularFile(restored.directory().resolve("restore-info.json")));
            record("client B restored to new workspace " + restored.id());
        } finally {
            session.close();
        }

        // 契约：B 账号不能访问 A 的工作区。
        CloudApiClient clientOtherAccount = new CloudApiClient(URI.create(CLOUD_BASE),
                new StaticTokenSource(login(USER_B, PASSWORD_B))).withDeviceKey(deviceKeyB);
        CloudApiResult<CloudBackupQuota> crossAccount = clientOtherAccount.getBackupQuota(remoteWorkspaceId);
        assertTrue(crossAccount.isFailure(), "账号 B 不应能访问账号 A 的工作区");
        assertTrue(crossAccount.error().code() == CloudApiErrorCode.FORBIDDEN
                || crossAccount.error().code() == CloudApiErrorCode.NOT_FOUND
                || crossAccount.error().code() == CloudApiErrorCode.BAD_REQUEST);
        record("cross-account access denied: " + crossAccount.error().code());

        // 撤销客户端 B 设备后，B 的云备份调用必须被拒绝。
        require(clientA.revokeDevice(remoteWorkspaceId, deviceB.id()), "revoke device B");
        CloudApiResult<CloudBackupQuota> revoked = clientB.getBackupQuota(remoteWorkspaceId);
        assertTrue(revoked.isFailure(), "撤销设备后仍可访问云备份");
        assertTrue(revoked.httpStatus() == 403 || revoked.httpStatus() == 401
                        || revoked.error().code() == CloudApiErrorCode.FORBIDDEN,
                "撤销设备未返回 403：" + revoked);
        record("revoked device denied: " + revoked.error().code());

        // 工作区解绑应联动删除云备份（服务端异步任务；轮询直到对象清零）。
        CloudApiResult<Void> unbind = clientA.unbindWorkspace(remoteWorkspaceId);
        assertTrue(unbind.isSuccess(), "解绑工作区失败：" + unbind);
        boolean cleaned = waitForBackupDeletion(remoteWorkspaceId, backupId, Duration.ofSeconds(90));
        assertTrue(cleaned, "工作区解绑后云备份对象未清理");
        record("workspace unbind linked cloud backup deletion");

        writeEvidence(rootA);
    }

    // ---------------------------------------------------------------- setup

    private static void assumeEnvironmentUp() {
        try {
            HttpResponse<String> health = HTTP.send(HttpRequest.newBuilder(URI.create(CLOUD_BASE + "/health"))
                    .timeout(Duration.ofSeconds(5)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            Assumptions.assumeTrue(health.statusCode() == 200, "Cloud Server 不可用");
        } catch (Exception e) {
            Assumptions.abort("Cloud Server 不可用：" + e.getClass().getSimpleName());
        }
    }

    private void createAndSeedWorkspaceA(Path workspaceA) throws Exception {
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, workspaceA.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        Path db = workspaceA.resolve("fitness_analyzer.db");
        try (Connection connection = DriverManager.getConnection(
                "jdbc:sqlite:" + db.toAbsolutePath().toString().replace('\\', '/'))) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("INSERT INTO training_plan(name,description) VALUES('E2E 计划','')");
                statement.execute("INSERT INTO training_session(user_id,plan_id,training_date,title) "
                        + "VALUES(1,1,'2026-12-01','腿')");
                statement.execute("INSERT INTO training_session(user_id,plan_id,training_date,title) "
                        + "VALUES(1,1,'2026-12-03','推')");
                statement.execute("INSERT INTO training_record(session_id,exercise_name) VALUES(1,'深蹲')");
                statement.execute("INSERT INTO training_set(record_id,set_order,weight,reps) VALUES(1,1,100,5)");
                statement.execute("INSERT INTO body_data(user_id,date,weight) VALUES(1,'2026-12-01',80.5)");
                statement.execute("INSERT INTO diet_entry(entry_date,meal,name,calories,protein,carbs,fat) "
                        + "VALUES('2026-12-01','午餐','鸡胸',500,50,20,10)");
                statement.execute("INSERT INTO recommendation(id,profile_id,type,payload_json,status) "
                        + "VALUES('rec-e2e','00000000-0000-0000-0000-000000000001','LOAD','{}','ACTIVE')");
                statement.execute("INSERT INTO action_proposal(id,profile_id,kind,payload_json,"
                        + "payload_hash,state) VALUES('prop-e2e','00000000-0000-0000-0000-000000000001',"
                        + "'LOAD','{}','" + "0".repeat(64) + "','ACTIVE')");
                statement.execute("INSERT INTO ai_conversation(plan_name,conversation_id,title) "
                        + "VALUES('E2E 计划','conv-e2e','聊天')");
                statement.execute("INSERT INTO ai_message(conversation_pk,sort_order,role,content) "
                        + "VALUES(1,1,'user','聊天内容')");
                statement.execute("INSERT INTO agent_memory(id,profile_id,category,memory_key,value,"
                        + "confidence,created_at,updated_at,revision) VALUES('mem-e2e',"
                        + "'00000000-0000-0000-0000-000000000001','PREF','k','v','HIGH',"
                        + "'2026-12-01T00:00:00Z','2026-12-01T00:00:00Z',1)");
            }
        }
        Files.createDirectories(workspaceA.resolve("photos/vault"));
        Files.write(workspaceA.resolve("photos/vault/photo-1.fapv"),
                "encrypted-photo-e2e".getBytes(StandardCharsets.UTF_8));
        Files.createDirectories(workspaceA.resolve("vault"));
        byte[] photoKey = new byte[37];
        System.arraycopy("FAPK".getBytes(StandardCharsets.US_ASCII), 0, photoKey, 0, 4);
        photoKey[4] = 1;
        byte[] random = new byte[32];
        new java.security.SecureRandom().nextBytes(random);
        System.arraycopy(random, 0, photoKey, 5, 32);
        Files.write(workspaceA.resolve("vault/photo.key"), photoKey);
        try (Connection connection = DriverManager.getConnection(
                "jdbc:sqlite:" + db.toAbsolutePath().toString().replace('\\', '/'));
             PreparedStatement statement = connection.prepareStatement(
                     "INSERT INTO progress_photo(uuid,photo_date,\"view\",encrypted_path,sha256,created_at) "
                             + "VALUES(?,?,?,?,?,?)")) {
            statement.setString(1, "photo-1");
            statement.setString(2, "2026-12-01");
            statement.setString(3, "FRONT");
            statement.setString(4, "photos/vault/photo-1.fapv");
            statement.setString(5, "0".repeat(64));
            statement.setString(6, "2026-12-01T00:00:00Z");
            statement.executeUpdate();
        }
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    private static WrappedRegistry registry(Path root) {
        try {
            IdentityDatabase identity = new IdentityDatabase(root.resolve("identity.db"));
            identity.initialize();
            return new WrappedRegistry(new WorkspaceRegistry(identity, root));
        } catch (Exception e) {
            throw new IllegalStateException("创建测试工作区注册表失败", e);
        }
    }

    private record WrappedRegistry(WorkspaceRegistry registry) {
    }

    // ------------------------------------------------------------- entitlements

    private static void grantBackupEntitlement(String remoteWorkspaceId) throws Exception {
        String url = dbUrl();
        String user = env("FA_CLOUD_DB_USER", "fa");
        String password = env("FA_CLOUD_DB_PASSWORD", "fa_dev_password");
        try (Connection connection = DriverManager.getConnection(url, user, password)) {
            connection.setAutoCommit(false);
            int updated;
            try (PreparedStatement statement = connection.prepareStatement(
                    "UPDATE fa_entitlement SET status='ACTIVE', source='ADMIN', updated_at=now() "
                            + "WHERE workspace_id=? AND feature='cloud_backup' AND deleted_at IS NULL")) {
                statement.setObject(1, UUID.fromString(remoteWorkspaceId));
                updated = statement.executeUpdate();
            }
            if (updated == 0) {
                try (PreparedStatement statement = connection.prepareStatement(
                        "INSERT INTO fa_entitlement(id,workspace_id,feature,status,source) "
                                + "VALUES(?,?,'cloud_backup','ACTIVE','ADMIN')")) {
                    statement.setObject(1, UUID.randomUUID());
                    statement.setObject(2, UUID.fromString(remoteWorkspaceId));
                    statement.executeUpdate();
                }
            }
            connection.commit();
        }
    }

    // ------------------------------------------------------------------ login

    private static String login(String username, String password) throws Exception {
        String tokenEndpoint = ISSUER + "/protocol/openid-connect/token";
        String body = "grant_type=password&client_id=" + encode(CLIENT_ID)
                + "&username=" + encode(username) + "&password=" + encode(password)
                + "&scope=openid";
        HttpResponse<String> response = HTTP.send(HttpRequest.newBuilder(URI.create(tokenEndpoint))
                .timeout(Duration.ofSeconds(20))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() != 200) {
            throw new IllegalStateException("Keycloak 登录失败：" + response.statusCode());
        }
        Map<String, Object> json = object(response.body());
        String token = text(json, "access_token");
        if (token.isBlank()) {
            throw new IllegalStateException("Keycloak 未返回 access_token");
        }
        return token;
    }

    private static final class StaticTokenSource implements CloudApiClient.AccessTokenSource {
        private final String token;

        private StaticTokenSource(String token) {
            this.token = token;
        }

        @Override
        public CloudApiClient.Lease acquire(boolean forceRefresh) {
            return new CloudApiClient.Lease("e2e", token,
                    Instant.now().getEpochSecond() + 3600);
        }
    }

    // ---------------------------------------------------------------- cleanup

    private static boolean waitForBackupDeletion(String remoteWorkspaceId, String backupId,
                                                  Duration timeout) throws Exception {
        String url = dbUrl();
        String user = env("FA_CLOUD_DB_USER", "fa");
        String password = env("FA_CLOUD_DB_PASSWORD", "fa_dev_password");
        DriverManager.setLoginTimeout(5);
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            try (Connection connection = DriverManager.getConnection(url, user, password);
                 PreparedStatement statement = connection.prepareStatement(
                         "SELECT count(*) FROM fa_backup_object WHERE backup_id=?")) {
                statement.setObject(1, UUID.fromString(backupId));
                try (ResultSet result = statement.executeQuery()) {
                    if (result.next() && result.getLong(1) == 0L) {
                        return true;
                    }
                }
            } catch (java.sql.SQLException transientFailure) {
                // 本地 PostgreSQL 偶尔在 SSL 协商/连接建立阶段超时：继续轮询，不让测试基础设施抖动掩盖清理结果。
            }
            Thread.sleep(2000);
        }
        return false;
    }

    // ---------------------------------------------------------------- helpers

    private static Map<String, Object> publicManifest(long ciphertextBytes, int chunkSize,
                                                      int plaintextBytes) {
        int chunkCount = (int) ((ciphertextBytes + chunkSize - 1L) / chunkSize);
        Map<String, Object> scope = new LinkedHashMap<>();
        scope.put("training", true);
        scope.put("diet", true);
        scope.put("body", true);
        scope.put("goals", true);
        scope.put("decisions", true);
        scope.put("photos", false);
        scope.put("aiChat", false);
        scope.put("agentMemory", false);
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("containerFormat", "FABK-1");
        manifest.put("cipherSuite", "AES-256-GCM-CHUNKED-1");
        manifest.put("schemaVersion", Database.SCHEMA_VERSION);
        manifest.put("keyVersion", 1);
        manifest.put("chunkSize", chunkSize);
        manifest.put("chunkCount", chunkCount);
        manifest.put("plaintextBytes", plaintextBytes);
        manifest.put("ciphertextBytes", ciphertextBytes);
        manifest.put("contentSha256", "0".repeat(64));
        manifest.put("scope", scope);
        manifest.put("createdAt", Instant.now().toString());
        manifest.put("deviceLabel", "E2E");
        return manifest;
    }

    private static void record(String line) {
        System.out.println("[E2E] " + line);
    }

    private void writeEvidence(Path rootA) throws IOException {
        Path dir = Path.of("target", "e2e-3.5a");
        Files.createDirectories(dir);
        Path file = dir.resolve("evidence-" + System.currentTimeMillis() + ".log");
        List<String> lines = new ArrayList<>();
        lines.add("3.5-A real cloud backup E2E");
        lines.add("timestamp=" + Instant.now());
        lines.addAll(evidence);
        lines.add("workspaceRoot=" + rootA.getFileName());
        lines.add("result=PASS");
        Files.write(file, lines, StandardCharsets.UTF_8);
        System.out.println("[E2E] evidence: " + file.toAbsolutePath());
    }

    private static long count(Path db, String table) {
        String value = scalar(db, "SELECT COUNT(*) FROM \"" + table + "\"");
        return value == null ? 0 : Long.parseLong(value);
    }

    private static String scalar(Path db, String sql) {
        try (Connection connection = DriverManager.getConnection(
                "jdbc:sqlite:" + db.toAbsolutePath().toString().replace('\\', '/'));
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(sql)) {
            return result.next() ? result.getString(1) : null;
        } catch (Exception e) {
            throw new IllegalStateException("查询测试数据库失败", e);
        }
    }

    private static <T> T require(CloudApiResult<T> result, String action) {
        if (result.isFailure()) {
            throw new IllegalStateException(action + "失败：" + result.error());
        }
        return result.value();
    }

    private static Map<String, Object> object(String text) {
        Object parsed = SimpleJson.parse(text);
        if (parsed instanceof Map<?, ?> map) {
            Map<String, Object> typed = new LinkedHashMap<>();
            map.forEach((key, value) -> typed.put(String.valueOf(key), value));
            return typed;
        }
        return Map.of();
    }

    private static String text(Map<String, Object> map, String key) {
        Object value = map.get(key);
        return value == null ? "" : String.valueOf(value);
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private static String dbUrl() {
        String url = env("FA_CLOUD_DB_URL", "jdbc:postgresql://127.0.0.1:55432/fitnessanalyzer");
        if (url.contains("sslmode=")) {
            return url;
        }
        return url + (url.contains("?") ? "&" : "?") + "sslmode=disable";
    }
}

