package application.cloud.api;

import application.cloud.oidc.CloudAuthErrorCode;
import application.cloud.oidc.CloudAuthException;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import util.SimpleJson;

/**
 * FitnessAnalyzer Cloud API 客户端。
 *
 * <p>契约（3.4-B MVP）：base URL 默认 {@code http://127.0.0.1:8081}，业务路径统一 {@code /v1}；
 * 认证使用 Bearer access token（aud 必须包含 fitnessanalyzer-cloud-api）。</p>
 *
 * <p>401 时最多强制刷新一次并重试；403/409/5xx/网络错误都映射为 {@link CloudApiResult}，
 * 不向本地业务主流程抛异常。令牌来自 {@link AccessTokenSource}（生产为 CloudSessionManager）。</p>
 *
 * <p><strong>设备会话（3.4-C）：</strong>工作区范围端点要求 {@code X-Device-Key} 头，
 * 值为客户端生成的稳定设备 UUID；服务端按 JWT 账号 + workspace + deviceKey 查找
 * ACTIVE 的云设备会话，否则返回 403 {@code device_not_active}。通过
 * {@link #withDeviceKey(String)}（固定值）或 {@link #withDeviceKeySource(DeviceKeySource)}
 * （回调，例如从本地凭据/工作区绑定读取）注入；未配置时请求按旧线上格式发送，
 * 服务端会明确拒绝（403/400），不会伪装成功。设备登记必须把同一个
 * deviceKey 放进请求体（见 {@code registerDevice}）。</p>
 *
 * <p>不要混淆三类凭据：LAN {@code api.ApiDeviceTokenStore} 是桌面端
 * {@code /api/*} HTTP 服务的配对令牌（本地 devices.json 只存 SHA-256 指纹）；
 * 云设备会话是云端的 device + Keycloak sid 绑定（服务端 fa_device/fa_device_session，
 * 撤销会终止 IdP 会话）；OIDC access/refresh token 只由 {@code CloudSessionManager}
 * 持有并经 {@link AccessTokenSource} 提供，绝不等同于设备键。</p>
 */
public final class CloudApiClient {

    public static final String CLIENT_VERSION = util.AppInfo.VERSION;

    /** access token 来源；生产实现为 CloudSessionManager。 */
    public interface AccessTokenSource {
        Lease acquire(boolean forceRefresh) throws CloudAuthException;
    }

    /**
     * 稳定设备键来源（每次工作区请求时解析；返回 null/空表示未配置）。
     * 实现应返回客户端生成并持久化的 UUID，不要返回 access token、账号 id 或随机值。
     */
    @FunctionalInterface
    public interface DeviceKeySource {
        String resolve();
    }

    /** access token 租约（内存态，不落盘）。 */
    public record Lease(String accountKey, String accessToken, long expiresAtEpochSeconds) {

        public Lease {
            Objects.requireNonNull(accessToken, "accessToken");
        }

        @Override
        public String toString() {
            return "Lease{account=***, access=***, expiresAt=" + expiresAtEpochSeconds + "}";
        }
    }

    /** 云端不可用时的通知（不包含令牌；默认忽略）。 */
    @FunctionalInterface
    public interface UnavailableListener {
        void onUnavailable(CloudApiErrorCode code);
    }

    private static final UnavailableListener IGNORE = code -> { };

    private final URI apiRoot;
    private final AccessTokenSource tokenSource;
    private final HttpClient httpClient;
    private final Duration timeout;
    private final String clientVersion;
    private final UnavailableListener unavailableListener;
    private final DeviceKeySource deviceKeySource;

    public CloudApiClient(URI baseUri, AccessTokenSource tokenSource) {
        this(baseUri, tokenSource, HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build(), Duration.ofSeconds(10), CLIENT_VERSION, IGNORE, null);
    }

    public CloudApiClient(URI baseUri, AccessTokenSource tokenSource, HttpClient httpClient,
                          Duration timeout, String clientVersion, UnavailableListener unavailableListener) {
        this(baseUri, tokenSource, httpClient, timeout, clientVersion, unavailableListener, null);
    }

    private CloudApiClient(URI baseUri, AccessTokenSource tokenSource, HttpClient httpClient,
                          Duration timeout, String clientVersion, UnavailableListener unavailableListener,
                          DeviceKeySource deviceKeySource) {
        Objects.requireNonNull(baseUri, "baseUri");
        this.tokenSource = Objects.requireNonNull(tokenSource, "tokenSource");
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
        this.timeout = Objects.requireNonNull(timeout, "timeout");
        this.clientVersion = clientVersion == null || clientVersion.isBlank() ? CLIENT_VERSION : clientVersion;
        this.unavailableListener = unavailableListener == null ? IGNORE : unavailableListener;
        this.deviceKeySource = deviceKeySource;
        requireSecureBase(baseUri);
        this.apiRoot = normalizeBase(baseUri);
    }

    /**
     * 返回注入了固定稳定设备键的新客户端（不可变风格）。设备键只作为
     * {@code X-Device-Key} 头发送，不是凭据，也不落盘到本类。
     */
    public CloudApiClient withDeviceKey(String deviceKey) {
        String normalized = deviceKey == null ? null : deviceKey.trim();
        if (normalized == null || normalized.isEmpty()) {
            return new CloudApiClient(apiRoot, tokenSource, httpClient, timeout, clientVersion,
                    unavailableListener, null);
        }
        return new CloudApiClient(apiRoot, tokenSource, httpClient, timeout, clientVersion,
                unavailableListener, () -> normalized);
    }

    /** 回调版：每次工作区请求解析设备键（例：从工作区凭据存储读取）。 */
    public CloudApiClient withDeviceKeySource(DeviceKeySource source) {
        return new CloudApiClient(apiRoot, tokenSource, httpClient, timeout, clientVersion,
                unavailableListener, source);
    }

