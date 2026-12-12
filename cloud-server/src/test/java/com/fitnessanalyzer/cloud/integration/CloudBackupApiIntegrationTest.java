package com.fitnessanalyzer.cloud.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fitnessanalyzer.cloud.service.BackupCleanupService;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 3.5-A 云备份真实集成测试：真实 Keycloak 用户 A/B + 真实 PostgreSQL + 随机密文分块。
 *
 * <p>仅在 {@code FA_CLOUD_IT=1} 时运行。覆盖：运营授权前 403 entitlement_required、
 * 3 分块上传/幂等/提交/历史/详情/流式下载字节一致/删除/配额；A 两个工作区之间 404；
 * B 访问 A 403；撤销设备后 403 device_not_active。</p>
 */
@Tag("integration")
@EnabledIfEnvironmentVariable(named = "FA_CLOUD_IT", matches = "1")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "fa.backup.cleanup-enabled=false")
class CloudBackupApiIntegrationTest {

    private static final Logger log = LoggerFactory.getLogger(CloudBackupApiIntegrationTest.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5)).build();
    private static final int CHUNK_SIZE = 65_536;
    private static final int LAST_CHUNK_BYTES = 1000;

    private static String issuer;
    private static String clientId;
    private static Login loginA;
    private static Login loginB;

    @LocalServerPort
    private int port;

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private BackupCleanupService backupCleanupService;

    @BeforeAll
    static void acquireRealTokens() {
        issuer = env("FA_OIDC_ISSUER_URI", "http://127.0.0.1:8180/realms/fitnessanalyzer");
        clientId = env("FA_TEST_CLIENT_ID", "fitnessanalyzer-desktop");
        loginA = login(env("FA_TEST_USER_A", "fa.test.a@fitnessanalyzer.example"),
                env("FA_TEST_PASSWORD_A", "FaTestA!2345"));
        loginB = login(env("FA_TEST_USER_B", "fa.test.b@fitnessanalyzer.example"),
                env("FA_TEST_PASSWORD_B", "FaTestB!2345"));
        log.info("Cloud backup IT acquired real Keycloak logins: A sid={}, B sid={}",
                loginA.sid(), loginB.sid());
    }

    @Test
    void cloudBackupEndToEndWithRealKeycloak() throws Exception {
        JsonNode meA = json(HttpMethod.GET, "/v1/accounts/me", loginA.token(), null, null).getBody();
        UUID accountAId = UUID.fromString(meA.get("id").asText());

        UUID workspaceA = registerWorkspace(loginA, "it-backup-" + UUID.randomUUID());
        String deviceAKey = UUID.randomUUID().toString();
        JsonNode deviceA = registerDevice(loginA, workspaceA, deviceAKey, "IT Backup Desktop");
        UUID deviceAId = UUID.fromString(deviceA.get("deviceId").asText());

        JsonNode entitlements = json(HttpMethod.GET,
                "/v1/workspaces/" + workspaceA + "/entitlements", loginA.token(), deviceAKey, null)
                .getBody();
        assertThat(featureStatus(entitlements, "cloud_backup")).isEqualTo("NOT_CONNECTED");

        Chunks chunks = chunks(3);
        String clientBackupId = UUID.randomUUID().toString();
        String createBody = createUploadBody(clientBackupId, chunks);

        ResponseEntity<JsonNode> denied = json(HttpMethod.POST,
                "/v1/workspaces/" + workspaceA + "/backups/uploads", loginA.token(), deviceAKey,
                createBody);
        assertThat(denied.getStatusCode().value()).isEqualTo(403);
        assertThat(denied.getBody().get("code").asText()).isEqualTo("entitlement_required");

        // 模拟运营授权：仅本测试直接改库，不修改 Keycloak。
        jdbcTemplate.update("""
                UPDATE fa_entitlement SET status='ACTIVE', source='ADMIN', updated_at=now()
                WHERE workspace_id=? AND feature='cloud_backup'
                """, workspaceA);

        JsonNode quota = json(HttpMethod.GET, "/v1/workspaces/" + workspaceA + "/backup-quota",
                loginA.token(), deviceAKey, null).getBody();
        assertThat(quota.get("quotaBytes").asLong()).isPositive();
        assertThat(quota.get("usedBytes").asLong()).isZero();
        assertThat(quota.get("maxVersions").asInt()).isEqualTo(10);
        JsonNode policy = json(HttpMethod.GET,
                "/v1/workspaces/" + workspaceA + "/backups/policy", loginA.token(), deviceAKey,
                null).getBody();
        assertThat(policy.get("keepDays").asInt()).isEqualTo(90);

        ResponseEntity<JsonNode> created = json(HttpMethod.POST,
                "/v1/workspaces/" + workspaceA + "/backups/uploads", loginA.token(), deviceAKey,
                createBody);
        assertThat(created.getStatusCode().value()).isEqualTo(201);
        UUID uploadId = UUID.fromString(created.getBody().get("uploadId").asText());
        UUID backupId = UUID.fromString(created.getBody().get("backupId").asText());
        assertThat(created.getBody().get("expectedChunks").asInt()).isEqualTo(3);

        ResponseEntity<JsonNode> repeated = json(HttpMethod.POST,
                "/v1/workspaces/" + workspaceA + "/backups/uploads", loginA.token(), deviceAKey,
                createBody);
        assertThat(repeated.getStatusCode().value()).isEqualTo(200);
        assertThat(repeated.getBody().get("uploadId").asText()).isEqualTo(uploadId.toString());

        assertThat(putChunk(workspaceA, uploadId, 0, chunks, loginA.token(), deviceAKey).getStatusCode().value())
                .isEqualTo(200);
        ResponseEntity<JsonNode> chunk0Repeat = putChunk(workspaceA, uploadId, 0, chunks,
                loginA.token(), deviceAKey);
        assertThat(chunk0Repeat.getStatusCode().value()).isEqualTo(200);
        assertThat(chunk0Repeat.getBody().get("bytesReceived").asLong()).isEqualTo(CHUNK_SIZE);

        byte[] wrongBytes = chunks.bytes().get(1);
        ResponseEntity<JsonNode> mismatch = rawJson(HttpMethod.PUT,
                "/v1/workspaces/" + workspaceA + "/backups/uploads/" + uploadId + "/chunks/1",
                loginA.token(), deviceAKey, wrongBytes, "0".repeat(64));
        assertThat(mismatch.getStatusCode().value()).isEqualTo(409);
        assertThat(mismatch.getBody().get("code").asText()).isEqualTo("checksum_mismatch");

        assertThat(putChunk(workspaceA, uploadId, 1, chunks, loginA.token(), deviceAKey).getStatusCode().value())
                .isEqualTo(200);
        assertThat(putChunk(workspaceA, uploadId, 2, chunks, loginA.token(), deviceAKey).getStatusCode().value())
                .isEqualTo(200);

        JsonNode progress = json(HttpMethod.GET,
                "/v1/workspaces/" + workspaceA + "/backups/uploads/" + uploadId,
                loginA.token(), deviceAKey, null).getBody();
        assertThat(progress.get("receivedChunks").toString()).isEqualTo("[0,1,2]");
        assertThat(progress.get("bytesReceived").asLong()).isEqualTo(chunks.ciphertextBytes());

        com.fasterxml.jackson.databind.node.ObjectNode commitBody = MAPPER.createObjectNode();
        commitBody.set("chunkHashes", MAPPER.valueToTree(chunks.hashes()));
        commitBody.put("contentSha256", chunks.contentSha256());
        ResponseEntity<JsonNode> wrongCommit = json(HttpMethod.POST,
                "/v1/workspaces/" + workspaceA + "/backups/uploads/" + uploadId + "/commit",
                loginA.token(), deviceAKey,
                "{\"chunkHashes\":" + MAPPER.writeValueAsString(chunks.hashes())
                        + ",\"contentSha256\":\"" + "f".repeat(64) + "\"}");
        assertThat(wrongCommit.getStatusCode().value()).isEqualTo(409);
        assertThat(wrongCommit.getBody().get("code").asText()).isEqualTo("checksum_mismatch");

        ResponseEntity<JsonNode> committed = json(HttpMethod.POST,
                "/v1/workspaces/" + workspaceA + "/backups/uploads/" + uploadId + "/commit",
                loginA.token(), deviceAKey, MAPPER.writeValueAsString(commitBody));
        assertThat(committed.getStatusCode().value()).isEqualTo(200);
        assertThat(committed.getBody().get("backup").get("state").asText()).isEqualTo("COMMITTED");
        assertThat(committed.getBody().get("backup").get("contentSha256").asText())
                .isEqualTo(chunks.contentSha256());
        assertThat(committed.getBody().get("quota").get("usedBytes").asLong())
                .isEqualTo(chunks.ciphertextBytes());
        assertThat(committed.getBody().get("quota").get("backupCount").asInt()).isEqualTo(1);

        JsonNode history = json(HttpMethod.GET,
                "/v1/workspaces/" + workspaceA + "/backups", loginA.token(), deviceAKey, null)
                .getBody();
        assertThat(history.get("items")).hasSize(1);
        assertThat(history.get("items").get(0).get("backupId").asText())
                .isEqualTo(backupId.toString());
        assertThat(history.get("nextCursor").isNull()).isTrue();

        JsonNode detail = json(HttpMethod.GET,
                "/v1/workspaces/" + workspaceA + "/backups/" + backupId, loginA.token(),
                deviceAKey, null).getBody();
        assertThat(detail.get("containerFormat").asText()).isEqualTo("FABK-1");
        assertThat(detail.get("cipherSuite").asText()).isEqualTo("AES-256-GCM-CHUNKED-1");
        assertThat(detail.get("scope").get("training").asBoolean()).isTrue();
        assertThat(detail.get("manifest").get("chunkCount").asInt()).isEqualTo(3);

        ResponseEntity<byte[]> chunk = raw(HttpMethod.GET,
                "/v1/workspaces/" + workspaceA + "/backups/" + backupId + "/chunks/0",
                loginA.token(), deviceAKey, null, null);
        assertThat(chunk.getStatusCode().value()).isEqualTo(200);
        assertThat(chunk.getBody()).isEqualTo(chunks.bytes().get(0));
        assertThat(chunk.getHeaders().getFirst("X-Chunk-SHA256")).isEqualTo(chunks.hashes().get(0));
        assertThat(chunk.getHeaders().getFirst("Content-Length"))
                .isEqualTo(String.valueOf(chunks.bytes().get(0).length));
        assertThat(chunk.getHeaders().getFirst("Cache-Control")).contains("no-store");

        ResponseEntity<byte[]> download = raw(HttpMethod.GET,
                "/v1/workspaces/" + workspaceA + "/backups/" + backupId + "/download",
                loginA.token(), deviceAKey, null, null);
        assertThat(download.getStatusCode().value()).isEqualTo(200);
        assertThat(download.getBody()).isEqualTo(chunks.concatenated());
        assertThat(download.getHeaders().getFirst("Content-Length"))
                .isEqualTo(String.valueOf(chunks.ciphertextBytes()));

        JsonNode audit = json(HttpMethod.GET, "/v1/accounts/me/audit?limit=100", loginA.token(),
                null, null).getBody();
        assertThat(audit.toString()).contains("backup.upload.create").contains("backup.commit")
                .contains("backup.download");

        // 同一账号的第二个工作区：资源不跨 workspace 泄漏（404）。
        // 一个 Keycloak 会话（sid）只绑定一个设备，新设备必须使用新的登录会话。
        Login loginA2 = login(env("FA_TEST_USER_A", "fa.test.a@fitnessanalyzer.example"),
                env("FA_TEST_PASSWORD_A", "FaTestA!2345"));
        UUID workspaceA2 = registerWorkspace(loginA, "it-backup-2-" + UUID.randomUUID());
        jdbcTemplate.update("""
                UPDATE fa_entitlement SET status='ACTIVE', source='ADMIN', updated_at=now()
                WHERE workspace_id=? AND feature='cloud_backup'
                """, workspaceA2);
        String deviceA2Key = UUID.randomUUID().toString();
        registerDevice(loginA2, workspaceA2, deviceA2Key, "IT Backup Second");
        ResponseEntity<JsonNode> crossWorkspace = json(HttpMethod.GET,
                "/v1/workspaces/" + workspaceA2 + "/backups/" + backupId, loginA2.token(),
                deviceA2Key, null);
        assertThat(crossWorkspace.getStatusCode().value()).isEqualTo(404);
        assertThat(crossWorkspace.getBody().get("code").asText()).isEqualTo("backup_not_found");

        // 用户 B 访问 A 的工作区/备份：设备会话不存在，403；无设备头也 403。
        UUID workspaceB = registerWorkspace(loginB, "it-backup-b-" + UUID.randomUUID());
        String deviceBKey = UUID.randomUUID().toString();
        registerDevice(loginB, workspaceB, deviceBKey, "IT B Device");
        ResponseEntity<JsonNode> quotaGate = json(HttpMethod.GET,
                "/v1/workspaces/" + workspaceB + "/backup-quota", loginB.token(), deviceBKey,
                null);
        assertThat(quotaGate.getStatusCode().value()).isEqualTo(403);
        assertThat(quotaGate.getBody().get("code").asText()).isEqualTo("entitlement_required");
        ResponseEntity<JsonNode> bOnA = json(HttpMethod.GET,
                "/v1/workspaces/" + workspaceA + "/backups", loginB.token(), deviceBKey, null);
        assertThat(bOnA.getStatusCode().value()).isEqualTo(403);
        assertThat(bOnA.getBody().get("code").asText()).isEqualTo("device_not_active");
        ResponseEntity<JsonNode> bOnAWithoutDevice = json(HttpMethod.GET,
                "/v1/workspaces/" + workspaceA + "/backups", loginB.token(), null, null);
        assertThat(bOnAWithoutDevice.getStatusCode().value()).isEqualTo(403);

        // 删除：立即从历史/下载不可见，异步任务完成后配额回退。
        assertThat(delete(HttpMethod.DELETE,
                "/v1/workspaces/" + workspaceA + "/backups/" + backupId, loginA.token(), deviceAKey)
                .getStatusCode().value()).isEqualTo(204);
        assertThat(delete(HttpMethod.DELETE,
                "/v1/workspaces/" + workspaceA + "/backups/" + backupId, loginA.token(), deviceAKey)
                .getStatusCode().value()).isEqualTo(204);
        JsonNode historyAfterDelete = json(HttpMethod.GET,
                "/v1/workspaces/" + workspaceA + "/backups", loginA.token(), deviceAKey, null)
                .getBody();
        assertThat(historyAfterDelete.get("items")).isEmpty();
        backupCleanupService.processDeletionTasks();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT state FROM fa_backup_manifest WHERE id=? AND workspace_id=?",
                String.class, backupId, workspaceA)).isEqualTo("DELETED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT used_bytes FROM fa_storage_quota WHERE workspace_id=?",
                Long.class, workspaceA)).isZero();

        // 撤销设备后旧设备密钥失效（撤销会终止该 Keycloak 会话）。
        assertThat(delete(HttpMethod.DELETE,
                "/v1/workspaces/" + workspaceA + "/devices/" + deviceAId, loginA.token(), null)
                .getStatusCode().value()).isEqualTo(204);
        ResponseEntity<JsonNode> afterRevoke = json(HttpMethod.GET,
                "/v1/workspaces/" + workspaceA + "/backups", loginA.token(), deviceAKey, null);
        assertThat(afterRevoke.getStatusCode().value()).isEqualTo(403);
        assertThat(afterRevoke.getBody().get("code").asText()).isEqualTo("device_not_active");

        log.info("Cloud backup IT complete: accountA={} workspaceA={} workspaceA2={} workspaceB={}",
                accountAId, workspaceA, workspaceA2, workspaceB);
    }

    // ------------------------------------------------------------------
    // HTTP helpers
    // ------------------------------------------------------------------

    private UUID registerWorkspace(Login login, String clientWorkspaceId) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("clientWorkspaceId", clientWorkspaceId);
        body.put("displayName", "Backup IT Workspace");
        body.put("schemaVersion", 1);
        ResponseEntity<JsonNode> response = json(HttpMethod.POST, "/v1/workspaces",
                login.token(), null, MAPPER.writeValueAsString(body));
        assertThat(response.getStatusCode().value()).as(response.getBody().toString())
                .isEqualTo(201);
        return UUID.fromString(response.getBody().get("id").asText());
    }

    private JsonNode registerDevice(Login login, UUID workspaceId, String deviceKey, String name)
            throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("deviceKey", deviceKey);
        body.put("name", name);
        body.put("platform", "WINDOWS");
        ResponseEntity<JsonNode> response = json(HttpMethod.POST,
                "/v1/workspaces/" + workspaceId + "/devices", login.token(), null,
                MAPPER.writeValueAsString(body));
        assertThat(response.getStatusCode().value()).as(response.getBody().toString())
                .isEqualTo(201);
        return response.getBody();
    }

    private ResponseEntity<JsonNode> putChunk(UUID workspaceId, UUID uploadId, int index,
            Chunks chunks, String token, String deviceKey) throws Exception {
        return rawJson(HttpMethod.PUT, "/v1/workspaces/" + workspaceId + "/backups/uploads/"
                + uploadId + "/chunks/" + index, token, deviceKey, chunks.bytes().get(index),
                chunks.hashes().get(index));
    }

    private ResponseEntity<JsonNode> rawJson(HttpMethod method, String path, String token,
            String deviceKey, byte[] body, String chunkSha) throws Exception {
        HttpHeaders headers = baseHeaders(token, deviceKey);
        headers.setContentType(MediaType.APPLICATION_OCTET_STREAM);
        headers.set("X-Chunk-SHA256", chunkSha);
        ResponseEntity<byte[]> response = rest.exchange(url(path), method,
                new HttpEntity<>(body, headers), byte[].class);
        JsonNode node = response.getBody() == null || response.getBody().length == 0
                ? MAPPER.createObjectNode() : MAPPER.readTree(response.getBody());
        return new ResponseEntity<>(node, response.getHeaders(), response.getStatusCode());
    }

    private ResponseEntity<JsonNode> json(HttpMethod method, String path, String token,
            String deviceKey, String body) throws Exception {
        HttpHeaders headers = baseHeaders(token, deviceKey);
        HttpEntity<String> entity;
        if (body == null) {
            entity = new HttpEntity<>(headers);
        } else {
            headers.setContentType(MediaType.APPLICATION_JSON);
            entity = new HttpEntity<>(body, headers);
        }
        ResponseEntity<String> response = rest.exchange(url(path), method, entity, String.class);
        JsonNode node = response.getBody() == null || response.getBody().isBlank()
                ? MAPPER.createObjectNode() : MAPPER.readTree(response.getBody());
        return new ResponseEntity<>(node, response.getHeaders(), response.getStatusCode());
    }

    private ResponseEntity<byte[]> raw(HttpMethod method, String path, String token,
            String deviceKey, byte[] body, String chunkSha) throws Exception {
        HttpHeaders headers = baseHeaders(token, deviceKey);
        headers.setAccept(List.of(MediaType.APPLICATION_OCTET_STREAM));
        HttpEntity<byte[]> entity = body == null ? new HttpEntity<>(headers)
                : new HttpEntity<>(body, headers);
        return rest.exchange(url(path), method, entity, byte[].class);
    }

    private ResponseEntity<JsonNode> delete(HttpMethod method, String path, String token,
            String deviceKey) throws Exception {
        return json(method, path, token, deviceKey, null);
    }

    private HttpHeaders baseHeaders(String token, String deviceKey) {
        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        if (token != null) {
            headers.setBearerAuth(token);
        }
        if (deviceKey != null) {
            headers.set("X-Device-Key", deviceKey);
        }
        return headers;
    }

    private String url(String path) {
        return "http://127.0.0.1:" + port + path;
    }

    private static String featureStatus(JsonNode entitlements, String feature) {
        for (JsonNode node : entitlements) {
            if (feature.equals(node.get("feature").asText())) {
                return node.get("status").asText();
            }
        }
        return null;
    }

    // ------------------------------------------------------------------
    // Data helpers
    // ------------------------------------------------------------------

    private static String createUploadBody(String clientBackupId, Chunks chunks) throws Exception {
        Map<String, Object> scope = Map.of("training", true);
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("containerFormat", "FABK-1");
        manifest.put("cipherSuite", "AES-256-GCM-CHUNKED-1");
        manifest.put("schemaVersion", 1);
        manifest.put("keyVersion", 1);
        manifest.put("chunkSize", CHUNK_SIZE);
        manifest.put("chunkCount", chunks.bytes().size());
        manifest.put("plaintextBytes", chunks.plaintextBytes());
        manifest.put("ciphertextBytes", chunks.ciphertextBytes());
        manifest.put("contentSha256", chunks.contentSha256());
        manifest.put("scope", scope);
        manifest.put("createdAt", "2026-12-07T00:00:00Z");
        manifest.put("deviceLabel", "IT Backup Desktop");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("clientBackupId", clientBackupId);
        body.put("manifest", manifest);
        return MAPPER.writeValueAsString(body);
    }

    /**
     * 传输分块：除最后一块外都是 chunkSize，最后一块允许更小；
     * ciphertextBytes 是整个 FABK-1 容器字节数，plaintextBytes 仅由客户端报告。
     */
    private static Chunks chunks(int count) {
        Random random = new Random();
        List<byte[]> chunks = new ArrayList<>();
        List<String> hashes = new ArrayList<>();
        ByteArrayOutputStream concatenated = new ByteArrayOutputStream();
        for (int index = 0; index < count; index++) {
            byte[] chunk = new byte[index == count - 1 ? LAST_CHUNK_BYTES : CHUNK_SIZE];
            random.nextBytes(chunk);
            chunks.add(chunk);
            hashes.add(sha256(chunk));
            concatenated.writeBytes(chunk);
        }
        long ciphertext = concatenated.size();
        long plaintext = Math.max(0L, ciphertext - 100L);
        return new Chunks(chunks, hashes, plaintext, ciphertext,
                sha256(concatenated.toByteArray()), concatenated.toByteArray());
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static Login login(String username, String password) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "password");
        form.put("client_id", clientId);
        form.put("username", username);
        form.put("password", password);
        form.put("scope", "openid profile email");
        try {
            StringBuilder body = new StringBuilder();
            form.forEach((key, value) -> {
                if (body.length() > 0) {
                    body.append('&');
                }
                body.append(URLEncoder.encode(key, StandardCharsets.UTF_8)).append('=')
                        .append(URLEncoder.encode(value, StandardCharsets.UTF_8));
            });
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create(issuer + "/protocol/openid-connect/token"))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(),
                            StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = HTTP.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                throw new IllegalStateException("token endpoint returned " + response.statusCode()
                        + " for " + username + ": " + response.body());
            }
            JsonNode node = MAPPER.readTree(response.body());
            return new Login(node.path("access_token").asText(), sidOf(node.path("access_token")
                    .asText()));
        } catch (Exception ex) {
            throw new IllegalStateException("unable to obtain a real Keycloak token", ex);
        }
    }

    private static String sidOf(String accessToken) {
        String payload = new String(java.util.Base64.getUrlDecoder()
                .decode(accessToken.split("\\.")[1]), StandardCharsets.UTF_8);
        try {
            return MAPPER.readTree(payload).path("sid").asText();
        } catch (Exception ex) {
            throw new IllegalStateException("unable to read sid from token", ex);
        }
    }

    private static String env(String name, String defaultValue) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? defaultValue : value;
    }

    private record Login(String token, String sid) {
    }

    private record Chunks(List<byte[]> bytes, List<String> hashes, long plaintextBytes,
            long ciphertextBytes, String contentSha256, byte[] concatenated) {
    }
}