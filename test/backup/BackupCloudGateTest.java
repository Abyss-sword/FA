package backup;

import static backup.BackupSecurityFixture.WORKSPACE_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import application.backup.BackupException;
import application.backup.BackupPublicManifest;
import application.backup.BackupReceipt;
import application.backup.BackupScope;
import application.backup.CloudBackupConfig;
import application.backup.CloudBackupConfigStore;
import application.backup.CloudBackupService;
import application.backup.CancellationToken;
import application.backup.BackupProgressListener;
import application.backup.crypto.LocalKeyProtector;
import application.cloud.api.CloudApiClient;
import application.identity.LocalWorkspace;
import cloud.support.FakeCloudApiServer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A2 云备份门禁：默认关闭、显式启用 + 权益 + 设备会话缺一不可；
 * 本地配置与公开清单不得携带健康内容/路径/凭据。
 *
 * <p>本类用进程内 {@link FakeCloudApiServer} 做 <b>替身验证</b>（不启动真实 Cloud Server /
 * Keycloak / PostgreSQL）；真实服务端链路由 cloud-server 既有测试与 3.5-A E2E 证据覆盖，
 * 见审计文档“已验证/未验证”分栏。</p>
 */
class BackupCloudGateTest {

    private static final String REMOTE_WORKSPACE = "remote-a2";
    private static final Pattern JSON_KEY = Pattern.compile("\\\"([A-Za-z]+)\\\":");

    @TempDir
    Path temp;

    private BackupSecurityFixture fixture;
    private FakeCloudApiServer server;