    /** 当前解析到的设备键；未配置或解析失败时返回 null（请求按旧格式发送）。 */
    public String deviceKey() {
        if (deviceKeySource == null) {
            return null;
        }
        try {
            String value = deviceKeySource.resolve();
            return value == null || value.isBlank() ? null : value.trim();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    /** 默认本地开发地址，便于 UI/集成测试使用。 */
    public static CloudApiClient local(AccessTokenSource tokenSource) {
        return new CloudApiClient(URI.create("http://127.0.0.1:8081"), tokenSource);
    }

    // -------------------------------------------------------------- sync (3.5-B)

    /** 一条待 push 的同步记录（payload 由客户端加密，服务端不解析）。 */
    public record SyncPushRecord(String entityType, String entityId, int revision,
                                 boolean deleted, String clientCreatedAt, String payload) {
        public SyncPushRecord {
            if (entityType == null || entityType.isBlank() || entityId == null
                    || entityId.isBlank()) {
                throw new IllegalArgumentException("同步记录身份字段不能为空");
            }
            if (revision < 1 || revision > 1_000_000) {
                throw new IllegalArgumentException("同步记录 revision 越界");
            }
            if (payload == null || payload.isBlank()) {
                throw new IllegalArgumentException("同步记录 payload 不能为空");
            }
        }

        Map<String, Object> toJsonMap() {
            Map<String, Object> map = new java.util.LinkedHashMap<>();
            map.put("entityType", entityType);
            map.put("entityId", entityId);
            map.put("revision", revision);
            map.put("deleted", deleted);
            map.put("clientCreatedAt", clientCreatedAt == null ? "" : clientCreatedAt);
            map.put("payload", payload);
            return map;
        }
    }

    /** POST /sync/push 请求体。 */
    public record SyncPushRequest(String receiptId, String deviceId, List<SyncPushRecord> records) {
        public SyncPushRequest {
            if (receiptId == null || receiptId.isBlank()) {
                throw new IllegalArgumentException("receiptId 不能为空");
            }
            if (deviceId == null || deviceId.isBlank()) {
                throw new IllegalArgumentException("deviceId 不能为空");
            }
            records = records == null ? List.of() : List.copyOf(records);
            if (records.isEmpty() || records.size() > 100) {
                throw new IllegalArgumentException("单批同步记录必须为 1..100 条");
            }
        }

        String toJson() {
            List<Object> items = new ArrayList<>();
            for (SyncPushRecord record : records) {
                items.add(record.toJsonMap());
            }
            Map<String, Object> root = new java.util.LinkedHashMap<>();
            root.put("receiptId", receiptId);
            root.put("deviceId", deviceId);
            root.put("records", items);
            return JsonText.object(root);
        }
    }

    /** 单条 push 结果；outcome ∈ STORED/DUPLICATE/CONFLICT。 */
    public record SyncPushRecordResult(int index, String entityType, String entityId, int revision,
                                       long serverSeq, String outcome, String sha256) {
    }

    /** POST /sync/push 响应。 */
    public record SyncPushResponse(String receiptId, int accepted, int duplicates, int conflicts,
                                   long serverMaxSeq, List<SyncPushRecordResult> records) {
        public SyncPushResponse {
            records = records == null ? List.of() : List.copyOf(records);
        }
    }

    /** GET /sync/changes 的一条记录。 */
    public record SyncChange(long serverSeq, String entityType, String entityId, int revision,
                             boolean deleted, String originDeviceId, String clientCreatedAt,
                             String payload, String sha256, String storedAt) {
    }

    /** GET /sync/changes 响应。 */
    public record SyncChangesPage(List<SyncChange> records, long nextSeq, boolean hasMore,
                                  long serverMaxSeq) {
        public SyncChangesPage {
            records = records == null ? List.of() : List.copyOf(records);
        }
    }

    /** POST /sync/ack 响应。 */
    public record SyncAckResponse(long acknowledgedCursor, String lastSyncAt) {
    }

    /** GET /sync/state 响应。 */
    public record SyncRemoteState(String deviceId, long lastAckSeq, String lastSyncAt,
                                  long serverMaxSeq) {
    }

    /** 上传一批密文记录；服务端按 (workspace,type,entity,revision,sha256) 幂等去重。 */
    public CloudApiResult<SyncPushResponse> syncPush(String workspaceId, SyncPushRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("同步请求不能为空");
        }
        return executeDeviceScoped("POST", "/workspaces/" + pathSegment(workspaceId)
                + "/sync/push", request.toJson(), true, this::parseSyncPush);
    }

    /** 按 serverSeq 升序拉取变更（afterSeq 不含）。 */
    public CloudApiResult<SyncChangesPage> syncChanges(String workspaceId, long afterSeq,
                                                       int limit) {
        if (afterSeq < 0) {
            throw new IllegalArgumentException("afterSeq 不能为负");
        }
        int pageSize = Math.max(1, Math.min(500, limit));
        String path = "/workspaces/" + pathSegment(workspaceId) + "/sync/changes?afterSeq="
                + afterSeq + "&limit=" + pageSize;
        return executeDeviceScoped("GET", path, null, true, this::parseSyncChanges);
    }

    /** 应用成功后显式确认游标（单调）。 */
    public CloudApiResult<SyncAckResponse> syncAck(String workspaceId, long cursor) {
        if (cursor < 0) {
            throw new IllegalArgumentException("cursor 不能为负");
        }
        return executeDeviceScoped("POST", "/workspaces/" + pathSegment(workspaceId)
                + "/sync/ack", JsonText.object(Map.of("cursor", cursor)), true,
                response -> {
                    Map<String, Object> json = JsonValues.parseObject(response);
                    return new SyncAckResponse(JsonValues.number(json, cursor,
                            "acknowledgedCursor", "acknowledged_cursor"),
                            JsonValues.text(json, "lastSyncAt", "last_sync_at"));
                });
    }

    /** 读取本设备服务端同步状态。 */
    public CloudApiResult<SyncRemoteState> syncState(String workspaceId) {
        return executeDeviceScoped("GET", "/workspaces/" + pathSegment(workspaceId) + "/sync/state",
                null, true, response -> {
                    Map<String, Object> json = JsonValues.parseObject(response);
                    return new SyncRemoteState(JsonValues.text(json, "deviceId", "device_id"),
                            JsonValues.number(json, 0L, "lastAckSeq", "last_ack_seq"),
                            JsonValues.text(json, "lastSyncAt", "last_sync_at"),
                            JsonValues.number(json, 0L, "serverMaxSeq", "server_max_seq"));
                });
    }

    private SyncPushResponse parseSyncPush(String response) {
        Map<String, Object> json = JsonValues.parseObject(response);
        List<SyncPushRecordResult> records = new ArrayList<>();
        Object rawRecords = json.get("records");
        if (rawRecords instanceof List<?> list) {
            for (Map<String, Object> item : JsonValues.objects(list)) {
                records.add(new SyncPushRecordResult(
                        (int) JsonValues.number(item, 0L, "index"),
                        JsonValues.text(item, "entityType", "entity_type"),
                        JsonValues.text(item, "entityId", "entity_id"),
                        (int) JsonValues.number(item, 0L, "revision"),
                        JsonValues.number(item, 0L, "serverSeq", "server_seq"),
                        JsonValues.text(item, "outcome"),
                        JsonValues.text(item, "sha256")));
            }
        }
        return new SyncPushResponse(JsonValues.text(json, "receiptId", "receipt_id"),
                (int) JsonValues.number(json, 0L, "accepted"),
                (int) JsonValues.number(json, 0L, "duplicates"),
                (int) JsonValues.number(json, 0L, "conflicts"),
                JsonValues.number(json, 0L, "serverMaxSeq", "server_max_seq"),
                records);
    }

    private SyncChangesPage parseSyncChanges(String response) {
        Map<String, Object> json = JsonValues.parseObject(response);
        List<SyncChange> records = new ArrayList<>();
        Object rawRecords = json.get("records");
        if (rawRecords instanceof List<?> list) {
            for (Map<String, Object> item : JsonValues.objects(list)) {
                records.add(new SyncChange(
                        JsonValues.number(item, 0L, "serverSeq", "server_seq"),
                        JsonValues.text(item, "entityType", "entity_type"),
                        JsonValues.text(item, "entityId", "entity_id"),
                        (int) JsonValues.number(item, 0L, "revision"),
                        booleanValue(item, "deleted"),
                        JsonValues.text(item, "originDeviceId", "origin_device_id"),
                        JsonValues.text(item, "clientCreatedAt", "client_created_at"),
                        JsonValues.text(item, "payload"),
                        JsonValues.text(item, "sha256"),
                        JsonValues.text(item, "storedAt", "stored_at")));
            }
        }
        Object hasMore = json.get("hasMore");
        boolean more = hasMore instanceof Boolean flag && flag;
        long nextSeq = JsonValues.number(json, Long.MAX_VALUE, "nextSeq", "next_seq");
        long maxSeq = JsonValues.number(json, 0L, "serverMaxSeq", "server_max_seq");
        return new SyncChangesPage(records, nextSeq, more, maxSeq);
    }

    private static boolean booleanValue(Map<String, Object> map, String key) {
        Object value = map.get(key);
        if (value instanceof Boolean flag) {
            return flag;
        }
        return value instanceof String text && "true".equalsIgnoreCase(text.trim());
    }

    // ---------------------------------------------------------------- accounts

    public CloudApiResult<CloudAccount> account() {
        return execute("GET", "/accounts/me", null, true,
                body -> CloudAccount.from(JsonValues.parseObject(body)));
    }

    public CloudApiResult<String> exportAccountMetadata() {
        return execute("GET","/accounts/me/export",null,true,body -> body);
    }
    public CloudApiResult<String> deleteCloudAccount() {
        return execute("POST","/accounts/me/deletion",JsonText.object(Map.of("confirmation","DELETE")),true,body -> body);
    }
    public CloudApiResult<String> logoutAllSessions() {
        return execute("POST","/accounts/me/sessions/logout-all","{}",true,body -> body);
    }
    public CloudApiResult<String> logoutCurrentSession() {
        return execute("POST","/accounts/me/sessions/current","{}",true,body -> body);
    }

    /** PATCH /v1/accounts/me，只发送 displayName（服务端白名单字段）。 */
    public CloudApiResult<CloudAccount> updateDisplayName(String displayName) {
        String body = JsonText.object(Map.of("displayName", displayName == null ? "" : displayName));
        return execute("PATCH", "/accounts/me", body, true,
                response -> CloudAccount.from(JsonValues.parseObject(response)));
    }

    // -------------------------------------------------------------- workspaces

    public CloudApiResult<List<CloudWorkspace>> listWorkspaces() {
        return execute("GET", "/workspaces", null, true, this::parseWorkspaces);
    }

    /**
     * 注册/绑定云工作区（幂等键为客户端本地工作区 ID）。
     *
     * @param clientWorkspaceId 本地 ws-... 标识
     * @param displayName       展示名
     * @param schemaVersion     本地业务 schema 版本
     */
    public CloudApiResult<CloudWorkspace> registerWorkspace(String clientWorkspaceId, String displayName,
                                                            long schemaVersion) {
        String body = JsonText.object(Map.of(
                "clientWorkspaceId", clientWorkspaceId,
                "displayName", displayName == null ? "" : displayName,
                "schemaVersion", schemaVersion));
        return execute("POST", "/workspaces", body, true,
                response -> CloudWorkspace.from(JsonValues.parseObject(response)));
    }

    public CloudApiResult<CloudWorkspace> getWorkspace(String workspaceId) {
        return executeDeviceScoped("GET", "/workspaces/" + pathSegment(workspaceId), null, true,
                body -> CloudWorkspace.from(JsonValues.parseObject(body)));
    }

    /** 解绑/软删云端工作区绑定（不删除本地数据）。 */
    public CloudApiResult<Void> unbindWorkspace(String workspaceId) {
        return executeDeviceScoped("DELETE", "/workspaces/" + pathSegment(workspaceId) + "/binding",
                null, true, null);
    }

    // ----------------------------------------------------------------- devices

    public CloudApiResult<List<CloudDevice>> listDevices(String workspaceId) {
        return executeDeviceScoped("GET", "/workspaces/" + pathSegment(workspaceId) + "/devices",
                null, true, this::parseDevices);
    }

    /**
     * 登记本机设备（旧签名）：使用当前客户端配置的稳定 deviceKey。
     * 未配置设备键时请求体不含 deviceKey，服务端会返回 400（明确要求，不静默降级）。
     */
    public CloudApiResult<CloudDevice> registerDevice(String workspaceId, String name, String platform) {
        return registerDevice(workspaceId, deviceKey(), name, platform);
    }

    /**
     * 登记设备并显式指定稳定 deviceKey。deviceKey 必须与后续
     * {@code X-Device-Key} 头一致；服务端从 JWT 取 sid/subject，响应含
     * deviceId/deviceKey/sessionId/state。
     */
    public CloudApiResult<CloudDevice> registerDevice(String workspaceId, String deviceKey,
                                                      String name, String platform) {
        Map<String, Object> fields = new java.util.LinkedHashMap<>();
        fields.put("name", name == null ? "" : name);
        fields.put("platform", platform == null ? "WINDOWS" : platform);
        if (deviceKey != null && !deviceKey.isBlank()) {
            fields.put("deviceKey", deviceKey.trim());
        }
        // Registration is the bootstrap endpoint: the server does not require the
        // header here, the key travels in the body and becomes the device identity.
        // Include the stable key both in the body and as the device header. Registration
        // is exempt from header *enforcement* on the server, but sending it keeps the
        // wire shape uniform and lets tests/observers verify the stable identity.
        return executeDeviceScoped("POST", "/workspaces/" + pathSegment(workspaceId) + "/devices",
                JsonText.object(fields), true,
                response -> CloudDevice.from(JsonValues.parseObject(response)));
    }

    public CloudApiResult<Void> revokeDevice(String workspaceId, String deviceId) {
        return executeDeviceScoped("DELETE", "/workspaces/" + pathSegment(workspaceId) + "/devices/"
                + pathSegment(deviceId), null, true, null);
    }

    // ------------------------------------------------------------ entitlements

    public CloudApiResult<List<CloudEntitlement>> listEntitlements(String workspaceId) {
        return executeDeviceScoped("GET", "/workspaces/" + pathSegment(workspaceId) + "/entitlements",
                null, true, this::parseEntitlements);
    }

    // ------------------------------------------------------------------- audit

    public CloudApiResult<List<CloudAuditEvent>> auditEvents(int limit, int offset) {
        String query = "?limit=" + Math.max(1, limit) + "&offset=" + Math.max(0, offset);
        return execute("GET", "/accounts/me/audit" + query, null, true, this::parseAuditEvents);
    }

    // ------------------------------------------------------------- cloud backup

    /** 创建/恢复上传会话（服务端以 clientBackupId 幂等）。 */
    public CloudApiResult<CloudBackupUpload> createBackupUpload(String workspaceId,
                                                                CloudBackupCreateRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("创建上传会话请求不能为空");
        }
        return executeDeviceScoped("POST", "/workspaces/" + pathSegment(workspaceId) + "/backups/uploads",
                request.toJson(), true, this::parseBackupUpload);
    }

