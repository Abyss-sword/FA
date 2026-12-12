package application.sync;

import application.backup.crypto.LocalKeyProtector;
import application.backup.crypto.RecoveryCredential;
import application.cloud.api.CloudApiClient;
import application.cloud.session.CloudAccountCoordinator;
import application.identity.LocalWorkspace;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import storage.TrainingSessionStorage;
import util.AppLog;

/**
 * 桌面同步编排（契约 §7）：启用/停用、状态、立即同步、发布日程、拉取并导入会话。
 *
 * <p>默认关闭：未显式启用时 {@link #syncNow()} 不访问网络。服务端
 * {@code FA_SYNC_ENABLED=false} 时返回 {@code SYNC_NOT_ENABLED} 状态而不是错误弹窗。
 * 所有阻塞操作由调用方放到后台线程执行（UI 使用 Task / 自动同步使用调度线程）。</p>
 *
 * <p>同步状态文件只保存非敏感指针；同步密钥每次从 WMK 派生，密钥信封单独保存为公开
 * 密文（本身可被服务端看到），状态文件不含密钥或恢复凭据。</p>
 */
public final class CloudSyncService {

    public static final String STATE_OK = "OK";
    public static final String STATE_DISABLED = "DISABLED";
    public static final String STATE_SYNC_NOT_ENABLED = "SYNC_NOT_ENABLED";
    public static final String STATE_ERROR = "ERROR";
    public static final String KEY_ENVELOPE_ENTITY = "KEY_ENVELOPE";
    public static final String SESSION_ENTITY = "SESSION";
    public static final int PUSH_BATCH_LIMIT = 100;

    /** 非敏感状态摘要（UI 直接展示）。 */
    public record SyncStatus(boolean enabled, boolean configured, boolean keyReady,
                             int keyVersion, String workspaceId, String deviceId, long lastAckSeq,
                             String lastSyncAt, Boolean syncAvailable, String lastErrorCode,
                             String lastAttemptAt, int conflictCount) {
    }

    /** 一次完整同步的结果。 */
    public record SyncOutcome(String stateCode, boolean serverAvailable, int published,
                              int duplicates, int conflicts, int imported, int skipped,
                              long cursor, String completedAt) {
    }

    /** 仅发布日程的结果。 */
    public record PublishOutcome(String stateCode, boolean serverAvailable, int published,
                                 int duplicates, int conflicts, String attemptedAt) {
    }

    private record PublishResult(int published, int duplicates, int conflicts,
                                 Map<String, SyncStateStore.PublishedSchedule> publishedSummary) {
    }

    private record ImportStats(long cursor, int imported, int skipped, int conflicts) {
    }

    private final String remoteWorkspaceId;
    private final CloudSyncClient client;
    private final SyncKeyService keyService;
    private final SyncStateStore stateStore;
    private final SyncConflictStore conflictStore;
    private final SessionImporter importer;
    private final Clock clock;
    private final Runnable sessionsImported;
    private final Object syncLock = new Object();

    public CloudSyncService(Path dataRoot, LocalWorkspace workspace, CloudApiClient apiClient,
                            String remoteWorkspaceId, LocalKeyProtector protector, Clock clock,
                            Runnable sessionsImported) {
        if (workspace == null || dataRoot == null) {
            throw new SyncException(SyncException.Code.INVALID_ARGUMENT, "工作区/数据目录为空");
        }
        if (apiClient == null || remoteWorkspaceId == null || remoteWorkspaceId.isBlank()) {
            throw new SyncException(SyncException.Code.NOT_CONFIGURED, "云同步未配置");
        }
        this.remoteWorkspaceId = remoteWorkspaceId.trim();
        this.client = new CloudSyncClient(apiClient, this.remoteWorkspaceId);
        this.keyService = new SyncKeyService(dataRoot, workspace.id(), protector);
        this.stateStore = new SyncStateStore(workspace.directory());
        this.conflictStore = new SyncConflictStore();
        this.clock = clock == null ? Clock.systemUTC() : clock;
        this.sessionsImported = sessionsImported == null ? () -> { } : sessionsImported;
        this.importer = new SessionImporter(new TrainingSessionStorage(),
                version -> {
                    try (SyncKeyService.SyncKey key = keyService.forVersion(version)) {
                        return key.copyKey();
                    }
                }, conflictStore, this.clock);
    }

