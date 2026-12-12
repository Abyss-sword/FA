package com.fitnessanalyzer.cloud.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fitnessanalyzer.cloud.backup.BackupManifestValidator;
import com.fitnessanalyzer.cloud.backup.BackupObjectStore;
import com.fitnessanalyzer.cloud.backup.BackupProperties;
import com.fitnessanalyzer.cloud.backup.BackupStorageException;
import com.fitnessanalyzer.cloud.domain.Account;
import com.fitnessanalyzer.cloud.domain.BackupManifest;
import com.fitnessanalyzer.cloud.domain.BackupObject;
import com.fitnessanalyzer.cloud.domain.BackupQuota;
import com.fitnessanalyzer.cloud.domain.BackupRetentionPolicy;
import com.fitnessanalyzer.cloud.domain.BackupUpload;
import com.fitnessanalyzer.cloud.domain.Device;
import com.fitnessanalyzer.cloud.repository.BackupDeletionTaskRepository;
import com.fitnessanalyzer.cloud.repository.BackupManifestRepository;
import com.fitnessanalyzer.cloud.repository.BackupObjectRepository;
import com.fitnessanalyzer.cloud.repository.BackupPolicyRepository;
import com.fitnessanalyzer.cloud.repository.BackupQuotaRepository;
import com.fitnessanalyzer.cloud.repository.BackupUploadRepository;
import com.fitnessanalyzer.cloud.repository.DeviceRepository;
import com.fitnessanalyzer.cloud.web.ApiException;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.BackupDetail;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.BackupListResponse;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.BackupSummary;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.ChunkUploadResponse;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.CommitQuota;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.CommitRequest;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.CommitResponse;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.CreateUploadRequest;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.UploadProgressResponse;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 3.5-A 加密云备份核心服务（上传会话、分块、提交、历史、下载、删除）。
 *
 * <p>安全边界：</p>
 * <ul>
 *   <li>每个入口都先经过 {@link BackupAccessGuard#requireOwner}（OWNER + CLOUD_BACKUP 权益）；</li>
 *   <li>所有查询同时限定 workspace_id 与服务端解析出的资源 id；跨工作区返回 404；</li>
 *   <li>请求体只保存密文对象与服务端重建的公开清单，不保存明文或密钥；</li>
 *   <li>审计 detail 只包含 id、大小、数量、原因，不包含密文/密钥/清单内容。</li>
 * </ul>
 */
@Service
public class BackupService {

    private static final Logger log = LoggerFactory.getLogger(BackupService.class);
    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 100;
    private static final int READ_BUFFER = 16 * 1024;
    private static final TypeReference<LinkedHashMap<String, Boolean>> SCOPE_TYPE =
            new TypeReference<>() {
            };

    private final BackupAccessGuard accessGuard;
    private final BackupManifestRepository manifests;
    private final BackupUploadRepository uploads;
    private final BackupObjectRepository objects;
    private final BackupQuotaRepository quotas;
    private final BackupPolicyRepository policies;
    private final BackupDeletionTaskRepository deletionTasks;
    private final BackupObjectStore store;
    private final BackupManifestValidator validator;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;
    private final BackupProperties properties;
    private final DeviceRepository devices;
    private final TransactionTemplate transactionTemplate;

    public BackupService(BackupAccessGuard accessGuard, BackupManifestRepository manifests,
            BackupUploadRepository uploads, BackupObjectRepository objects,
            BackupQuotaRepository quotas, BackupPolicyRepository policies,
            BackupDeletionTaskRepository deletionTasks, BackupObjectStore store,
            BackupManifestValidator validator, AuditService auditService, ObjectMapper objectMapper,
            BackupProperties properties, DeviceRepository devices,
            PlatformTransactionManager transactionManager) {
        this.accessGuard = accessGuard;
        this.manifests = manifests;
        this.uploads = uploads;
        this.objects = objects;
        this.quotas = quotas;
        this.policies = policies;
        this.deletionTasks = deletionTasks;
        this.store = store;
        this.validator = validator;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.devices = devices;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    // ------------------------------------------------------------------
    // 上传会话
    // ------------------------------------------------------------------

    /** 创建或幂等返回上传会话：新建 201，已存在一致会话 200，字段冲突 409。 */
    public CreateUploadOutcome createUpload(Account account, UUID workspaceId, UUID deviceId,
            CreateUploadRequest request) {
        accessGuard.requireOwner(account, workspaceId);
        if (request == null || request.clientBackupId() == null) {
            throw ApiException.validation("clientBackupId is required");
        }
        BackupManifestValidator.ValidatedManifest manifest = validator.validate(request.manifest());
        quotas.ensure(workspaceId, properties.getDefaultQuotaBytes());
        policies.ensure(workspaceId);
        try {
            return requireOutcome(transactionTemplate.execute(status -> doCreateUpload(account,
                    workspaceId, deviceId, request.clientBackupId(), manifest)));
        } catch (DuplicateKeyException race) {
            // 并发首次创建：重新执行一次，第二次一定看到获胜行。
            return requireOutcome(transactionTemplate.execute(status -> doCreateUpload(account,
                    workspaceId, deviceId, request.clientBackupId(), manifest)));
        }
    }

    private CreateUploadOutcome doCreateUpload(Account account, UUID workspaceId, UUID deviceId,
            UUID clientBackupId, BackupManifestValidator.ValidatedManifest manifest) {
        Optional<BackupManifest> existing =
                manifests.findByWorkspaceAndClientBackupId(workspaceId, clientBackupId);
        if (existing.isPresent()) {
            BackupManifest current = existing.get();
            if (!sameKeyFields(current, manifest)) {
                throw conflict("backup_conflict",
                        "clientBackupId is already used by a backup with different manifest fields");
            }
            switch (current.state()) {
                case "COMMITTED" -> {
                    return new CreateUploadOutcome(progress(current, requireUpload(current.id())), false);
                }
                case "PENDING" -> {
                    BackupUpload upload = uploads.findByBackupId(current.id())
                            .orElseThrow(() -> conflict("backup_conflict",
                                    "backup upload session is unavailable"));
                    if (("OPEN".equals(upload.state()) && !upload.expiresAt().isBefore(Instant.now()))
                            || "COMMITTING".equals(upload.state())
                            || "COMMITTED".equals(upload.state())) {
                        return new CreateUploadOutcome(progress(current, upload), false);
                    }
                    discardUpload(current, upload);
                    manifests.deleteByIdAndWorkspace(workspaceId, current.id());
                    return createFresh(account, workspaceId, deviceId, clientBackupId, manifest);
                }
                case "ABORTED" -> {
                    manifests.deleteByIdAndWorkspace(workspaceId, current.id());
                    return createFresh(account, workspaceId, deviceId, clientBackupId, manifest);
                }
                default -> throw conflict("backup_conflict",
                        "clientBackupId belongs to a backup that can no longer be started");
            }
        }
        return createFresh(account, workspaceId, deviceId, clientBackupId, manifest);
    }

    private CreateUploadOutcome createFresh(Account account, UUID workspaceId, UUID deviceId,
            UUID clientBackupId, BackupManifestValidator.ValidatedManifest manifest) {
        UUID backupId = UUID.randomUUID();
        UUID uploadId = UUID.randomUUID();
        Instant now = Instant.now();
        Instant expiresAt = now.plus(properties.validatedUploadTtlHours(), ChronoUnit.HOURS);
        String deviceLabel = resolveDeviceLabel(workspaceId, deviceId, manifest.deviceLabel());
        String publicManifest = publicManifestJson(manifest, deviceLabel);
        String scopeJson = writeJson(manifest.scope());
        Instant createdAt = now;

        manifests.insert(new BackupManifest(backupId, workspaceId, account.id(), deviceId,
                clientBackupId, "PENDING", manifest.containerFormat(), manifest.cipherSuite(),
                manifest.schemaVersion(), scopeJson, manifest.keyVersion(), manifest.chunkSize(),
                manifest.chunkCount(), manifest.plaintextBytes(), manifest.ciphertextBytes(),
                manifest.contentSha256(), publicManifest, createdAt, null, null, null));
        uploads.insert(new BackupUpload(uploadId, backupId, workspaceId, account.id(), deviceId,
                "OPEN", manifest.chunkCount(), manifest.chunkSize(), 0L, expiresAt, 1L, now, now));
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("backupId", backupId.toString());
        detail.put("chunkCount", manifest.chunkCount());
        detail.put("plaintextBytes", manifest.plaintextBytes());
        auditService.recordSuccess(account, "backup.upload.create", "backup",
                backupId.toString(), workspaceId, detail);
        return new CreateUploadOutcome(new UploadProgressResponse(uploadId, backupId, "OPEN",
                manifest.chunkSize(), manifest.chunkCount(), List.of(), 0L, expiresAt, 1L), true);
    }

    public UploadProgressResponse uploadProgress(Account account, UUID workspaceId, UUID uploadId) {
        accessGuard.requireOwner(account, workspaceId);
        BackupUpload upload = requireUpload(uploadId, workspaceId);
        BackupManifest manifest = manifests.findByWorkspaceAndId(workspaceId, upload.backupId())
                .orElseThrow(BackupService::uploadNotFound);
        return progress(manifest, upload);
    }

    /** 写入一个密文分块；同 index 同 sha 幂等，内容不同 409。 */
    public ChunkUploadResponse uploadChunk(Account account, UUID workspaceId, UUID uploadId,
            int chunkIndex, String declaredSha256, InputStream body, long contentLength) {
        accessGuard.requireOwner(account, workspaceId);
        if (chunkIndex < 0) {
            throw ApiException.validation("chunkIndex must be zero or positive");
        }
        String declaredSha = BackupManifestValidator.normalizeSha256(declaredSha256, "X-Chunk-SHA256");
        ChunkOutcome outcome = requireChunkOutcome(transactionTemplate.execute(status ->
                doUploadChunk(account, workspaceId, uploadId, chunkIndex, declaredSha, body,
                        contentLength)));
        if (outcome.expired()) {
            throw new ApiException(HttpStatus.GONE, "upload_expired",
                    "The upload session expired; start a new upload");
        }
        return outcome.response();
    }

    private ChunkOutcome doUploadChunk(Account account, UUID workspaceId, UUID uploadId,
            int chunkIndex, String declaredSha, InputStream body, long contentLength) {
        BackupUpload upload = uploads.findByIdAndWorkspaceForUpdate(uploadId, workspaceId)
                .orElseThrow(BackupService::uploadNotFound);
        BackupManifest manifest = manifests.findByWorkspaceAndId(workspaceId, upload.backupId())
                .orElseThrow(BackupService::uploadNotFound);
        if (!"OPEN".equals(upload.state())) {
            if ("EXPIRED".equals(upload.state()) || upload.expiresAt().isBefore(Instant.now())) {
                expireUpload(upload, manifest);
                return new ChunkOutcome(true, null);
            }
            throw new ApiException(HttpStatus.CONFLICT, "upload_closed",
                    "The upload session is no longer open");
        }
        if (upload.expiresAt().isBefore(Instant.now())) {
            expireUpload(upload, manifest);
            return new ChunkOutcome(true, null);
        }
        if (chunkIndex >= upload.expectedChunks()) {
            throw ApiException.validation("chunkIndex must be less than expectedChunks");
        }
        // 传输分块：1..chunkSize 字节；最后一块允许更小。总字节在提交时统一校验。
        long maxBytes = upload.chunkSize();
        if (contentLength > maxBytes) {
            throw ApiException.validation("chunk body must not exceed chunkSize bytes");
        }
        byte[] bytes = readBounded(body, maxBytes);
        if (bytes.length == 0) {
            throw ApiException.validation("chunk body must not be empty");
        }
        String actualSha = sha256Hex(bytes);
        if (!actualSha.equals(declaredSha)) {
            throw new ApiException(HttpStatus.CONFLICT, "checksum_mismatch",
                    "X-Chunk-SHA256 does not match the received chunk bytes");
        }
        Optional<BackupObject> existing =
                objects.findByBackupIdAndChunkIndex(upload.backupId(), chunkIndex);
        if (existing.isPresent()) {
            if (!existing.get().sha256().equals(actualSha)) {
                throw new ApiException(HttpStatus.CONFLICT, "chunk_conflict",
                        "This chunk index was already uploaded with different content");
            }
            auditChunk(account, workspaceId, manifest.id(), chunkIndex, bytes.length, true);
            return new ChunkOutcome(false, chunkResponse(upload, existing.get(), true));
        }
        String objectKey = store.put(workspaceId, upload.backupId(), chunkIndex,
                new ByteArrayInputStream(bytes), maxBytes);
        BackupObject stored = new BackupObject(UUID.randomUUID(), upload.backupId(), chunkIndex,
                objectKey, actualSha, bytes.length, Instant.now());
        objects.insert(stored);
        uploads.addBytes(upload.id(), bytes.length);
        BackupUpload refreshed = uploads.findByIdAndWorkspace(uploadId, workspaceId)
                .orElseThrow(BackupService::uploadNotFound);
        auditChunk(account, workspaceId, manifest.id(), chunkIndex, bytes.length, false);
        return new ChunkOutcome(false, chunkResponse(refreshed, stored, false));
    }

    private void auditChunk(Account account, UUID workspaceId, UUID backupId, int chunkIndex,
            int ciphertextBytes, boolean idempotent) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("backupId", backupId.toString());
        detail.put("chunkIndex", chunkIndex);
        detail.put("ciphertextBytes", ciphertextBytes);
        detail.put("idempotent", idempotent);
        auditService.recordSuccess(account, "backup.chunk.upload", "backup",
                backupId.toString(), workspaceId, detail);
    }

    private void expireUpload(BackupUpload upload, BackupManifest manifest) {
        discardUploadObjects(manifest.workspaceId(), manifest.id());
        uploads.markExpired(upload.id());
        manifests.markAborted(manifest.workspaceId(), manifest.id());
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("backupId", manifest.id().toString());
        detail.put("reason", "upload_expired");
        auditService.recordSuccess(null, "backup.cleanup", "backup",
                manifest.id().toString(), manifest.workspaceId(), detail);
    }

    // ------------------------------------------------------------------
    // 提交
    // ------------------------------------------------------------------

    /** 校验分块并原子提交：配额 CAS、保留策略、审计都在同一事务内。 */
    public CommitResponse commit(Account account, UUID workspaceId, UUID uploadId,
            CommitRequest request) {
        accessGuard.requireOwner(account, workspaceId);
        BackupUpload upload = requireUpload(uploadId, workspaceId);
        BackupManifest manifest = manifests.findByWorkspaceAndId(workspaceId, upload.backupId())
                .orElseThrow(BackupService::uploadNotFound);
        if ("COMMITTED".equals(upload.state())) {
            return commitResponse(manifest, workspaceId);
        }
        rejectClosedState(upload);
        if (upload.expiresAt().isBefore(Instant.now())) {
            transactionTemplate.executeWithoutResult(status -> expireUpload(upload, manifest));
            throw new ApiException(HttpStatus.GONE, "upload_expired",
                    "The upload session expired; start a new upload");
        }
        if (request == null || request.chunkHashes() == null || request.contentSha256() == null) {
            throw ApiException.validation("chunkHashes and contentSha256 are required");
        }
        if (request.chunkHashes().size() != upload.expectedChunks()) {
            throw new ApiException(HttpStatus.CONFLICT, "upload_incomplete",
                    "chunkHashes must contain one hash per expected chunk");
        }
        List<String> chunkHashes = new ArrayList<>(request.chunkHashes().size());
        for (String hash : request.chunkHashes()) {
            chunkHashes.add(BackupManifestValidator.normalizeSha256(hash, "chunkHashes"));
        }
        String contentSha = BackupManifestValidator.normalizeSha256(request.contentSha256(),
                "contentSha256");
        if (!contentSha.equals(manifest.contentSha256())) {
            throw new ApiException(HttpStatus.CONFLICT, "checksum_mismatch",
                    "contentSha256 does not match the manifest");
        }
        List<BackupObject> storedObjects = objects.listByBackupId(manifest.id());
        if (storedObjects.size() != upload.expectedChunks()) {
            throw new ApiException(HttpStatus.CONFLICT, "upload_incomplete",
                    "Not all expected chunks have been uploaded");
        }
        long total = 0;
        for (int index = 0; index < storedObjects.size(); index++) {
            BackupObject object = storedObjects.get(index);
            if (object.chunkIndex() != index) {
                throw new ApiException(HttpStatus.CONFLICT, "upload_incomplete",
                        "Chunk indexes are not contiguous");
            }
            if (!object.sha256().equals(chunkHashes.get(index))) {
                throw new ApiException(HttpStatus.CONFLICT, "checksum_mismatch",
                        "chunkHashes[" + index + "] does not match the stored chunk");
            }
            total += object.ciphertextBytes();
        }
        if (total != manifest.ciphertextBytes()) {
            throw new ApiException(HttpStatus.CONFLICT, "checksum_mismatch",
                    "Stored ciphertext size does not match the manifest");
        }
        String actualContentSha = digestStoredContainer(workspaceId, manifest.id(), storedObjects);
        if (!actualContentSha.equals(contentSha)) {
            throw new ApiException(HttpStatus.CONFLICT, "checksum_mismatch",
                    "Concatenated container SHA-256 does not match contentSha256");
        }

        CommitResponse response = transactionTemplate.execute(status ->
                doCommit(account, workspaceId, uploadId, storageRequired(storedObjects)));
        if (response == null) {
            throw new IllegalStateException("backup commit returned no result");
        }
        return response;
    }

    private CommitResponse doCommit(Account account, UUID workspaceId, UUID uploadId, long bytes) {
        BackupUpload upload = uploads.findByIdAndWorkspaceForUpdate(uploadId, workspaceId)
                .orElseThrow(BackupService::uploadNotFound);
        BackupManifest manifest = manifests.findByIdForUpdate(workspaceId, upload.backupId())
                .orElseThrow(BackupService::uploadNotFound);
        if ("COMMITTED".equals(upload.state())) {
            return commitResponse(manifest, workspaceId);
        }
        rejectClosedState(upload);
        long storedCount = objects.listByBackupId(manifest.id()).size();
        if (storedCount != upload.expectedChunks()
                || objects.sumBytes(manifest.id()) != manifest.ciphertextBytes()) {
            throw new ApiException(HttpStatus.CONFLICT, "upload_incomplete",
                    "Backup content changed while committing; retry the commit");
        }
        quotas.ensure(workspaceId, properties.getDefaultQuotaBytes());
        if (quotas.tryConsume(workspaceId, bytes) == 0) {
            throw new ApiException(HttpStatus.CONFLICT, "quota_exceeded",
                    "Workspace backup storage quota would be exceeded");
        }
        Instant now = Instant.now();
        BackupRetentionPolicy policy = policies.find(workspaceId).orElse(defaultPolicy(workspaceId));
        Instant retentionExpiresAt = now.plus(policy.keepDays(), ChronoUnit.DAYS);
        if (manifests.markCommitted(workspaceId, manifest.id(), now, retentionExpiresAt) != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "upload_closed",
                    "The backup is no longer committable");
        }
        if (uploads.markCommitted(upload.id()) != 1) {
            throw new ApiException(HttpStatus.CONFLICT, "upload_closed",
                    "The upload session is no longer open");
        }
        int retired = applyRetention(workspaceId, manifest.id(), policy, now);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("backupId", manifest.id().toString());
        detail.put("chunkCount", manifest.chunkCount());
        detail.put("ciphertextBytes", manifest.ciphertextBytes());
        detail.put("retiredVersions", retired);
        auditService.recordSuccess(account, "backup.commit", "backup",
                manifest.id().toString(), workspaceId, detail);
        BackupManifest committed = manifests.findByWorkspaceAndId(workspaceId, manifest.id())
                .orElseThrow(BackupService::uploadNotFound);
        return commitResponse(committed, workspaceId);
    }

    private void rejectClosedState(BackupUpload upload) {
        switch (upload.state()) {
            case "OPEN", "COMMITTING" -> {
                // 继续走提交路径
            }
            case "EXPIRED" -> throw new ApiException(HttpStatus.GONE, "upload_expired",
                    "The upload session expired; start a new upload");
            default -> throw new ApiException(HttpStatus.CONFLICT, "upload_closed",
                    "The upload session is no longer open");
        }
    }

    private int applyRetention(UUID workspaceId, UUID newBackupId, BackupRetentionPolicy policy,
            Instant now) {
        List<BackupManifest> committed = manifests.listCommittedForRetention(workspaceId);
        Set<UUID> toDelete = new LinkedHashSet<>();
        for (int index = 0; index < committed.size(); index++) {
            BackupManifest candidate = committed.get(index);
            if (candidate.id().equals(newBackupId)) {
                continue;
            }
            if (index >= policy.maxVersions()) {
                toDelete.add(candidate.id());
            }
        }
        Instant keepCutoff = now.minus(policy.keepDays(), ChronoUnit.DAYS);
        for (BackupManifest candidate : committed) {
            if (!candidate.id().equals(newBackupId) && candidate.committedAt() != null
                    && candidate.committedAt().isBefore(keepCutoff)) {
                toDelete.add(candidate.id());
            }
        }
        long retainedBytes = 0;
        for (BackupManifest candidate : committed) {
            if (!toDelete.contains(candidate.id())) {
                retainedBytes += candidate.ciphertextBytes() == null ? 0L : candidate.ciphertextBytes();
            }
        }
        for (int index = committed.size() - 1; index >= 0 && retainedBytes > policy.maxBytes(); index--) {
            BackupManifest candidate = committed.get(index);
            if (candidate.id().equals(newBackupId) || toDelete.contains(candidate.id())) {
                continue;
            }
            toDelete.add(candidate.id());
            retainedBytes -= candidate.ciphertextBytes() == null ? 0L : candidate.ciphertextBytes();
        }
        int retired = 0;
        for (UUID backupId : toDelete) {
            if (manifests.markDeleting(workspaceId, backupId) > 0) {
                deletionTasks.enqueue(backupId, workspaceId, null, "RETENTION");
                retired++;
            }
        }
        return retired;
    }

    // ------------------------------------------------------------------
    // 取消 / 历史 / 详情
    // ------------------------------------------------------------------

    /** 取消上传：204，无配额影响；重复取消幂等。 */
    public void cancelUpload(Account account, UUID workspaceId, UUID uploadId) {
        accessGuard.requireOwner(account, workspaceId);
        transactionTemplate.executeWithoutResult(status -> {
            BackupUpload upload = uploads.findByIdAndWorkspaceForUpdate(uploadId, workspaceId)
                    .orElseThrow(BackupService::uploadNotFound);
            BackupManifest manifest = manifests.findByWorkspaceAndId(workspaceId, upload.backupId())
                    .orElseThrow(BackupService::uploadNotFound);
            if ("COMMITTED".equals(upload.state())) {
                throw new ApiException(HttpStatus.CONFLICT, "upload_closed",
                        "A committed upload cannot be cancelled");
            }
            if ("ABORTED".equals(upload.state()) || "EXPIRED".equals(upload.state())) {
                return;
            }
            uploads.markAborted(upload.id());
            int discarded = discardUploadObjects(workspaceId, manifest.id());
            manifests.markAborted(workspaceId, manifest.id());
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("uploadId", uploadId.toString());
            detail.put("backupId", manifest.id().toString());
            detail.put("discardedChunks", discarded);
            auditService.recordSuccess(account, "backup.upload.cancel", "backup",
                    manifest.id().toString(), workspaceId, detail);
        });
    }

    /** 仅 COMMITTED 备份可见；created_at DESC keyset 分页。 */
    public BackupListResponse list(Account account, UUID workspaceId, Integer limit, String cursor) {
        accessGuard.requireOwner(account, workspaceId);
        int effectiveLimit = limit == null ? DEFAULT_PAGE_SIZE : limit;
        if (effectiveLimit < 1 || effectiveLimit > MAX_PAGE_SIZE) {
            throw ApiException.validation("limit must be between 1 and " + MAX_PAGE_SIZE);
        }
        Cursor decoded = decodeCursor(cursor);
        List<BackupManifest> rows = manifests.listCommitted(workspaceId,
                decoded == null ? null : decoded.createdAt(), decoded == null ? null : decoded.id(),
                effectiveLimit + 1);
        boolean hasMore = rows.size() > effectiveLimit;
        List<BackupSummary> items = new ArrayList<>();
        for (int index = 0; index < Math.min(rows.size(), effectiveLimit); index++) {
            items.add(summary(rows.get(index)));
        }
        String nextCursor = hasMore ? encodeCursor(rows.get(effectiveLimit - 1)) : null;
        return new BackupListResponse(items, nextCursor);
    }

    public BackupDetail get(Account account, UUID workspaceId, UUID backupId) {
        accessGuard.requireOwner(account, workspaceId);
        return detail(requireCommitted(workspaceId, backupId));
    }

    // ------------------------------------------------------------------
    // 下载 / 删除
    // ------------------------------------------------------------------

    public BackupChunkContent openChunk(Account account, UUID workspaceId, UUID backupId,
            int chunkIndex) {
        accessGuard.requireOwner(account, workspaceId);
        BackupManifest manifest = requireCommitted(workspaceId, backupId);
        if (chunkIndex < 0) {
            throw ApiException.validation("chunkIndex must be zero or positive");
        }
        BackupObject object = objects.findByBackupIdAndChunkIndex(manifest.id(), chunkIndex)
                .orElseThrow(() -> ApiException.notFound("Chunk not found"));
        InputStream stream = store.open(workspaceId, manifest.id(), chunkIndex);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("backupId", manifest.id().toString());
        detail.put("chunkIndex", chunkIndex);
        detail.put("ciphertextBytes", object.ciphertextBytes());
        auditService.recordSuccess(account, "backup.download", "backup",
                manifest.id().toString(), workspaceId, detail);
        return new BackupChunkContent(object, stream);
    }

    /** 打开完整容器流；先校验对象清单与清单总大小，避免半途发现数据不一致。 */
    public DownloadContent openDownload(Account account, UUID workspaceId, UUID backupId) {
        accessGuard.requireOwner(account, workspaceId);
        BackupManifest manifest = requireCommitted(workspaceId, backupId);
        List<BackupObject> storedObjects = objects.listByBackupId(manifest.id());
        if (storedObjects.isEmpty() || storedObjects.size() != manifest.chunkCount()) {
            throw new BackupStorageException("backup object inventory is incomplete");
        }
        long total = 0;
        for (int index = 0; index < storedObjects.size(); index++) {
            BackupObject object = storedObjects.get(index);
            if (object.chunkIndex() != index) {
                throw new BackupStorageException("backup chunk indexes are not contiguous");
            }
            total += object.ciphertextBytes();
        }
        if (total != manifest.ciphertextBytes()) {
            throw new BackupStorageException("backup object sizes do not match the manifest");
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("backupId", manifest.id().toString());
        detail.put("chunkCount", storedObjects.size());
        detail.put("ciphertextBytes", total);
        auditService.recordSuccess(account, "backup.download", "backup",
                manifest.id().toString(), workspaceId, detail);
        return new DownloadContent(workspaceId, manifest.id(), List.copyOf(storedObjects), total);
    }

    /** 顺序拼接分块并写入响应流，避免把整个备份读入内存。 */
    public void writeDownload(DownloadContent content, OutputStream output) throws IOException {
        for (BackupObject object : content.objects()) {
            try (InputStream stream = store.open(content.workspaceId(), content.backupId(),
                    object.chunkIndex())) {
                stream.transferTo(output);
            }
        }
    }

    /** 删除备份：立即 DELETING + 异步删除任务；重复删除幂等 204。 */
    public void delete(Account account, UUID workspaceId, UUID backupId) {
        accessGuard.requireOwner(account, workspaceId);
        BackupManifest manifest = manifests.findByWorkspaceAndId(workspaceId, backupId)
                .orElseThrow(BackupService::backupNotFound);
        if ("DELETING".equals(manifest.state()) || "DELETED".equals(manifest.state())) {
            auditDelete(account, workspaceId, backupId, true);
            return;
        }
        if (!"COMMITTED".equals(manifest.state())) {
            throw backupNotFound();
        }
        Boolean transitioned = transactionTemplate.execute(status -> {
            BackupManifest locked = manifests.findByIdForUpdate(workspaceId, backupId)
                    .orElseThrow(BackupService::backupNotFound);
            if ("DELETING".equals(locked.state()) || "DELETED".equals(locked.state())) {
                return Boolean.FALSE;
            }
            if (!"COMMITTED".equals(locked.state())) {
                throw backupNotFound();
            }
            if (manifests.markDeleting(workspaceId, backupId) != 1) {
                return Boolean.FALSE;
            }
            deletionTasks.enqueue(backupId, workspaceId, null, "USER_DELETE");
            return Boolean.TRUE;
        });
        auditDelete(account, workspaceId, backupId, !Boolean.TRUE.equals(transitioned));
    }

    private void auditDelete(Account account, UUID workspaceId, UUID backupId, boolean idempotent) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("backupId", backupId.toString());
        detail.put("reason", "USER_DELETE");
        detail.put("idempotent", idempotent);
        auditService.recordSuccess(account, "backup.delete", "backup",
                backupId.toString(), workspaceId, detail);
    }

    // ------------------------------------------------------------------
    // 内部工具
    // ------------------------------------------------------------------

    private int discardUploadObjects(UUID workspaceId, UUID backupId) {
        List<BackupObject> storedObjects = objects.listByBackupId(backupId);
        for (BackupObject object : storedObjects) {
            try {
                store.delete(workspaceId, backupId, object.chunkIndex());
            } catch (RuntimeException failure) {
                log.warn("unable to delete cancelled upload object");
            }
        }
        objects.deleteByBackupReturningBytes(workspaceId, backupId);
        return storedObjects.size();
    }

    private void discardUpload(BackupManifest manifest, BackupUpload upload) {
        discardUploadObjects(manifest.workspaceId(), manifest.id());
        if ("OPEN".equals(upload.state())) {
            uploads.markExpired(upload.id());
        } else {
            uploads.markAborted(upload.id());
        }
        manifests.markAborted(manifest.workspaceId(), manifest.id());
    }

    private String digestStoredContainer(UUID workspaceId, UUID backupId,
            List<BackupObject> storedObjects) {
        MessageDigest digest = sha256();
        for (BackupObject object : storedObjects) {
            try (InputStream stream = store.open(workspaceId, backupId, object.chunkIndex())) {
                byte[] buffer = new byte[READ_BUFFER];
                int read;
                while ((read = stream.read(buffer)) != -1) {
                    digest.update(buffer, 0, read);
                }
            } catch (IOException failure) {
                throw new BackupStorageException("unable to read a stored backup chunk", failure);
            }
        }
        return hex(digest.digest());
    }

    private static long storageRequired(List<BackupObject> storedObjects) {
        long total = 0;
        for (BackupObject object : storedObjects) {
            total += object.ciphertextBytes();
        }
        return total;
    }

    private BackupUpload requireUpload(UUID uploadId, UUID workspaceId) {
        return uploads.findByIdAndWorkspace(uploadId, workspaceId)
                .orElseThrow(BackupService::uploadNotFound);
    }

    private BackupUpload requireUpload(UUID backupId) {
        return uploads.findByBackupId(backupId)
                .orElseThrow(BackupService::uploadNotFound);
    }

    private BackupManifest requireCommitted(UUID workspaceId, UUID backupId) {
        return manifests.findByWorkspaceAndId(workspaceId, backupId)
                .filter(manifest -> "COMMITTED".equals(manifest.state()))
                .orElseThrow(BackupService::backupNotFound);
    }

    private UploadProgressResponse progress(BackupManifest manifest, BackupUpload upload) {
        List<Integer> received = receivedChunks(manifest.id());
        return new UploadProgressResponse(upload.id(), manifest.id(), upload.state(),
                upload.chunkSize(), upload.expectedChunks(), received, upload.bytesReceived(),
                upload.expiresAt(), upload.revision());
    }

    private ChunkUploadResponse chunkResponse(BackupUpload upload, BackupObject object,
            boolean idempotent) {
        return new ChunkUploadResponse(upload.id(), upload.backupId(), object.chunkIndex(),
                object.sha256(), object.ciphertextBytes(), upload.bytesReceived(),
                receivedChunks(upload.backupId()), upload.revision());
    }

    private List<Integer> receivedChunks(UUID backupId) {
        return objects.listByBackupId(backupId).stream().map(BackupObject::chunkIndex).toList();
    }

    private BackupSummary summary(BackupManifest manifest) {
        return new BackupSummary(manifest.id(), manifest.state(), manifest.createdAt(),
                manifest.committedAt(), manifest.schemaVersion(), scopeOf(manifest),
                manifest.keyVersion(), manifest.chunkCount(), manifest.plaintextBytes(),
                manifest.ciphertextBytes(), deviceLabelOf(manifest),
                manifest.retentionExpiresAt());
    }

    private BackupDetail detail(BackupManifest manifest) {
        return new BackupDetail(manifest.id(), manifest.state(), manifest.createdAt(),
                manifest.committedAt(), manifest.schemaVersion(), scopeOf(manifest),
                manifest.keyVersion(), manifest.chunkCount(), manifest.plaintextBytes(),
                manifest.ciphertextBytes(), manifest.contentSha256(), manifest.containerFormat(),
                manifest.cipherSuite(), manifest.chunkSize(), deviceLabelOf(manifest),
                manifest.retentionExpiresAt(), publicManifestOf(manifest));
    }

    private CommitResponse commitResponse(BackupManifest manifest, UUID workspaceId) {
        BackupQuota quota = quotas.find(workspaceId)
                .orElse(new BackupQuota(workspaceId, 0, properties.getDefaultQuotaBytes(), 1,
                        Instant.now()));
        long backupCount = manifests.countCommitted(workspaceId);
        return new CommitResponse(detail(manifest),
                new CommitQuota(quota.usedBytes(), quota.quotaBytes(), backupCount));
    }

    private Map<String, Boolean> scopeOf(BackupManifest manifest) {
        if (manifest.scopeSummary() == null || manifest.scopeSummary().isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(manifest.scopeSummary(), SCOPE_TYPE);
        } catch (com.fasterxml.jackson.core.JsonProcessingException failure) {
            log.warn("invalid scope summary for backup id={}", manifest.id());
            return Map.of();
        }
    }

    private String deviceLabelOf(BackupManifest manifest) {
        JsonNode node = publicManifestOf(manifest);
        JsonNode label = node.get("deviceLabel");
        return label == null || label.isNull() ? "Unknown device" : label.asText();
    }

    private JsonNode publicManifestOf(BackupManifest manifest) {
        try {
            return objectMapper.readTree(manifest.publicManifest());
        } catch (com.fasterxml.jackson.core.JsonProcessingException failure) {
            throw new IllegalStateException("stored public manifest is not valid JSON", failure);
        }
    }

    private String resolveDeviceLabel(UUID workspaceId, UUID deviceId, String clientLabel) {
        if (clientLabel != null) {
            return clientLabel;
        }
        if (deviceId == null) {
            return "Unknown device";
        }
        return devices.findByIdAndWorkspace(deviceId, workspaceId)
                .map(Device::name)
                .orElse("Unknown device");
    }

    private String publicManifestJson(BackupManifestValidator.ValidatedManifest manifest,
            String deviceLabel) {
        JsonNode node = manifest.publicManifest();
        if (node instanceof ObjectNode objectNode) {
            ObjectNode copy = objectNode.deepCopy();
            copy.put("deviceLabel", deviceLabel);
            return writeJson(copy);
        }
        return writeJson(node);
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (com.fasterxml.jackson.core.JsonProcessingException failure) {
            throw new IllegalStateException("unable to serialize server-generated manifest", failure);
        }
    }

    private boolean sameKeyFields(BackupManifest manifest,
            BackupManifestValidator.ValidatedManifest candidate) {
        return manifest.containerFormat().equals(candidate.containerFormat())
                && manifest.cipherSuite().equals(candidate.cipherSuite())
                && manifest.schemaVersion() == candidate.schemaVersion()
                && manifest.keyVersion() == candidate.keyVersion()
                && manifest.chunkSize() == candidate.chunkSize()
                && manifest.chunkCount() == candidate.chunkCount()
                && manifest.plaintextBytes() == candidate.plaintextBytes()
                && manifest.ciphertextBytes() == candidate.ciphertextBytes()
                && manifest.contentSha256().equals(candidate.contentSha256())
                && scopeEquals(manifest.scopeSummary(), candidate.scope());
    }

    private boolean scopeEquals(String storedJson, Map<String, Boolean> candidate) {
        if (storedJson == null) {
            return false;
        }
        try {
            return objectMapper.readValue(storedJson, SCOPE_TYPE).equals(candidate);
        } catch (com.fasterxml.jackson.core.JsonProcessingException failure) {
            return false;
        }
    }

    private static BackupRetentionPolicy defaultPolicy(UUID workspaceId) {
        return new BackupRetentionPolicy(workspaceId, 10, 1_073_741_824L, 90, Instant.now());
    }

    private static byte[] readBounded(InputStream body, long maxBytes) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[READ_BUFFER];
            long total = 0;
            int read;
            while ((read = body.read(buffer)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw ApiException.validation(
                            "chunk body must not exceed chunkSize bytes");
                }
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        } catch (IOException failure) {
            throw new BackupStorageException("unable to read the chunk request body", failure);
        }
    }

    private static String sha256Hex(byte[] bytes) {
        MessageDigest digest = sha256();
        digest.update(bytes);
        return hex(digest.digest());
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    private static String hex(byte[] bytes) {
        return java.util.HexFormat.of().formatHex(bytes);
    }

    private static String encodeCursor(BackupManifest manifest) {
        String raw = manifest.createdAt().toString() + "|" + manifest.id();
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    private static Cursor decodeCursor(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return null;
        }
        try {
            String raw = new String(Base64.getUrlDecoder().decode(cursor.trim()),
                    StandardCharsets.UTF_8);
            int separator = raw.lastIndexOf('|');
            if (separator <= 0) {
                throw new IllegalArgumentException("cursor is malformed");
            }
            return new Cursor(Instant.parse(raw.substring(0, separator)),
                    UUID.fromString(raw.substring(separator + 1)));
        } catch (IllegalArgumentException failure) {
            throw ApiException.validation("cursor is invalid");
        }
    }

    private static ApiException backupNotFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "backup_not_found", "Backup not found");
    }

    private static ApiException uploadNotFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "upload_not_found", "Upload not found");
    }

    private static ApiException conflict(String code, String message) {
        return new ApiException(HttpStatus.CONFLICT, code, message);
    }

    private static CreateUploadOutcome requireOutcome(CreateUploadOutcome outcome) {
        if (outcome == null) {
            throw new IllegalStateException("backup upload creation returned no result");
        }
        return outcome;
    }

    private static ChunkOutcome requireChunkOutcome(ChunkOutcome outcome) {
        if (outcome == null) {
            throw new IllegalStateException("backup chunk upload returned no result");
        }
        return outcome;
    }

    public record CreateUploadOutcome(UploadProgressResponse upload, boolean created) {
    }

    public record BackupChunkContent(BackupObject object, InputStream stream) {
    }

    public record DownloadContent(UUID workspaceId, UUID backupId, List<BackupObject> objects,
            long totalBytes) {
    }

    private record ChunkOutcome(boolean expired, ChunkUploadResponse response) {
    }

    private record Cursor(Instant createdAt, UUID id) {
    }
}