    /** 上传一个密文分块（幂等；同 index 同 sha 返回 200）。 */
    public CloudApiResult<CloudBackupUpload> uploadBackupChunk(String workspaceId, String uploadId,
                                                               int chunkIndex, byte[] ciphertext,
                                                               String sha256) {
        if (ciphertext == null || sha256 == null || !sha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("分块或哈希非法");
        }
        String path = "/workspaces/" + pathSegment(workspaceId) + "/backups/uploads/"
                + pathSegment(uploadId) + "/chunks/" + chunkIndex;
        return executeBinary("PUT", path, ciphertext, "application/octet-stream",
                Map.of("X-Chunk-SHA256", sha256),
                bytes -> parseBackupUpload(new String(bytes, StandardCharsets.UTF_8)));
    }

    public CloudApiResult<CloudBackupUpload> getBackupUpload(String workspaceId, String uploadId) {
        return executeDeviceScoped("GET", "/workspaces/" + pathSegment(workspaceId)
                + "/backups/uploads/" + pathSegment(uploadId), null, true,
                this::parseBackupUpload);
    }

    public CloudApiResult<CloudBackupCommitResult> commitBackupUpload(String workspaceId,
                                                                      String uploadId,
                                                                      List<String> chunkHashes,
                                                                      String contentSha256) {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("chunkHashes", chunkHashes == null ? List.of() : chunkHashes);
        body.put("contentSha256", contentSha256);
        return executeDeviceScoped("POST", "/workspaces/" + pathSegment(workspaceId)
                + "/backups/uploads/" + pathSegment(uploadId) + "/commit",
                JsonText.object(body), true,
                response -> CloudBackupCommitResult.from(JsonValues.parseObject(response)));
    }