    /** 从账号协调器创建：未登录/未绑定/未配置时抛带码的 {@link SyncException}。 */
    public static CloudSyncService create(Path dataRoot, LocalWorkspace workspace,
                                          CloudAccountCoordinator coordinator,
                                          LocalKeyProtector protector, Clock clock,
                                          Runnable sessionsImported) {
        if (coordinator == null || !coordinator.isConfigured()) {
            throw new SyncException(SyncException.Code.NOT_CONFIGURED, "云服务未配置");
        }
        if (workspace == null) {
            throw new SyncException(SyncException.Code.NOT_CONFIGURED, "未选择工作区");
        }
        CloudAccountCoordinator.Result<CloudAccountCoordinator.CloudWorkspaceBinding> binding =
                coordinator.ensureWorkspaceBinding(workspace);
        if (!binding.isSuccess()) {
            String code = binding.code() == null ? "" : binding.code();
            if ("NOT_AUTHENTICATED".equals(code) || "SESSION_EXPIRED".equals(code)
                    || "TOKENS_MISSING".equals(code)) {
                throw new SyncException(SyncException.Code.NOT_SIGNED_IN, "请先登录云账号");
            }
            if ("CLOUD_WORKSPACE_NOT_BOUND".equals(code)) {
                throw new SyncException(SyncException.Code.NOT_BOUND,
                        "当前工作区尚未绑定云端工作区");
            }
            throw new SyncException(SyncException.Code.NETWORK_ERROR,
                    "读取云端工作区绑定失败：" + code);
        }
        return new CloudSyncService(dataRoot, workspace,
                coordinator.apiClientForWorkspace(workspace), binding.value().workspaceId(),
                protector, clock, sessionsImported);
    }

    // ---------------------------------------------------------------- status

    /** 本地状态摘要；不做网络请求，UI 打开时瞬时可用。 */
    public SyncStatus status() {
        SyncStateStore.SyncState state = stateStore.load();
        boolean keyReady = keyService.hasKey();
        int keyVersion = state.keyVersion();
        if (keyReady) {
            try {
                keyVersion = keyService.currentKeyVersion();
            } catch (SyncException ignored) {
                keyReady = false;
            }
        }
        int conflicts = 0;
        try {
            conflicts = conflictStore.count(remoteWorkspaceId);
        } catch (RuntimeException e) {
            AppLog.warn("读取同步冲突数量失败：" + e.getMessage());
        }
        return new SyncStatus(state.enabled(), true, keyReady, keyVersion, remoteWorkspaceId,
                state.deviceId(), state.lastAckSeq(), state.lastSyncAt(), state.syncAvailable(),
                state.lastErrorCode(), state.lastAttemptAt(), conflicts);
    }

    // ---------------------------------------------------------- enable/disable

