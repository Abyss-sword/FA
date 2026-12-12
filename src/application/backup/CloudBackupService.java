package application.backup;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import application.backup.crypto.BackupCryptoException;
import application.backup.crypto.BackupKeyBundle;
import application.backup.crypto.KeyEnvelope;
import application.backup.crypto.LocalKeyProtector;
import application.backup.crypto.RecoveryCredential;
import application.backup.crypto.RecoveryEnvelopeCodec;
import application.backup.crypto.WorkspaceKeyStore;
import application.cloud.api.CloudApiClient;
import application.cloud.api.CloudApiError;
import application.cloud.api.CloudApiResult;
import application.cloud.api.CloudBackupCreateRequest;
import application.cloud.api.CloudBackupDetail;
import application.cloud.api.CloudBackupPage;
import application.cloud.api.CloudBackupPolicy;
import application.cloud.api.CloudBackupQuota;
import application.cloud.api.CloudBackupSummary;
import application.cloud.api.CloudBackupUpload;
import application.cloud.api.CloudEntitlement;
import application.cloud.api.CloudKeyEnvelope;
import application.cloud.session.CloudAccountCoordinator;
import application.identity.LocalWorkspace;
import application.identity.WorkspaceRegistry;

/**
 * 云备份编排（3.5-A）。
 *
 * <p>职责：把“一致性快照 + 版本化加密容器”上传到 Cloud Server；管理恢复凭据 envelope；
 * 下载/解密/校验后交给 {@link BackupRestoreCoordinator} 恢复。所有云端失败都映射为
 * 稳定 {@link BackupException.Code}，本地备份与业务不受影响。</p>
 *
 * <p>服务端只看到密文与公开清单；恢复凭据、WMK/DEK 永不出本机明文。</p>
 */
public final class CloudBackupService implements AutoCloseable {

    /** 服务端要求的传输分块大小（与公开清单一致）。 */
    public static final int TRANSPORT_CHUNK_SIZE = 1024 * 1024;

    private final Path dataRoot;
    private final LocalWorkspace workspace;
    private final CloudApiClient client;
    private final String remoteWorkspaceId;
    private final WorkspaceKeyStore keyStore;
    private final CloudBackupConfigStore configStore;
    private final BackupSnapshotService snapshots;
    private final BackupArchiveCodec codec;
    private final BackupRestoreCoordinator restores;