    public CloudApiResult<Void> cancelBackupUpload(String workspaceId, String uploadId) {
        return executeDeviceScoped("DELETE", "/workspaces/" + pathSegment(workspaceId)
                + "/backups/uploads/" + pathSegment(uploadId), null, true, null);
    }

    public CloudApiResult<CloudBackupPage> listBackups(String workspaceId, int limit, String cursor) {
        StringBuilder path = new StringBuilder("/workspaces/").append(pathSegment(workspaceId))
                .append("/backups?limit=").append(Math.max(1, Math.min(100, limit)));
        if (cursor != null && !cursor.isBlank()) {
            path.append("&cursor=").append(URLEncoder.encode(cursor, StandardCharsets.UTF_8));
        }
        return executeDeviceScoped("GET", path.toString(), null, true, response -> {
            Map<String, Object> json = JsonValues.parseObject(response);
            List<CloudBackupSummary> items = new ArrayList<>();
            Object raw = json.get("items");
            if (raw instanceof List<?> list) {
                for (Object item : list) {
                    items.add(CloudBackupSummary.from(JsonValues.rawMap(item)));
                }
            }
            String next = JsonValues.text(json, "nextCursor");
            return new CloudBackupPage(items, next);
        });
    }

    public CloudApiResult<CloudBackupDetail> getBackup(String workspaceId, String backupId) {
        return executeDeviceScoped("GET", "/workspaces/" + pathSegment(workspaceId)
                + "/backups/" + pathSegment(backupId), null, true,
                response -> CloudBackupDetail.from(JsonValues.parseObject(response)));
    }