    /**
     * 启用同步：验证恢复凭据可解开同步密钥信封，持久化本地开关并尝试上传 KEY_ENVELOPE。
     *
     * <p>云端未开放时仍保留本地“已启用”状态，但返回的状态带 {@code SYNC_NOT_ENABLED}，
     * UI 显示“同步未开放”，不弹错误框。</p>
     */
    public SyncStatus enable(RecoveryCredential credential) {
        Objects.requireNonNull(credential, "credential");
        String now = clock.instant().toString();
        SyncKeyService.SyncKey key = keyService.current();
        byte[] rawKey = null;
        byte[] secret = null;
        byte[] opened = null;
        try {
            rawKey = key.copyKey();
            secret = credential.secretBytes();
            SyncStateStore.SyncState before = stateStore.load();
            String storedEnvelope = stateStore.loadEnvelope();
            String envelope = storedEnvelope;
            int envelopeRevision = 0;
            boolean reused = false;
            // 已保存的信封与本机密钥、当前凭据一致时复用：同 entity+revision+payload 的服务端
            // 幂等去重生效，重复启用不会制造 CONFLICT 噪音（契约 §3.2/§2）。
            if (storedEnvelope != null && before.keyVersion() == key.keyVersion()) {
                try {
                    opened = SyncEnvelopeCodec.openKeyEnvelope(storedEnvelope, secret,
                            remoteWorkspaceId, key.keyVersion());
                    reused = java.util.Arrays.equals(opened, rawKey);
                } catch (SyncException e) {
                    if (e.code() != SyncException.Code.CRYPTO_FAILURE
                            && e.code() != SyncException.Code.INVALID_RECORD) {
                        throw e;
                    }
                    reused = false;
                } finally {
                    SyncKeyDerivation.wipe(opened);
                    opened = null;
                }
                if (reused) {
                    envelopeRevision = Math.max(1, before.envelopeRevision());
                }
            }
            if (!reused) {
                // 恢复凭据轮换（或 WMK 轮换）后必须重发新信封；同 entityId 递增 revision。
                envelope = SyncEnvelopeCodec.createKeyEnvelope(credential, remoteWorkspaceId,
                        key.keyVersion(), rawKey);
                opened = SyncEnvelopeCodec.openKeyEnvelope(envelope, secret, remoteWorkspaceId,
                        key.keyVersion());
                if (!java.util.Arrays.equals(opened, rawKey)) {
                    throw new SyncException(SyncException.Code.CRYPTO_FAILURE,
                            "同步密钥信封往返校验失败");
                }
                stateStore.saveEnvelope(envelope);
                int previous = before.keyVersion() == key.keyVersion()
                        ? before.envelopeRevision() : 0;
                envelopeRevision = Math.max(1, previous + 1);
            }
            SyncStateStore.SyncState state = stateStore.load()
                    .withEnabled(true, remoteWorkspaceId, safeDeviceId(), key.keyVersion())
                    .withAttempt(now)
                    .withError(null, null)
                    .withEnvelopeRevision(envelopeRevision);
            stateStore.save(state);
        } finally {
            SyncKeyDerivation.wipe(rawKey);
            SyncKeyDerivation.wipe(secret);
            SyncKeyDerivation.wipe(opened);
            key.close();
        }
        try {
            pushEnvelope(now);
            SyncStateStore.SyncState state = stateStore.load()
                    .withResult(stateStore.load().lastAckSeq(), clock.instant().toString(), true);
            stateStore.save(state);
        } catch (SyncException e) {
            SyncStateStore.SyncState state = stateStore.load().withAttempt(now)
                    .withError(e.code().name(), e.code() == SyncException.Code.SYNC_NOT_ENABLED
                            ? Boolean.FALSE : stateStore.load().syncAvailable());
            stateStore.save(state);
            if (!e.expectedState()) {
                AppLog.warn("启用同步后上传密钥信封失败：" + e.getMessage());
            }
        }
        return status();
    }

    /** 停用同步：只关闭开关，不删除云端数据或本地密钥。 */
    public SyncStatus disable() {
        SyncStateStore.SyncState state = stateStore.load();
        stateStore.save(new SyncStateStore.SyncState(false, state.workspaceId(), state.deviceId(),
                state.keyVersion(), state.lastAckSeq(), state.lastSyncAt(),
                clock.instant().toString(), state.syncAvailable(), null,
                state.publishedSchedules(), state.envelopeRevision()));
        return status();
    }

    // ------------------------------------------------------------- sync entry

    /** 完整同步：state → 重发信封 → 发布日程 → 拉取 SESSION 并导入 → ack。 */
    public SyncOutcome syncNow() {
        synchronized (syncLock) {
            String now = clock.instant().toString();
            SyncStateStore.SyncState state = stateStore.load();
            if (!state.enabled()) {
                return new SyncOutcome(STATE_DISABLED, false, 0, 0, 0, 0, 0,
                        state.lastAckSeq(), now);
            }
            try {
                ensureWorkspace(state);
                return syncEnabled(state, now);
            } catch (SyncException e) {
                stateStore.save(state.withAttempt(now).withError(e.code().name(),
                        e.code() == SyncException.Code.SYNC_NOT_ENABLED ? Boolean.FALSE
                                : state.syncAvailable()));
                if (e.code() == SyncException.Code.SYNC_NOT_ENABLED) {
                    return new SyncOutcome(STATE_SYNC_NOT_ENABLED, false, 0, 0, 0, 0, 0,
                            state.lastAckSeq(), now);
                }
                throw e;
            } catch (RuntimeException e) {
                stateStore.save(state.withAttempt(now).withError(
                        SyncException.Code.INTERNAL.name(), state.syncAvailable()));
                throw new SyncException(SyncException.Code.INTERNAL, "同步执行失败", e);
            }
        }
    }