    @BeforeEach
    void setUp() throws Exception {
        fixture = BackupSecurityFixture.create(temp);
        server = FakeCloudApiServer.start();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.close();
        }
        fixture.close();
    }

    @Test
    void cloudBackupIsDisabledByDefaultEvenWhenEntitlementIsActive() throws Exception {
        server.route("GET", "/v1/workspaces/" + REMOTE_WORKSPACE + "/entitlements",
                request -> FakeCloudApiServer.Response.json(200,
                        "[{\"feature\":\"cloud_backup\",\"status\":\"ACTIVE\"}]"));
        CloudBackupConfigStore store = new CloudBackupConfigStore(fixture.workspaceDir);
        CloudBackupConfig config = store.load();
        assertFalse(config.enabled(), "云备份必须在缺省配置下保持关闭");
        assertEquals(BackupScope.BASE, config.scope());
        assertEquals(0, config.keyVersion());
        assertTrue(config.recoveryEnvelopeId().isBlank());

        CloudBackupService service = service();
        BackupException failure = assertThrows(BackupException.class, () ->
                service.backupNow(BackupProgressListener.NOOP, CancellationToken.never()));
        assertEquals(BackupException.Code.NOT_CONFIGURED, failure.code());
        assertTrue(failure.getMessage().contains("尚未启用")
                || failure.getMessage().contains("未配置"));
        for (FakeCloudApiServer.Request request : server.requests()) {
            assertFalse(request.path().contains("/backups"),
                    "未启用时不得发起任何备份上传请求：" + request.path());
        }
        assertFalse(Files.exists(fixture.dataRoot.resolve("backup-temp")),
                "未启用时不得创建备份暂存目录");
    }

    @Test
    void backupWithoutCloudBackupEntitlementIsRejectedBeforeAnySnapshot() throws Exception {
        server.route("GET", "/v1/workspaces/" + REMOTE_WORKSPACE + "/entitlements",
                request -> FakeCloudApiServer.Response.json(200, "[]"));
        new CloudBackupConfigStore(fixture.workspaceDir)
                .save(CloudBackupConfig.disabled().withEnabled(true));
        CloudBackupService service = service();
        BackupException failure = assertThrows(BackupException.class, () ->
                service.backupNow(BackupProgressListener.NOOP, CancellationToken.never()));
        assertEquals(BackupException.Code.ENTITLEMENT_REQUIRED, failure.code());
        for (FakeCloudApiServer.Request request : server.requests()) {
            assertFalse(request.path().contains("/backups"),
                    "无权益时不得发起备份上传请求：" + request.path());
        }
    }

    @Test
    void revokedDeviceIsMappedToDeviceRevokedAndUploadIsNeverAttempted() throws Exception {
        server.route("GET", "/v1/workspaces/" + REMOTE_WORKSPACE + "/entitlements",
                request -> FakeCloudApiServer.Response.json(403,
                        "{\"code\":\"device_not_active\",\"message\":\"device inactive\","
                                + "\"requestId\":\"req-a2\"}"));
        new CloudBackupConfigStore(fixture.workspaceDir)
                .save(CloudBackupConfig.disabled().withEnabled(true));
        CloudBackupService service = service();
        BackupException failure = assertThrows(BackupException.class, () ->
                service.backupNow(BackupProgressListener.NOOP, CancellationToken.never()));
        assertEquals(BackupException.Code.DEVICE_REVOKED, failure.code());
        assertTrue(server.requests().stream().noneMatch(request ->
                request.path().contains("/backups")));
    }

    @Test
    void crossWorkspaceOrDeletedBackupIsReportedAsConflictWithoutLeakingExistence() throws Exception {
        server.route("DELETE", "/v1/workspaces/" + REMOTE_WORKSPACE + "/backups/bk-a2",
                request -> FakeCloudApiServer.Response.json(404,
                        "{\"code\":\"backup_not_found\",\"message\":\"not found\","
                                + "\"requestId\":\"req-a2\"}"));
        CloudBackupService service = service();
        BackupException failure = assertThrows(BackupException.class,
                () -> service.deleteBackup("bk-a2"));
        assertEquals(BackupException.Code.CLOUD_CONFLICT, failure.code());
        assertTrue(failure.getMessage().contains("删除云备份失败"));
    }

    @Test
    void localConfigCorruptionFailsClosedToDisabledAndJsonHasNoSecretFields() throws Exception {
        CloudBackupConfigStore store = new CloudBackupConfigStore(fixture.workspaceDir);
        BackupSecurityFixture.write(store.file(), "{corrupted");
        CloudBackupConfig broken = store.load();
        assertFalse(broken.enabled(), "损坏配置必须回退为关闭");
        assertEquals(BackupScope.BASE, broken.scope());

        store.save(CloudBackupConfig.disabled()
                .withScope(new BackupScope(true, true, true))
                .withRecovery("envelope-a2", 2)
                .withKeyVersion(2));
        String text = Files.readString(store.file(), StandardCharsets.UTF_8);
        assertEquals(Set.of("format", "enabled", "scope", "training", "diet", "body",
                "goals", "decisions", "photos", "aiChat", "agentMemory", "keyVersion",
                "recoveryEnvelopeId", "lastBackupId", "lastBackupAt", "updatedAt"),
                keys(text));
        for (String forbidden : new String[] {"accessToken", "refreshToken", "idToken",
                "apiKey", "password", "privateKey", "ciphertext", "recoveryCredential"}) {
            assertFalse(text.contains(forbidden), "配置不得包含凭据字段：" + forbidden);
        }
    }

    @Test
    void scopeJsonRejectsUnknownSensitiveCategoriesAndDisabledBase() {
        Map<String, Object> base = new LinkedHashMap<>();
        for (String key : new String[] {"training", "diet", "body", "goals", "decisions"}) {
            base.put(key, true);
        }
        Map<String, Object> unknown = new LinkedHashMap<>(base);
        unknown.put("contacts", true);
        BackupException unknownFailure = assertThrows(BackupException.class,
                () -> BackupScope.fromPublicJson(unknown));
        assertEquals(BackupException.Code.SCOPE_INVALID, unknownFailure.code());

        Map<String, Object> baseOff = new LinkedHashMap<>(base);
        baseOff.put("training", false);
        assertEquals(BackupException.Code.SCOPE_INVALID, assertThrows(BackupException.class,
                () -> BackupScope.fromPublicJson(baseOff)).code());

        Map<String, Object> nonBoolean = new LinkedHashMap<>(base);
        nonBoolean.put("photos", "yes");
        assertEquals(BackupException.Code.SCOPE_INVALID, assertThrows(BackupException.class,
                () -> BackupScope.fromPublicJson(nonBoolean)).code());

        new CloudBackupConfigStore(fixture.workspaceDir)
                .save(CloudBackupConfig.disabled().withScope(new BackupScope(true, true, true)));
        assertEquals(new BackupScope(true, true, true),
                new CloudBackupConfigStore(fixture.workspaceDir).load().scope());
    }

    @Test
    void publicManifestAndReceiptExposeOnlyStructuralMetadata() {
        BackupPublicManifest manifest = new BackupPublicManifest(
                BackupPublicManifest.CONTAINER_FORMAT, BackupPublicManifest.CIPHER_SUITE,
                20, 2, 65536, 1, 100, 120, "0".repeat(64),
                new BackupScope(true, true, true), "2026-12-01T00:00:00Z", "Windows");
        Map<String, Object> json = manifest.toJson();
        assertEquals(Set.of("containerFormat", "cipherSuite", "schemaVersion", "keyVersion",
                "chunkSize", "chunkCount", "plaintextBytes", "ciphertextBytes",
                "contentSha256", "scope", "createdAt", "deviceLabel"), json.keySet());
        String text = json.toString();
        assertFalse(text.contains("photos/vault"));
        assertFalse(text.contains("ai_message"));
        assertFalse(text.contains("agent_memory"));
        assertFalse(text.contains("A2-SECRET"));

        BackupReceipt receipt = new BackupReceipt(BackupReceipt.FORMAT, "a.fabin",
                "bk-a2", "2026-12-01T00:00:00Z", 20, 2, 65536, 1, 100, 120,
                "0".repeat(64), BackupScope.BASE, false, "3.5.0");
        Map<String, Object> receiptJson = receipt.toJson();
        assertEquals(Set.of("format", "fileName", "backupId", "createdAt", "schemaVersion",
                "keyVersion", "chunkSize", "chunkCount", "plaintextBytes", "ciphertextBytes",
                "contentSha256", "scope", "photoKeyIncluded", "appVersion"),
                receiptJson.keySet());
        String receiptText = receiptJson.toString();
        assertFalse(receiptText.contains("photos/vault"));
        assertFalse(receiptText.contains("ai_message"));
        assertFalse(receiptText.contains("A2-SECRET"));
    }

    // ---------------------------------------------------------------- helpers

    private CloudBackupService service() {
        CloudApiClient client = new CloudApiClient(server.baseUri(),
                forceRefresh -> new CloudApiClient.Lease("account-a2", "token-a2",
                        Instant.now().plusSeconds(3600).getEpochSecond()))
                .withDeviceKey("device-a2");
        LocalWorkspace workspace = new LocalWorkspace(WORKSPACE_ID, "A2 测试工作区",
                fixture.workspaceDir, LocalWorkspace.STATE_VERIFIED,
                "2026-01-01T00:00:00Z", "2026-01-01T00:00:00Z", 20, null);
        return new CloudBackupService(fixture.dataRoot, workspace, client, REMOTE_WORKSPACE,
                new TestProtector());
    }

    private static Set<String> keys(String text) {
        Set<String> keys = new TreeSet<>();
        Matcher matcher = JSON_KEY.matcher(text);
        while (matcher.find()) {
            keys.add(matcher.group(1));
        }
        return keys;
    }

    /** 测试用密钥保护器：不落盘真实密钥，避免依赖 Windows DPAPI。 */
    private static final class TestProtector implements LocalKeyProtector {
        @Override
        public boolean available() {
            return true;
        }

        @Override
        public String name() {
            return "a2-test-protector";
        }

        @Override
        public byte[] protect(byte[] plaintext) {
            byte[] out = new byte[plaintext.length];
            for (int index = 0; index < plaintext.length; index++) {
                out[index] = (byte) (plaintext[index] ^ 0x5A);
            }
            return out;
        }

        @Override
        public byte[] unprotect(byte[] blob) {
            byte[] out = new byte[blob.length];
            for (int index = 0; index < blob.length; index++) {
                out[index] = (byte) (blob[index] ^ 0x5A);
            }
            return out;
        }
    }
}