    /** 下载一个密文分块并做客户端哈希校验。 */
    public CloudApiResult<byte[]> downloadBackupChunk(String workspaceId, String backupId,
                                                      int chunkIndex, String expectedSha256) {
        String path = "/workspaces/" + pathSegment(workspaceId) + "/backups/"
                + pathSegment(backupId) + "/chunks/" + chunkIndex;
        CloudApiResult<byte[]> result = executeBinary("GET", path, null, null, Map.of(), bytes -> bytes);
        if (result.isSuccess() && expectedSha256 != null) {
            String actual = sha256Hex(result.value());
            if (!actual.equalsIgnoreCase(expectedSha256)) {
                return CloudApiResult.failure(new CloudApiError(CloudApiErrorCode.INVALID_RESPONSE,
                        200, "checksum_mismatch", "下载分块哈希不一致", null));
            }
        }
        return result;
    }

    /** 下载完整容器到文件（流式，不把整个备份读进内存）。返回字节数。 */
    public CloudApiResult<Long> downloadBackupToFile(String workspaceId, String backupId,
                                                     Path target) {
        String path = "/workspaces/" + pathSegment(workspaceId) + "/backups/"
                + pathSegment(backupId) + "/download";
        return executeStreamingDownload(path, target);
    }

    public CloudApiResult<Void> deleteBackup(String workspaceId, String backupId) {
        return executeDeviceScoped("DELETE", "/workspaces/" + pathSegment(workspaceId)
                + "/backups/" + pathSegment(backupId), null, true, null);
    }

    public CloudApiResult<List<CloudKeyEnvelope>> listKeyEnvelopes(String workspaceId) {
        return executeDeviceScoped("GET", "/workspaces/" + pathSegment(workspaceId)
                + "/backup-keys", null, true, response -> {
            List<CloudKeyEnvelope> envelopes = new ArrayList<>();
            for (Map<String, Object> item : JsonValues.parseObjectList(response)) {
                envelopes.add(CloudKeyEnvelope.from(item));
            }
            return envelopes;
        });
    }

    public CloudApiResult<CloudKeyEnvelope> createKeyEnvelope(String workspaceId,
                                                              CloudKeyEnvelope envelope) {
        if (envelope == null) {
            throw new IllegalArgumentException("信封不能为空");
        }
        return executeDeviceScoped("POST", "/workspaces/" + pathSegment(workspaceId)
                + "/backup-keys", JsonText.object(envelope.createRequestJson()), true,
                response -> CloudKeyEnvelope.from(JsonValues.parseObject(response)));
    }

    public CloudApiResult<Void> deleteKeyEnvelope(String workspaceId, String envelopeId,
                                                  boolean force) {
        return executeDeviceScoped("DELETE", "/workspaces/" + pathSegment(workspaceId)
                + "/backup-keys/" + pathSegment(envelopeId) + "?force=" + force,
                null, true, null);
    }

    public CloudApiResult<CloudBackupQuota> getBackupQuota(String workspaceId) {
        return executeDeviceScoped("GET", "/workspaces/" + pathSegment(workspaceId)
                + "/backup-quota", null, true,
                response -> CloudBackupQuota.from(JsonValues.parseObject(response)));
    }

    public CloudApiResult<CloudBackupPolicy> getBackupPolicy(String workspaceId) {
        return executeDeviceScoped("GET", "/workspaces/" + pathSegment(workspaceId)
                + "/backups/policy", null, true,
                response -> CloudBackupPolicy.from(JsonValues.parseObject(response)));
    }

    public CloudApiResult<CloudBackupPolicy> updateBackupPolicy(String workspaceId,
                                                                CloudBackupPolicy policy) {
        if (policy == null) {
            throw new IllegalArgumentException("保留策略不能为空");
        }
        return executeDeviceScoped("PUT", "/workspaces/" + pathSegment(workspaceId)
                + "/backups/policy", JsonText.object(policy.toJson()), true,
                response -> CloudBackupPolicy.from(JsonValues.parseObject(response)));
    }