    /** 仅发布日程（保存日程后的轻量 push；默认窗口）。 */
    public PublishOutcome publishSchedules() {
        synchronized (syncLock) {
            String now = clock.instant().toString();
            SyncStateStore.SyncState state = stateStore.load();
            if (!state.enabled()) {
                return new PublishOutcome(STATE_DISABLED, false, 0, 0, 0, now);
            }
            try {
                ensureWorkspace(state);
                SyncKeyService.SyncKey key = keyService.current();
                try {
                    if (state.keyVersion() > 0 && state.keyVersion() != key.keyVersion()) {
                        throw new SyncException(SyncException.Code.REENABLE_REQUIRED,
                                "同步密钥已轮换，请重新启用同步");
                    }
                    PublishResult result = publishInternal(key, now);
                    stateStore.save(state.withAttempt(now)
                            .withResult(state.lastAckSeq(), state.lastSyncAt(), true)
                            .withPublished(result.publishedSummary()));
                    return new PublishOutcome(STATE_OK, true, result.published(),
                            result.duplicates(), result.conflicts(), now);
                } finally {
                    key.close();
                }
            } catch (SyncException e) {
                stateStore.save(state.withAttempt(now).withError(e.code().name(),
                        e.code() == SyncException.Code.SYNC_NOT_ENABLED ? Boolean.FALSE
                                : state.syncAvailable()));
                if (e.code() == SyncException.Code.SYNC_NOT_ENABLED) {
                    return new PublishOutcome(STATE_SYNC_NOT_ENABLED, false, 0, 0, 0, now);
                }
                throw e;
            }
        }
    }

    private SyncOutcome syncEnabled(SyncStateStore.SyncState state, String now) {
        SyncKeyService.SyncKey key = keyService.current();
        try {
            if (state.keyVersion() > 0 && state.keyVersion() != key.keyVersion()) {
                throw new SyncException(SyncException.Code.REENABLE_REQUIRED,
                        "同步密钥已轮换，请重新启用同步");
            }
            CloudApiClient.SyncRemoteState remote = client.state();
            long cursor = Math.max(state.lastAckSeq(), remote.lastAckSeq());
            pushEnvelope(now);
            PublishResult publish = publishInternal(key, now);
            ImportStats imported = pullInternal(key, cursor, now);
            long ackCursor = imported.cursor();
            if (ackCursor > state.lastAckSeq()) {
                client.ack(ackCursor);
            } else {
                ackCursor = state.lastAckSeq();
            }
            Map<String, SyncStateStore.PublishedSchedule> merged = new LinkedHashMap<>(
                    state.publishedSchedules());
            merged.putAll(publish.publishedSummary());
            stateStore.save(new SyncStateStore.SyncState(true, remoteWorkspaceId,
                    safeDeviceId(), key.keyVersion(), ackCursor, now, now, true, null, merged,
                    state.envelopeRevision()));
            if (imported.imported() > 0) {
                try {
                    sessionsImported.run();
                } catch (RuntimeException e) {
                    AppLog.warn("同步导入后的刷新回调失败：" + e.getMessage());
                }
            }
            return new SyncOutcome(STATE_OK, true, publish.published(), publish.duplicates(),
                    publish.conflicts() + imported.conflicts(), imported.imported(),
                    imported.skipped(), ackCursor, now);
        } finally {
            key.close();
        }
    }

    // -------------------------------------------------------------- internals

    private void pushEnvelope(String now) {
        String envelope = stateStore.loadEnvelope();
        if (envelope == null) {
            return;
        }
        SyncStateStore.SyncState state = stateStore.load();
        int keyVersion = keyService.currentKeyVersion();
        int revision = Math.max(1, state.envelopeRevision());
        CloudApiClient.SyncPushRecord record = new CloudApiClient.SyncPushRecord(
                KEY_ENVELOPE_ENTITY, "sync-key-v" + keyVersion, revision, false, now, envelope);
        client.push(UUID.randomUUID().toString(), List.of(record));
    }