    public CloudBackupService(Path dataRoot, LocalWorkspace workspace, CloudApiClient client,
                              String remoteWorkspaceId, LocalKeyProtector protector) {
        if (workspace == null) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "工作区为空");
        }
        this.dataRoot = BackupPaths.requireRoot(dataRoot);
        this.workspace = workspace;
        this.client = client;
        this.remoteWorkspaceId = remoteWorkspaceId == null || remoteWorkspaceId.isBlank()
                ? null : remoteWorkspaceId.trim();
        this.keyStore = new WorkspaceKeyStore(this.dataRoot, workspace.id(), protector);
        this.configStore = new CloudBackupConfigStore(workspace.directory());
        this.snapshots = new BackupSnapshotService(this.dataRoot, workspace.directory(),
                workspace.id());
        this.codec = new BackupArchiveCodec();
        this.restores = new BackupRestoreCoordinator();
    }

    /**
     * 从账号协调器创建：要求已登录且工作区已绑定云端映射；失败抛出明确错误码。
     */
    public static CloudBackupService create(Path dataRoot, LocalWorkspace workspace,
                                            CloudAccountCoordinator coordinator,
                                            LocalKeyProtector protector) {
        if (coordinator == null || !coordinator.isConfigured()) {
            throw new BackupException(BackupException.Code.NOT_CONFIGURED,
                    "云服务未配置，云备份不可用");
        }
        var binding = coordinator.ensureWorkspaceBinding(workspace);
        if (binding.isFailure()) {
            String code = binding.code() == null ? "" : binding.code();
            if ("NOT_AUTHENTICATED".equals(code) || "SESSION_EXPIRED".equals(code)
                    || "TOKENS_MISSING".equals(code)) {
                throw new BackupException(BackupException.Code.NOT_SIGNED_IN, "请先登录云账号");
            }
            if ("CLOUD_WORKSPACE_NOT_BOUND".equals(code)) {
                throw new BackupException(BackupException.Code.NOT_BOUND,
                        "当前工作区尚未绑定云端工作区");
            }
            throw new BackupException(BackupException.Code.CLOUD_UNAVAILABLE,
                    "读取云端工作区绑定失败：" + code);
        }
        String remoteId = binding.value().workspaceId();
        return new CloudBackupService(dataRoot, workspace,
                coordinator.apiClientForWorkspace(workspace), remoteId, protector);
    }

    // ---------------------------------------------------------------- status

    /** 非敏感状态摘要；任何云端失败只体现在 errorCode/message，不抛异常。 */
    public record CloudBackupStatus(boolean configured, boolean signedIn, boolean bound,
                                    boolean entitlementActive, boolean enabled,
                                    boolean keyInitialized, BackupScope scope, int keyVersion,
                                    long usedBytes, long quotaBytes, long backupCount,
                                    int maxVersions, long maxBytes, int keepDays,
                                    String lastBackupAt, String lastBackupId,
                                    String errorCode, String message) {
    }

    public CloudBackupStatus status() {
        CloudBackupConfig config = configStore.load();
        boolean bound = client != null && remoteWorkspaceId != null;
        boolean keyInitialized;
        int keyVersion = config.keyVersion();
        try {
            keyInitialized = keyStore.hasKey();
            if (keyInitialized) {
                keyVersion = keyStore.currentKeyVersion();
            }
        } catch (RuntimeException e) {
            keyInitialized = false;
        }
        if (!bound) {
            return new CloudBackupStatus(true, false, false, false, config.enabled(),
                    keyInitialized, config.scope(), keyVersion, 0, 0, 0, 10,
                    0, 90, config.lastBackupAt(), config.lastBackupId(),
                    client == null ? "NOT_CONFIGURED" : "NOT_BOUND",
                    client == null ? "云服务未配置" : "当前工作区尚未绑定云端工作区");
        }
        boolean entitlement = false;
        long used = 0;
        long quota = 0;
        long count = 0;
        int maxVersions = 10;
        long maxBytes = 0;
        int keepDays = 90;
        String errorCode = null;
        String message = "";
        CloudApiResult<CloudBackupQuota> quotaResult = client.getBackupQuota(remoteWorkspaceId);
        if (quotaResult.isSuccess() && quotaResult.value() != null) {
            CloudBackupQuota value = quotaResult.value();
            used = value.usedBytes();
            quota = value.quotaBytes();
            count = value.backupCount();
            maxVersions = value.maxVersions();
            maxBytes = value.maxBytes();
            keepDays = value.keepDays();
        } else if (quotaResult.isFailure()) {
            errorCode = problemCode(quotaResult.error());
            message = quotaResult.error().message();
        }
        CloudApiResult<List<CloudEntitlement>> entitlements = client.listEntitlements(remoteWorkspaceId);
        if (entitlements.isSuccess() && entitlements.value() != null) {
            for (CloudEntitlement item : entitlements.value()) {
                if ("cloud_backup".equals(item.feature()) && "ACTIVE".equals(item.status())) {
                    entitlement = true;
                    break;
                }
            }
        } else if (entitlements.isFailure()) {
            if (errorCode == null) {
                errorCode = problemCode(entitlements.error());
                message = entitlements.error().message();
            }
        }
        return new CloudBackupStatus(true, true, true, entitlement, config.enabled(),
                keyInitialized, config.scope(), keyVersion, used, quota, count,
                maxVersions, maxBytes, keepDays, config.lastBackupAt(), config.lastBackupId(),
                errorCode, message);
    }

    public CloudBackupConfig config() {
        return configStore.load();
    }

    // -------------------------------------------------------------- enable

    /** 初始化（或重新生成）恢复凭据并上传 KeyEnvelope；返回只展示一次的凭据。 */
    public RecoverySetup initializeRecoveryCredential(String label) {
        requireClient();
        requireEntitlement();
        BackupKeyBundle bundle = ensureKey();
        RecoveryCredential credential = RecoveryCredential.generate();
        KeyEnvelope envelope = RecoveryEnvelopeCodec.wrap(credential, bundle, label);
        CloudKeyEnvelope uploaded = uploadEnvelope(envelope);
        CloudBackupConfig config = configStore.load()
                .withRecovery(uploaded.envelopeId(), envelope.keyVersion())
                .withKeyVersion(envelope.keyVersion());
        configStore.save(config);
        return new RecoverySetup(credential.displayForm(), uploaded.envelopeId(),
                envelope.keyVersion());
    }

    /** 恢复凭据初始化结果；displayForm 只允许展示一次。 */
    public record RecoverySetup(String displayForm, String envelopeId, int keyVersion) {
    }

    /** 使用当前 keyVersion 的新恢复凭据重新封装（旧凭据仍可解旧备份）。 */
    public RecoverySetup rotateRecoveryCredential(String label) {
        requireClient();
        BackupKeyBundle rotated = rotateKey();
        RecoveryCredential credential = RecoveryCredential.generate();
        KeyEnvelope envelope = RecoveryEnvelopeCodec.wrap(credential, rotated, label);
        CloudKeyEnvelope uploaded = uploadEnvelope(envelope);
        configStore.save(configStore.load().withRecovery(uploaded.envelopeId(),
                envelope.keyVersion()).withKeyVersion(envelope.keyVersion()));
        return new RecoverySetup(credential.displayForm(), uploaded.envelopeId(),
                envelope.keyVersion());
    }

    /** 启用云备份；必须先初始化恢复凭据且服务端授予 CLOUD_BACKUP 权益。 */
    public void enable(BackupScope scope) {
        requireClient();
        requireEntitlement();
        if (scope == null) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "备份范围为空");
        }
        ensureKey();
        CloudBackupConfig current = configStore.load();
        if (current.recoveryEnvelopeId().isBlank()) {
            boolean hasEnvelope = !activeEnvelopes().isEmpty();
            if (!hasEnvelope) {
                throw new BackupException(BackupException.Code.NOT_CONFIGURED,
                        "请先初始化恢复凭据，再启用云备份");
            }
        }
        configStore.save(current.withScope(scope).withEnabled(true));
    }

    /** 关闭云备份（不删除云端已有备份）。 */
    public void disable() {
        configStore.save(configStore.load().withEnabled(false));
    }

    public void updateScope(BackupScope scope) {
        if (scope == null) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "备份范围为空");
        }
        configStore.save(configStore.load().withScope(scope));
    }

    /** 校验恢复凭据能否解开当前工作区某个活动 RECOVERY 信封。 */
    public boolean verifyRecoveryCredential(String display) {
        requireClient();
        RecoveryCredential credential;
        try {
            credential = RecoveryCredential.parse(display);
        } catch (RuntimeException e) {
            throw new BackupException(BackupException.Code.WRONG_RECOVERY_CREDENTIAL,
                    "恢复凭据格式或校验位不正确");
        }
        for (CloudKeyEnvelope envelope : activeEnvelopes()) {
            try {
                KeyEnvelope crypto = toCryptoEnvelope(envelope);
                RecoveryEnvelopeCodec.unwrap(crypto, credential, crypto.workspaceId(),
                        crypto.keyVersion());
                return true;
            } catch (BackupCryptoException e) {
                if (e.code() == BackupCryptoException.Code.WRONG_RECOVERY_CREDENTIAL) {
                    continue;
                }
                throw new BackupException(BackupException.Code.CORRUPT_CONTAINER,
                        "恢复信封损坏，无法校验凭据", e);
            }
        }
        return false;
    }

    // -------------------------------------------------------------- backup

    /** 云端备份结果。 */
    public record CloudBackupRun(CloudBackupSummary backup, CloudBackupQuota quota,
                                 long containerBytes, long durationMillis) {
    }

    /** 手动云备份：快照→加密→分块上传（断点续传）→提交。 */
    public CloudBackupRun backupNow(BackupProgressListener listener, CancellationToken cancellation) {
        requireClient();
        requireEntitlement();
        CloudBackupConfig config = configStore.load();
        if (!config.enabled()) {
            throw new BackupException(BackupException.Code.NOT_CONFIGURED, "云备份尚未启用");
        }
        BackupProgressListener progress = listener == null ? BackupProgressListener.NOOP : listener;
        CancellationToken cancel = cancellation == null ? CancellationToken.never() : cancellation;
        long started = System.currentTimeMillis();
        PendingUpload pending = loadPending();
        if (pending != null) {
            try {
                return resumePending(pending, progress, cancel, started);
            } catch (BackupException e) {
                if (e.code() == BackupException.Code.CANCELLED
                        || e.code() == BackupException.Code.UPLOAD_INCOMPLETE) {
                    clearPending();
                    throw e;
                }
                if (e.code() == BackupException.Code.CLOUD_CONFLICT) {
                    // 会话已过期/取消/服务端不存在：丢弃旧容器，重新生成。
                    clearPending();
                } else {
                    throw e;
                }
            }
        }
        BackupKeyBundle bundle = ensureKey();
        Path staging = null;
        try {
            staging = BackupPaths.newStagingDir(dataRoot, "cloud-upload");
            Path container = staging.resolve("container.fabin");
            BackupSnapshotService.BackupSnapshot snapshot = snapshots.create(config.scope(),
                    progress, cancel);
            BackupArchiveCodec.ArchiveResult archive;
            try {
                archive = codec.write(snapshot, container, bundle, progress, cancel);
            } finally {
                snapshot.deleteStaging();
            }
            BackupPublicManifest publicManifest = archive.publicManifest();
            long containerBytes = Files.size(container);
            if (containerBytes != publicManifest.ciphertextBytes()) {
                throw new BackupException(BackupException.Code.INTEGRITY_FAILED,
                        "容器大小与公开清单不一致");
            }
            String backupId = archive.manifest().backupId();
            CloudApiResult<CloudBackupUpload> created = client.createBackupUpload(
                    remoteWorkspaceId, new CloudBackupCreateRequest(toClientBackupUuid(backupId),
                            publicManifest.toJson()));
            if (created.isFailure()) {
                throw apiFailure(created.error(), "创建上传会话失败");
            }
            CloudBackupUpload upload = created.value();
            if ("COMMITTED".equals(upload.state())) {
                progress.onStage(BackupStage.DONE, "云备份已存在");
                return new CloudBackupRun(null, quotaOrZero(), containerBytes,
                        System.currentTimeMillis() - started);
            }
            // 容器与公开清单持久化到待续传目录，网络中断后下次备份可继续同一上传会话。
            Files.createDirectories(pendingDir());
            Path persistent = pendingDir().resolve(backupId + ".fabin");
            Files.copy(container, persistent, StandardCopyOption.REPLACE_EXISTING);
            savePending(new PendingUpload(upload.uploadId(), backupId,
                    toClientBackupUuid(backupId), persistent, publicManifest));
            uploadChunks(persistent, upload, progress, cancel);
            List<String> chunkHashes = chunkHashes(persistent, publicManifest.chunkSize(),
                    publicManifest.chunkCount());
            CloudApiResult<application.cloud.api.CloudBackupCommitResult> committed =
                    client.commitBackupUpload(remoteWorkspaceId, upload.uploadId(), chunkHashes,
                            publicManifest.contentSha256());
            if (committed.isFailure()) {
                throw apiFailure(committed.error(), "提交云备份失败");
            }
            configStore.save(configStore.load()
                    .withLastBackup(backupId, Instant.now().toString())
                    .withKeyVersion(bundle.keyVersion()));
            clearPending();
            progress.onStage(BackupStage.DONE, "云备份完成");
            return new CloudBackupRun(committed.value().backup(), committed.value().quota(),
                    containerBytes, System.currentTimeMillis() - started);
        } catch (IOException e) {
            throw new BackupException(BackupException.Code.IO_FAILURE, "云备份写入失败", e);
        } finally {
            BackupPaths.deleteRecursivelyQuietly(staging);
        }
    }

    /** 续传已有上传会话；容器仍在本机 pending 目录时复用，避免重复加密。 */
    private CloudBackupRun resumePending(PendingUpload pending, BackupProgressListener progress,
                                         CancellationToken cancel, long started) {
        if (!Files.isRegularFile(pending.container())) {
            clearPending();
            throw new BackupException(BackupException.Code.CLOUD_CONFLICT,
                    "待续传的备份容器已丢失，将重新生成");
        }
        long containerBytes;
        try {
            containerBytes = Files.size(pending.container());
        } catch (IOException e) {
            clearPending();
            throw new BackupException(BackupException.Code.CLOUD_CONFLICT,
                    "待续传的备份容器不可读，将重新生成", e);
        }
        if (containerBytes != pending.publicManifest().ciphertextBytes()) {
            clearPending();
            throw new BackupException(BackupException.Code.CLOUD_CONFLICT,
                    "待续传的备份容器大小不一致，将重新生成");
        }
        CloudApiResult<CloudBackupUpload> existing = client.getBackupUpload(remoteWorkspaceId,
                pending.uploadId());
        if (existing.isFailure()) {
            clearPending();
            throw apiFailure(existing.error(), "查询待续传上传会话失败");
        }
        CloudBackupUpload upload = existing.value();
        if ("COMMITTED".equals(upload.state())) {
            configStore.save(configStore.load().withLastBackup(pending.backupId(),
                    Instant.now().toString()));
            clearPending();
            progress.onStage(BackupStage.DONE, "云备份已存在");
            return new CloudBackupRun(null, quotaOrZero(), containerBytes,
                    System.currentTimeMillis() - started);
        }
        if (!"OPEN".equals(upload.state())) {
            clearPending();
            throw new BackupException(BackupException.Code.CLOUD_CONFLICT,
                    "待续传上传会话已关闭，将重新生成");
        }
        progress.onStage(BackupStage.UPLOAD, "断点续传");
        uploadChunks(pending.container(), upload, progress, cancel);
        List<String> chunkHashes = chunkHashes(pending.container(),
                pending.publicManifest().chunkSize(), pending.publicManifest().chunkCount());
        CloudApiResult<application.cloud.api.CloudBackupCommitResult> committed =
                client.commitBackupUpload(remoteWorkspaceId, upload.uploadId(), chunkHashes,
                        pending.publicManifest().contentSha256());
        if (committed.isFailure()) {
            throw apiFailure(committed.error(), "续传提交失败");
        }
        configStore.save(configStore.load().withLastBackup(pending.backupId(),
                Instant.now().toString()));
        clearPending();
        progress.onStage(BackupStage.DONE, "云备份完成（已续传）");
        return new CloudBackupRun(committed.value().backup(), committed.value().quota(),
                containerBytes, System.currentTimeMillis() - started);
    }

    private static final String PENDING_FILE = "pending-upload.json";

    private record PendingUpload(String uploadId, String backupId, String clientBackupId,
                                 Path container, BackupPublicManifest publicManifest) {
    }

    private Path pendingDir() {
        return dataRoot.resolve(BackupPaths.STAGING_DIR).resolve("pending");
    }

    private Path pendingFile() {
        return workspace.directory().resolve(BackupPaths.CLOUD_CONFIG_DIR).resolve(PENDING_FILE);
    }

    private void savePending(PendingUpload pending) {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("format", "FA-CLOUD-UPLOAD-JOURNAL/1");
        json.put("uploadId", pending.uploadId());
        json.put("backupId", pending.backupId());
        json.put("clientBackupId", pending.clientBackupId());
        json.put("container", dataRoot.relativize(pending.container()).toString().replace('\\', '/'));
        json.put("publicManifest", pending.publicManifest().toJson());
        try {
            Path file = pendingFile();
            Files.createDirectories(file.getParent());
            Path temp = Files.createTempFile(file.getParent(), ".pending-", ".tmp");
            try {
                Files.writeString(temp, BackupJson.stringify(json), StandardCharsets.UTF_8);
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException e) {
            throw new BackupException(BackupException.Code.IO_FAILURE, "写入待续传记录失败", e);
        }
    }

    private PendingUpload loadPending() {
        Path file = pendingFile();
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            Map<String, Object> json = BackupJson.parseObject(Files.readString(file,
                    StandardCharsets.UTF_8));
            if (!"FA-CLOUD-UPLOAD-JOURNAL/1".equals(BackupJsonSupport.text(json, "format"))) {
                return null;
            }
            Path container = dataRoot.resolve(BackupJsonSupport.text(json, "container")).normalize();
            if (!container.startsWith(dataRoot) || !Files.isRegularFile(container)) {
                return null;
            }
            Map<String, Object> manifestJson = BackupJsonSupport.object(json, "publicManifest");
            return new PendingUpload(BackupJsonSupport.text(json, "uploadId"),
                    BackupJsonSupport.text(json, "backupId"),
                    BackupJsonSupport.text(json, "clientBackupId"), container,
                    BackupPublicManifest.fromJson(manifestJson));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private void clearPending() {
        try {
            Files.deleteIfExists(pendingFile());
            if (Files.isDirectory(pendingDir())) {
                try (var stream = Files.list(pendingDir())) {
                    for (Path file : stream.toList()) {
                        Files.deleteIfExists(file);
                    }
                }
            }
        } catch (IOException ignored) {
            // 清理失败不覆盖主流程结果
        }
    }

    private CloudBackupQuota quotaOrZero() {
        CloudApiResult<CloudBackupQuota> result = client.getBackupQuota(remoteWorkspaceId);
        return result.isSuccess() && result.value() != null
                ? result.value() : new CloudBackupQuota(0, 0, 0, 0, 10, 0, 90);
    }

    private void uploadChunks(Path container, CloudBackupUpload upload,
                              BackupProgressListener progress, CancellationToken cancel) {
        int chunkSize = upload.chunkSize();
        int chunkCount = upload.expectedChunks();
        List<Integer> received = upload.receivedChunks();
        long total = upload.bytesReceived();
        try (InputStream input = Files.newInputStream(container)) {
            byte[] buffer = new byte[chunkSize];
            for (int index = 0; index < chunkCount; index++) {
                cancel.throwIfCancelled();
                int length = readChunk(input, buffer);
                if (length <= 0) {
                    throw new BackupException(BackupException.Code.INTEGRITY_FAILED,
                            "容器读取长度不足");
                }
                if (received.contains(index)) {
                    total += length;
                    progress.onProgress(total, Files.size(container));
                    continue;
                }
                byte[] chunk = java.util.Arrays.copyOf(buffer, length);
                String hash = sha256Hex(chunk);
                CloudApiResult<CloudBackupUpload> result = uploadWithRetry(upload, index, chunk, hash);
                if (result.isFailure()) {
                    if (cancel.isCancelled()) {
                        cancelUploadQuietly(upload.uploadId());
                        clearPending();
                        throw new BackupException(BackupException.Code.CANCELLED, "云备份已取消");
                    }
                    // 网络/服务端失败时保留上传会话与本地容器，下次备份可断点续传。
                    throw apiFailure(result.error(), "上传分块失败（保留断点，可重试）");
                }
                total += length;
                progress.onProgress(total, Files.size(container));
            }
        } catch (IOException e) {
            throw new BackupException(BackupException.Code.IO_FAILURE, "读取备份容器失败", e);
        }
    }

    private CloudApiResult<CloudBackupUpload> uploadWithRetry(CloudBackupUpload upload, int index,
                                                              byte[] chunk, String hash) {
        CloudApiResult<CloudBackupUpload> result = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            result = client.uploadBackupChunk(remoteWorkspaceId, upload.uploadId(), index, chunk, hash);
            if (result.isSuccess()) {
                return result;
            }
            CloudApiError error = result.error();
            if (error != null && error.code() == application.cloud.api.CloudApiErrorCode.NETWORK_ERROR
                    && attempt == 0) {
                try {
                    Thread.sleep(400L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return result;
                }
                continue;
            }
            return result;
        }
        return result;
    }

    private static int readChunk(InputStream input, byte[] buffer) throws IOException {
        int offset = 0;
        while (offset < buffer.length) {
            int read = input.read(buffer, offset, buffer.length - offset);
            if (read < 0) {
                break;
            }
            offset += read;
        }
        return offset;
    }

    private List<String> chunkHashes(Path container, int chunkSize, int chunkCount) {
        List<String> hashes = new ArrayList<>(chunkCount);
        try (InputStream input = Files.newInputStream(container)) {
            byte[] buffer = new byte[chunkSize];
            for (int index = 0; index < chunkCount; index++) {
                int length = readChunk(input, buffer);
                if (length <= 0) {
                    throw new BackupException(BackupException.Code.INTEGRITY_FAILED,
                            "容器分块数量与清单不一致");
                }
                hashes.add(sha256Hex(java.util.Arrays.copyOf(buffer, length)));
            }
        } catch (IOException e) {
            throw new BackupException(BackupException.Code.IO_FAILURE, "计算容器分块哈希失败", e);
        }
        return hashes;
    }

    private void cancelUploadQuietly(String uploadId) {
        try {
            client.cancelBackupUpload(remoteWorkspaceId, uploadId);
        } catch (RuntimeException ignored) {
            // 取消失败不覆盖原始错误
        }
    }

    // ------------------------------------------------------------- history

    public List<CloudBackupSummary> history() {
        requireClient();
        CloudApiResult<CloudBackupPage> page = client.listBackups(remoteWorkspaceId, 50, null);
        if (page.isFailure()) {
            throw apiFailure(page.error(), "读取云备份历史失败");
        }
        return page.value() == null ? List.of() : page.value().items();
    }

    public CloudBackupDetail detail(String backupId) {
        requireClient();
        CloudApiResult<CloudBackupDetail> detail = client.getBackup(remoteWorkspaceId, backupId);
        if (detail.isFailure()) {
            throw apiFailure(detail.error(), "读取云备份详情失败");
        }
        return detail.value();
    }

    public void deleteBackup(String backupId) {
        requireClient();
        CloudApiResult<Void> result = client.deleteBackup(remoteWorkspaceId, backupId);
        if (result.isFailure()) {
            throw apiFailure(result.error(), "删除云备份失败");
        }
    }

    public CloudBackupQuota quota() {
        requireClient();
        CloudApiResult<CloudBackupQuota> result = client.getBackupQuota(remoteWorkspaceId);
        if (result.isFailure()) {
            throw apiFailure(result.error(), "读取云备份容量失败");
        }
        return result.value();
    }

    public CloudBackupPolicy policy() {
        requireClient();
        CloudApiResult<CloudBackupPolicy> result = client.getBackupPolicy(remoteWorkspaceId);
        if (result.isFailure()) {
            throw apiFailure(result.error(), "读取保留策略失败");
        }
        return result.value();
    }

    public CloudBackupPolicy updatePolicy(CloudBackupPolicy policy) {
        requireClient();
        CloudApiResult<CloudBackupPolicy> result = client.updateBackupPolicy(remoteWorkspaceId,
                policy);
        if (result.isFailure()) {
            throw apiFailure(result.error(), "更新保留策略失败");
        }
        return result.value();
    }

    // ------------------------------------------------------------- restore

    /**
     * 下载并用恢复凭据解密/校验备份，返回恢复会话（暂存区由调用方 close 清理）。
     *
     * <p>恢复凭据错误抛 WRONG_RECOVERY_CREDENTIAL；缺 keyVersion 信封抛 KEY_UNAVAILABLE。</p>
     */
    public BackupRestoreCoordinator.RestoreSession prepareRestore(String backupId,
                                                                  String recoveryCredential,
                                                                  BackupProgressListener listener,
                                                                  CancellationToken cancellation) {
        requireClient();
        BackupProgressListener progress = listener == null ? BackupProgressListener.NOOP : listener;
        CancellationToken cancel = cancellation == null ? CancellationToken.never() : cancellation;
        CloudBackupDetail detail = detail(backupId);
        BackupKeyBundle bundle = unlockForBackup(detail.keyVersion(), recoveryCredential);
        Path staging = null;
        try {
            staging = BackupPaths.newStagingDir(dataRoot, "cloud-download");
            Path container = staging.resolve("container.fabin");
            progress.onStage(BackupStage.DOWNLOAD, "下载加密备份");
            CloudApiResult<Long> downloaded = client.downloadBackupToFile(remoteWorkspaceId,
                    backupId, container);
            if (downloaded.isFailure()) {
                throw apiFailure(downloaded.error(), "下载云备份失败");
            }
            String hash = hashFile(container);
            if (detail.contentSha256() != null && !detail.contentSha256().isBlank()
                    && !hash.equalsIgnoreCase(detail.contentSha256())) {
                throw new BackupException(BackupException.Code.INTEGRITY_FAILED,
                        "下载的容器哈希与云端清单不一致");
            }
            BackupRestoreCoordinator.RestoreSession session = restores.prepare(container, bundle,
                    dataRoot, progress, cancel);
            BackupPaths.deleteRecursivelyQuietly(staging);
            return session;
        } catch (BackupException e) {
            BackupPaths.deleteRecursivelyQuietly(staging);
            throw e;
        } catch (IOException e) {
            BackupPaths.deleteRecursivelyQuietly(staging);
            throw new BackupException(BackupException.Code.IO_FAILURE, "准备云端恢复失败", e);
        }
    }

    public LocalWorkspace restoreToNewWorkspace(BackupRestoreCoordinator.RestoreSession session,
                                                WorkspaceRegistry registry, String displayName,
                                                String accountId) {
        return restores.restoreToNewWorkspace(session, registry, displayName, accountId);
    }

    public LocalWorkspace overwriteCurrentWorkspace(
            BackupRestoreCoordinator.RestoreSession session, WorkspaceRegistry registry,
            LocalWorkspace current, Path preRestoreBackup,
            BackupRestoreCoordinator.RestoreFaultInjector injector) {
        return restores.overwriteCurrentWorkspace(session, registry, current, preRestoreBackup,
                injector);
    }

    private BackupKeyBundle unlockForBackup(int keyVersion, String recoveryCredential) {
        RecoveryCredential credential;
        try {
            credential = RecoveryCredential.parse(recoveryCredential);
        } catch (RuntimeException e) {
            throw new BackupException(BackupException.Code.WRONG_RECOVERY_CREDENTIAL,
                    "恢复凭据格式或校验位不正确");
        }
        List<CloudKeyEnvelope> envelopes = activeEnvelopes();
        CloudKeyEnvelope selected = null;
        for (CloudKeyEnvelope envelope : envelopes) {
            if (envelope.keyVersion() == keyVersion
                    && KeyEnvelope.TYPE_RECOVERY.equals(envelope.envelopeType())) {
                selected = envelope;
                if (envelope.envelopeId().equals(configStore.load().recoveryEnvelopeId())) {
                    break;
                }
            }
        }
        if (selected == null) {
            throw new BackupException(BackupException.Code.KEY_UNAVAILABLE,
                    "云端没有该备份版本的恢复信封，无法解密");
        }
        try {
            KeyEnvelope crypto = toCryptoEnvelope(selected);
            return RecoveryEnvelopeCodec.unwrap(crypto, credential, crypto.workspaceId(),
                    keyVersion);
        } catch (BackupCryptoException e) {
            if (e.code() == BackupCryptoException.Code.WRONG_RECOVERY_CREDENTIAL) {
                throw new BackupException(BackupException.Code.WRONG_RECOVERY_CREDENTIAL,
                        "恢复凭据不正确，无法解密备份");
            }
            throw new BackupException(BackupException.Code.CORRUPT_CONTAINER,
                    "恢复信封损坏或版本不匹配", e);
        }
    }

    // ----------------------------------------------------------- envelopes

    private List<CloudKeyEnvelope> activeEnvelopes() {
        requireClient();
        CloudApiResult<List<CloudKeyEnvelope>> result = client.listKeyEnvelopes(remoteWorkspaceId);
        if (result.isFailure()) {
            throw apiFailure(result.error(), "读取恢复信封失败");
        }
        List<CloudKeyEnvelope> active = new ArrayList<>();
        for (CloudKeyEnvelope envelope : result.value() == null ? List.<CloudKeyEnvelope>of()
                : result.value()) {
            if (envelope.revokedAt() == null || envelope.revokedAt().isBlank()) {
                active.add(envelope);
            }
        }
        return active;
    }

    private CloudKeyEnvelope uploadEnvelope(KeyEnvelope envelope) {
        CloudKeyEnvelope request = new CloudKeyEnvelope(envelope.envelopeId(), envelope.envelopeType(),
                envelope.keyVersion(), KeyEnvelope.KDF_PBKDF2_HMAC_SHA256, envelope.iterations(),
                envelope.saltBase64(), KeyEnvelope.CIPHER_AES_256_GCM, envelope.ciphertextBase64(),
                envelope.nonceBase64(), envelope.aadBase64(), envelope.label(), "", "");
        CloudApiResult<CloudKeyEnvelope> created = client.createKeyEnvelope(remoteWorkspaceId,
                request);
        if (created.isFailure()) {
            throw apiFailure(created.error(), "上传恢复信封失败");
        }
        if (created.value() == null || created.value().envelopeId() == null
                || created.value().envelopeId().isBlank()) {
            throw new BackupException(BackupException.Code.CLOUD_UNAVAILABLE,
                    "云服务未返回恢复信封 id");
        }
        return created.value();
    }

    private KeyEnvelope toCryptoEnvelope(CloudKeyEnvelope envelope) {
        Instant created = parseInstant(envelope.createdAt());
        String originalWorkspaceId = workspaceIdFromAad(envelope.aad());
        return new KeyEnvelope(envelope.envelopeId(), originalWorkspaceId,
                envelope.envelopeType(), envelope.keyVersion(), envelope.kdf(),
                envelope.kdfIterations(), envelope.kdfSalt(), envelope.cipher(),
                envelope.nonce(), envelope.ciphertext(), envelope.aad(), envelope.label(), created);
    }

    /**
     * 信封 AAD 的第一个字段携带创建时的本地工作区 id；跨设备恢复时目标工作区 id 不同，
     * 必须从已认证的 AAD 中取回原始 id 才能重建 AAD/校验。AAD 本身由 GCM tag 认证，
     * 篡改会导致解密失败，因此这里只做解析与格式校验。
     */
    private String workspaceIdFromAad(String aadBase64) {
        if (aadBase64 != null && !aadBase64.isBlank()) {
            try {
                String aad = new String(java.util.Base64.getDecoder().decode(aadBase64),
                        StandardCharsets.UTF_8);
                String[] parts = aad.split("\\|", -1);
                if (parts.length >= 2 && "FA-BACKUP-ENVELOPE/1".equals(parts[0])
                        && parts[1].matches("[A-Za-z0-9_-]{3,100}")) {
                    return parts[1];
                }
            } catch (RuntimeException ignored) {
                // 格式异常交给 unwrap 的 AAD/解密失败路径
            }
        }
        return workspace.id();
    }

    private static Instant parseInstant(String text) {
        try {
            return text == null || text.isBlank() ? Instant.now() : Instant.parse(text);
        } catch (RuntimeException e) {
            return Instant.now();
        }
    }

    // --------------------------------------------------------------- keys

    public boolean keyInitialized() {
        try {
            return keyStore.hasKey();
        } catch (RuntimeException e) {
            return false;
        }
    }

    public int currentKeyVersion() {
        try {
            return keyStore.currentKeyVersion();
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private BackupKeyBundle ensureKey() {
        try {
            return keyStore.hasKey() ? keyStore.current() : keyStore.initialize();
        } catch (BackupCryptoException e) {
            throw new BackupException(BackupException.Code.KEY_UNAVAILABLE,
                    "本地备份密钥不可用（Windows DPAPI）", e);
        }
    }

    private BackupKeyBundle rotateKey() {
        try {
            return keyStore.rotate();
        } catch (BackupCryptoException e) {
            throw new BackupException(BackupException.Code.KEY_UNAVAILABLE, "轮换备份密钥失败", e);
        }
    }

    // ------------------------------------------------------------- helpers

    private void requireClient() {
        if (client == null) {
            throw new BackupException(BackupException.Code.NOT_CONFIGURED, "云服务未配置");
        }
        if (remoteWorkspaceId == null) {
            throw new BackupException(BackupException.Code.NOT_BOUND, "当前工作区未绑定云端工作区");
        }
    }

    private void requireEntitlement() {
        requireClient();
        CloudApiResult<List<CloudEntitlement>> result = client.listEntitlements(remoteWorkspaceId);
        if (result.isFailure()) {
            throw apiFailure(result.error(), "读取云备份权益失败");
        }
        boolean active = false;
        for (CloudEntitlement item : result.value() == null ? List.<CloudEntitlement>of()
                : result.value()) {
            if ("cloud_backup".equals(item.feature()) && "ACTIVE".equals(item.status())) {
                active = true;
                break;
            }
        }
        if (!active) {
            throw new BackupException(BackupException.Code.ENTITLEMENT_REQUIRED,
                    "当前工作区未开通云备份权益");
        }
    }

    private BackupException apiFailure(CloudApiError error, String action) {
        if (error == null) {
            return new BackupException(BackupException.Code.CLOUD_UNAVAILABLE, action);
        }
        String problem = error.problemCode() == null ? "" : error.problemCode();
        BackupException.Code code = switch (problem) {
            case "entitlement_required" -> BackupException.Code.ENTITLEMENT_REQUIRED;
            case "quota_exceeded" -> BackupException.Code.QUOTA_EXCEEDED;
            case "device_not_active" -> BackupException.Code.DEVICE_REVOKED;
            case "backup_conflict", "chunk_conflict", "envelope_in_use", "upload_closed",
                 "checksum_mismatch" -> BackupException.Code.CLOUD_CONFLICT;
            case "upload_incomplete" -> BackupException.Code.UPLOAD_INCOMPLETE;
            case "upload_expired", "upload_not_found", "backup_not_found" ->
                    BackupException.Code.CLOUD_CONFLICT;
            default -> switch (error.code()) {
                case UNAUTHORIZED -> BackupException.Code.NOT_SIGNED_IN;
                case FORBIDDEN -> BackupException.Code.CLOUD_UNAVAILABLE;
                default -> BackupException.Code.CLOUD_UNAVAILABLE;
            };
        };
        String detail = error.message() == null || error.message().isBlank()
                ? error.code().name() : error.message();
        return new BackupException(code, action + "：" + detail);
    }

    private static String problemCode(CloudApiError error) {
        if (error == null) {
            return "UNKNOWN";
        }
        return error.problemCode() == null ? error.code().name() : error.problemCode();
    }

    public String remoteWorkspaceId() {
        return remoteWorkspaceId;
    }

    public LocalWorkspace workspace() {
        return workspace;
    }

    /** 本地 backupId 形如 bk-<uuid>；服务端 clientBackupId 要求 UUID，保持同一映射以支持幂等。 */
    private static String toClientBackupUuid(String backupId) {
        String value = backupId == null ? "" : backupId.trim();
        if (value.startsWith("bk-")) {
            value = value.substring(3);
        }
        try {
            return java.util.UUID.fromString(value).toString();
        } catch (IllegalArgumentException e) {
            return java.util.UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8))
                    .toString();
        }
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

    private static String hashFile(Path file) {
        return BackupIntegrityVerifier.hashFile(file);
    }

    @Override
    public void close() {
        // 无常驻密钥句柄；DPAPI worker 由 WindowsDpapiKeyProtector 的生命周期管理。
    }
}