    private CloudBackupUpload parseBackupUpload(String response) {
        return CloudBackupUpload.from(JsonValues.parseObject(response));
    }

    private <T> CloudApiResult<T> executeBinary(String method, String path, byte[] body,
                                                String contentType, Map<String, String> extraHeaders,
                                                Function<byte[], T> parser) {
        Lease lease;
        try {
            lease = tokenSource.acquire(false);
        } catch (CloudAuthException e) {
            return CloudApiResult.failure(mapAuthFailure(e));
        }
        boolean retried = false;
        while (true) {
            HttpResponse<byte[]> response;
            try {
                response = sendBinary(method, path, body, contentType, extraHeaders, lease);
            } catch (IOException e) {
                CloudApiError error = new CloudApiError(CloudApiErrorCode.NETWORK_ERROR, 0,
                        "network_error", "无法连接 Cloud API", null);
                notifyUnavailable(error.code());
                return CloudApiResult.failure(error);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                CloudApiError error = new CloudApiError(CloudApiErrorCode.NETWORK_ERROR, 0,
                        "interrupted", "Cloud API 请求被中断", null);
                notifyUnavailable(error.code());
                return CloudApiResult.failure(error);
            }
            int status = response.statusCode();
            if (status == 401 && !retried) {
                retried = true;
                try {
                    lease = tokenSource.acquire(true);
                } catch (CloudAuthException e) {
                    return CloudApiResult.failure(mapAuthFailure(e));
                }
                continue;
            }
            if (status >= 200 && status < 300) {
                byte[] bytes = response.body();
                if (parser == null || bytes == null || bytes.length == 0) {
                    return CloudApiResult.success(null, status);
                }
                try {
                    return CloudApiResult.success(parser.apply(bytes), status);
                } catch (RuntimeException e) {
                    return CloudApiResult.failure(new CloudApiError(
                            CloudApiErrorCode.INVALID_RESPONSE, status, "invalid_response",
                            "Cloud API 响应无法解析", null));
                }
            }
            return CloudApiResult.failure(binaryError(response));
        }
    }