    private PublishResult publishInternal(SyncKeyService.SyncKey key, String now) {
        byte[] rawKey = key.copyKey();
        SchedulePublisher.PublishBatch batch;
        try {
            batch = SchedulePublisher.build(remoteWorkspaceId, rawKey, key.keyVersion(),
                    LocalDate.now(clock));
        } finally {
            SyncKeyDerivation.wipe(rawKey);
        }
        List<SchedulePublisher.PublishRecord> records = batch.records();
        int published = 0;
        int duplicates = 0;
        int conflicts = 0;
        Map<String, SyncStateStore.PublishedSchedule> summary = new LinkedHashMap<>();
        for (int start = 0; start < records.size(); start += PUSH_BATCH_LIMIT) {
            int end = Math.min(records.size(), start + PUSH_BATCH_LIMIT);
            List<SchedulePublisher.PublishRecord> chunk = records.subList(start, end);
            List<CloudApiClient.SyncPushRecord> request = new ArrayList<>();
            for (SchedulePublisher.PublishRecord record : chunk) {
                request.add(new CloudApiClient.SyncPushRecord(SchedulePublisher.ENTITY_TYPE,
                        record.entityId(), record.revision(), false, now, record.payload()));
            }
            CloudApiClient.SyncPushResponse response = client.push(
                    UUID.randomUUID().toString(), request);
            for (CloudApiClient.SyncPushRecordResult item : response.records()) {
                String outcome = item.outcome() == null ? "" : item.outcome();
                if ("STORED".equals(outcome)) {
                    published++;
                } else if ("DUPLICATE".equals(outcome)) {
                    duplicates++;
                } else if ("CONFLICT".equals(outcome)) {
                    conflicts++;
                }
                if (("STORED".equals(outcome) || "DUPLICATE".equals(outcome))
                        && item.index() >= 0 && item.index() < chunk.size()) {
                    SchedulePublisher.PublishRecord record = chunk.get(item.index());
                    summary.put(record.entityId(), new SyncStateStore.PublishedSchedule(
                            record.revision(), record.payloadSha256()));
                }
            }
        }
        return new PublishResult(published, duplicates, conflicts, summary);
    }

    private ImportStats pullInternal(SyncKeyService.SyncKey key, long afterCursor, String now) {
        int imported = 0;
        int skipped = 0;
        int conflicts = 0;
        long cursor = afterCursor;
        while (true) {
            CloudApiClient.SyncChangesPage page = client.changes(cursor, 500);
            for (CloudApiClient.SyncChange change : page.records()) {
                if (!SESSION_ENTITY.equals(change.entityType())) {
                    skipped++;
                    continue;
                }
                SessionImporter.ImportResult result = importer.importSession(remoteWorkspaceId,
                        change.serverSeq(), change.entityType(), change.entityId(),
                        change.revision(), change.deleted(), change.payload(), change.sha256());
                // 冲突副本本身是新写入的一行（imported=true），但结果语义必须优先归入
                // conflicts，否则 UI/报告会把“保留双方”误报为普通导入。
                if (result.conflict()) {
                    conflicts++;
                } else if (result.imported()) {
                    imported++;
                } else {
                    skipped++;
                }
            }
            long next = page.nextSeq();
            if (next <= cursor) {
                next = cursor;
            }
            cursor = next;
            if (!page.hasMore() || page.records().isEmpty()) {
                break;
            }
        }
        return new ImportStats(cursor, imported, skipped, conflicts);
    }

    private void ensureWorkspace(SyncStateStore.SyncState state) {
        if (!state.workspaceId().isBlank()
                && !state.workspaceId().equals(remoteWorkspaceId)) {
            throw new SyncException(SyncException.Code.REENABLE_REQUIRED,
                    "本地同步状态属于其他云端工作区，请重新启用同步");
        }
    }

    private String safeDeviceId() {
        String device = client.deviceId();
        return device == null ? "" : device;
    }

    /** 供 UI 测试：状态文件位置。 */
    public Path stateFile() {
        return stateStore.stateFile();
    }

    /** 读取最近冲突（UI 冲突列表）。 */
    public List<SyncConflictStore.Conflict> conflicts(int limit) {
        return conflictStore.list(remoteWorkspaceId, limit);
    }

    /** 明文 → 密文 + 哈希（跨端互验/诊断用）。 */
    static String sealForDiagnostics(byte[] syncKey, String workspaceId, String entityType,
                                     String entityId, int revision, int keyVersion,
                                     String plaintext) {
        return SyncEnvelopeCodec.sealRecord(syncKey, workspaceId, entityType, entityId,
                revision, keyVersion, plaintext.getBytes(StandardCharsets.UTF_8));
    }
}