    private HttpResponse<byte[]> sendBinary(String method, String path, byte[] body,
                                            String contentType, Map<String, String> extraHeaders,
                                            Lease lease) throws IOException, InterruptedException {
        URI uri = URI.create(apiRoot.toString() + path);
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                .timeout(timeout)
                .header("Accept", "application/json")
                .header("X-Client-Version", clientVersion);
        if (lease != null) {
            builder.header("Authorization", "Bearer " + lease.accessToken());
        }
        String device = deviceKey();
        if (device != null && !device.isBlank()) {
            builder.header("X-Device-Key", device);
        }
        if (contentType != null) {
            builder.header("Content-Type", contentType);
        }
        if (extraHeaders != null) {
            extraHeaders.forEach(builder::header);
        }
        if ("GET".equals(method)) {
            builder.GET();
        } else if ("DELETE".equals(method)) {
            builder.DELETE();
        } else {
            builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofByteArray(body));
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    private CloudApiError binaryError(HttpResponse<byte[]> response) {
        String body = response.body() == null ? "" : new String(response.body(),
                StandardCharsets.UTF_8);
        Map<String, Object> problem = tryParseObject(body);
        String code = JsonValues.text(problem, "code");
        String message = JsonValues.text(problem, "message", "detail", "title");
        CloudApiErrorCode errorCode = mapStatus(response.statusCode());
        notifyUnavailable(errorCode);
        return new CloudApiError(errorCode, response.statusCode(), code,
                message == null ? "" : message, requestId(response, problem));
    }

    private CloudApiResult<Long> executeStreamingDownload(String path, Path target) {
        Lease lease;
        try {
            lease = tokenSource.acquire(false);
        } catch (CloudAuthException e) {
            return CloudApiResult.failure(mapAuthFailure(e));
        }
        boolean retried = false;
        while (true) {
            HttpResponse<InputStream> response;
            try {
                response = sendStreaming(path, lease);
            } catch (IOException e) {
                CloudApiError error = new CloudApiError(CloudApiErrorCode.NETWORK_ERROR, 0,
                        "network_error", "无法连接 Cloud API", null);
                notifyUnavailable(error.code());
                return CloudApiResult.failure(error);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return CloudApiResult.failure(new CloudApiError(CloudApiErrorCode.NETWORK_ERROR, 0,
                        "interrupted", "Cloud API 请求被中断", null));
            }
            int status = response.statusCode();
            if (status == 401 && !retried) {
                retried = true;
                try (InputStream discarded = response.body()) {
                    // 关闭错误响应后刷新令牌重试
                } catch (IOException closeFailure) {
                    // 关闭失败不影响重试
                }
                try {
                    lease = tokenSource.acquire(true);
                } catch (CloudAuthException e) {
                    return CloudApiResult.failure(mapAuthFailure(e));
                }
                continue;
            }
            if (status >= 200 && status < 300) {
                Path temp = null;
                try (InputStream input = response.body()) {
                    Files.createDirectories(target.toAbsolutePath().normalize().getParent());
                    temp = Files.createTempFile(target.toAbsolutePath().normalize().getParent(),
                            ".fa-download-", ".tmp");
                    long total = 0;
                    byte[] buffer = new byte[64 * 1024];
                    try (var output = Files.newOutputStream(temp)) {
                        int read;
                        while ((read = input.read(buffer)) >= 0) {
                            if (read > 0) {
                                output.write(buffer, 0, read);
                                total += read;
                            }
                        }
                    }
                    try {
                        Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING,
                                StandardCopyOption.ATOMIC_MOVE);
                    } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                        Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
                    }
                    temp = null;
                    return CloudApiResult.success(total, status);
                } catch (IOException e) {
                    return CloudApiResult.failure(new CloudApiError(
                            CloudApiErrorCode.INVALID_RESPONSE, status, "download_failed",
                            "下载备份失败", null));
                } finally {
                    if (temp != null) {
                        try {
                            Files.deleteIfExists(temp);
                        } catch (IOException ignored) {
                            // 清理失败不影响结果
                        }
                    }
                }
            }
            String body;
            try (InputStream input = response.body()) {
                byte[] bytes = input.readNBytes(64 * 1024);
                body = new String(bytes, StandardCharsets.UTF_8);
            } catch (IOException e) {
                return CloudApiResult.failure(new CloudApiError(CloudApiErrorCode.SERVER_ERROR,
                        status, "server_error", "Cloud API 返回错误", null));
            }
            Map<String, Object> problem = tryParseObject(body);
            CloudApiErrorCode errorCode = mapStatus(status);
            return CloudApiResult.failure(new CloudApiError(errorCode, status,
                    JsonValues.text(problem, "code"), JsonValues.text(problem, "message"), null));
        }
    }

    private HttpResponse<InputStream> sendStreaming(String path, Lease lease)
            throws IOException, InterruptedException {
        URI uri = URI.create(apiRoot.toString() + path);
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofMinutes(5))
                .header("Accept", "application/octet-stream")
                .header("X-Client-Version", clientVersion)
                .GET();
        if (lease != null) {
            builder.header("Authorization", "Bearer " + lease.accessToken());
        }
        String device = deviceKey();
        if (device != null && !device.isBlank()) {
            builder.header("X-Device-Key", device);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder out = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                out.append(Character.forDigit((b >> 4) & 0xF, 16));
                out.append(Character.forDigit(b & 0xF, 16));
            }
            return out.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("运行环境缺少 SHA-256", e);
        }
    }

    // ---------------------------------------------------------------- internals

    private <T> CloudApiResult<T> execute(String method, String path, String jsonBody,
                                          boolean authenticated, Function<String, T> parser) {
        return execute(method, path, jsonBody, authenticated, false, parser);
    }

    /** Workspace-scoped call: adds the stable X-Device-Key header when configured. */
    private <T> CloudApiResult<T> executeDeviceScoped(String method, String path, String jsonBody,
                                                      boolean authenticated, Function<String, T> parser) {
        return execute(method, path, jsonBody, authenticated, true, parser);
    }

    private <T> CloudApiResult<T> execute(String method, String path, String jsonBody,
                                          boolean authenticated, boolean deviceScoped,
                                          Function<String, T> parser) {
        String requestDeviceKey = deviceScoped ? deviceKey() : null;
        Lease lease = null;
        if (authenticated) {
            try {
                lease = tokenSource.acquire(false);
            } catch (CloudAuthException e) {
                return CloudApiResult.failure(mapAuthFailure(e));
            }
        }
        boolean retried = false;
        while (true) {
            HttpResponse<String> response;
            try {
                response = send(method, path, jsonBody, lease, requestDeviceKey);
            } catch (IOException e) {
                CloudApiError error = new CloudApiError(CloudApiErrorCode.NETWORK_ERROR, 0,
                        "network_error", "无法连接 Cloud API", null);
                notifyUnavailable(error.code());
                return CloudApiResult.failure(error);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                CloudApiError error = new CloudApiError(CloudApiErrorCode.NETWORK_ERROR, 0,
                        "interrupted", "Cloud API 请求被中断", null);
                notifyUnavailable(error.code());
                return CloudApiResult.failure(error);
            }
            int status = response.statusCode();
            if (authenticated && status == 401 && !retried) {
                retried = true;
                try {
                    lease = tokenSource.acquire(true);
                } catch (CloudAuthException e) {
                    CloudApiError error = mapAuthFailure(e);
                    notifyUnavailable(error.code());
                    return CloudApiResult.failure(error);
                }
                continue;
            }
            return interpret(response, parser);
        }
    }

    private <T> CloudApiResult<T> interpret(HttpResponse<String> response, Function<String, T> parser) {
        int status = response.statusCode();
        String body = response.body();
        if (status >= 200 && status < 300) {
            if (body == null || body.isBlank()) {
                return CloudApiResult.success(null, status);
            }
            if (parser == null) {
                return CloudApiResult.success(null, status);
            }
            try {
                return CloudApiResult.success(parser.apply(body), status);
            } catch (RuntimeException e) {
                return CloudApiResult.failure(new CloudApiError(CloudApiErrorCode.INVALID_RESPONSE, status,
                        "invalid_response", "Cloud API 响应无法解析", requestId(response, Map.of())));
            }
        }
        Map<String, Object> problem = tryParseObject(body);
        String problemCode = JsonValues.text(problem, "code");
        String message = JsonValues.text(problem, "message", "detail", "title");
        String requestId = requestId(response, problem);
        CloudApiErrorCode code = mapStatus(status);
        CloudApiError error = new CloudApiError(code, status, problemCode, message, requestId);
        notifyUnavailable(code);
        return CloudApiResult.failure(error);
    }

    private HttpResponse<String> send(String method, String path, String jsonBody, Lease lease,
                                      String deviceKey)
            throws IOException, InterruptedException {
        URI uri = URI.create(apiRoot.toString() + path);
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                .timeout(timeout)
                .header("Accept", "application/json")
                .header("X-Client-Version", clientVersion);
        if (lease != null) {
            builder.header("Authorization", "Bearer " + lease.accessToken());
        }
        if (deviceKey != null && !deviceKey.isBlank()) {
            builder.header("X-Device-Key", deviceKey);
        }
        if (jsonBody != null) {
            builder.header("Content-Type", "application/json");
        }
        switch (method) {
            case "GET" -> builder.GET();
            case "DELETE" -> builder.DELETE();
            case "POST" -> builder.POST(HttpRequest.BodyPublishers.ofString(jsonBody == null ? "" : jsonBody,
                    StandardCharsets.UTF_8));
            case "PATCH" -> builder.method("PATCH", HttpRequest.BodyPublishers.ofString(
                    jsonBody == null ? "" : jsonBody, StandardCharsets.UTF_8));
            default -> throw new IllegalArgumentException("不支持的 HTTP method: " + method);
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private CloudApiError mapAuthFailure(CloudAuthException e) {
        CloudApiErrorCode code = switch (e.code()) {
            case NOT_AUTHENTICATED, INVALID_GRANT, TOKEN_EXPIRED -> CloudApiErrorCode.UNAUTHORIZED;
            case TOKEN_STORE_UNAVAILABLE -> CloudApiErrorCode.TOKEN_STORE_UNAVAILABLE;
            case CONFIGURATION_INVALID -> CloudApiErrorCode.CONFIGURATION;
            case NETWORK -> CloudApiErrorCode.NETWORK_ERROR;
            case SERVICE_UNAVAILABLE, TIMEOUT, DISCOVERY_FAILED, REFRESH_FAILED,
                 TOKEN_ENDPOINT_ERROR, INVALID_RESPONSE -> CloudApiErrorCode.SERVICE_UNAVAILABLE;
            default -> CloudApiErrorCode.UNAUTHORIZED;
        };
        return new CloudApiError(code, 0, e.code().name(), "云会话不可用", null);
    }

    private static CloudApiErrorCode mapStatus(int status) {
        if (status == 401) {
            return CloudApiErrorCode.UNAUTHORIZED;
        }
        if (status == 403) {
            return CloudApiErrorCode.FORBIDDEN;
        }
        if (status == 404) {
            return CloudApiErrorCode.NOT_FOUND;
        }
        if (status == 409 || status == 412) {
            return CloudApiErrorCode.CONFLICT;
        }
        if (status == 429) {
            return CloudApiErrorCode.RATE_LIMITED;
        }
        if (status == 503) {
            return CloudApiErrorCode.SERVICE_UNAVAILABLE;
        }
        if (status >= 500) {
            return CloudApiErrorCode.SERVER_ERROR;
        }
        if (status >= 400) {
            return CloudApiErrorCode.BAD_REQUEST;
        }
        return CloudApiErrorCode.INVALID_RESPONSE;
    }

    private void notifyUnavailable(CloudApiErrorCode code) {
        if (code == CloudApiErrorCode.NETWORK_ERROR || code == CloudApiErrorCode.SERVICE_UNAVAILABLE
                || code == CloudApiErrorCode.SERVER_ERROR) {
            try {
                unavailableListener.onUnavailable(code);
            } catch (RuntimeException ignored) {
                // 状态监听器不能影响 API 结果。
            }
        }
    }

    private List<CloudWorkspace> parseWorkspaces(String body) {
        return JsonValues.parseObjectList(body).stream().map(CloudWorkspace::from).toList();
    }

    private List<CloudDevice> parseDevices(String body) {
        return JsonValues.parseObjectList(body).stream().map(CloudDevice::from).toList();
    }

    private List<CloudEntitlement> parseEntitlements(String body) {
        return JsonValues.parseObjectList(body).stream().map(CloudEntitlement::from).toList();
    }

    private List<CloudAuditEvent> parseAuditEvents(String body) {
        return JsonValues.parseObjectList(body).stream().map(CloudAuditEvent::from).toList();
    }

    private static Map<String, Object> tryParseObject(String body) {
        if (body == null || body.isBlank()) {
            return Map.of();
        }
        try {
            Object parsed = SimpleJson.parse(body);
            if (parsed instanceof Map<?, ?> map) {
                Map<String, Object> result = new java.util.LinkedHashMap<>();
                map.forEach((key, value) -> result.put(String.valueOf(key), value));
                return result;
            }
        } catch (RuntimeException ignored) {
            // 错误体不是 JSON 时只使用 HTTP 状态映射。
        }
        return Map.of();
    }

    private static String requestId(HttpResponse<?> response, Map<String, Object> problem) {
        String fromBody = JsonValues.text(problem, "requestId", "request_id");
        if (fromBody != null) {
            return fromBody;
        }
        return response.headers().firstValue("X-Request-Id").orElse(null);
    }

    /** 只允许 HTTPS；本地开发允许严格 loopback 的 HTTP，避免 Bearer 令牌明文出网。 */
    private static void requireSecureBase(URI baseUri) {
        String scheme = baseUri.getScheme() == null ? "" : baseUri.getScheme().toLowerCase(java.util.Locale.ROOT);
        if ("https".equals(scheme)) {
            return;
        }
        String host = baseUri.getHost() == null ? "" : baseUri.getHost();
        if ("http".equals(scheme)
                && ("127.0.0.1".equals(host) || "localhost".equalsIgnoreCase(host) || "::1".equals(host))) {
            return;
        }
        throw new IllegalArgumentException("Cloud API base URI 必须是 HTTPS 或 loopback HTTP");
    }

    private static URI normalizeBase(URI baseUri) {
        String value = baseUri.toString().trim();
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        if (!value.endsWith("/v1")) {
            value = value + "/v1";
        }
        return URI.create(value);
    }

    private static String pathSegment(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("路径参数不能为空");
        }
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}