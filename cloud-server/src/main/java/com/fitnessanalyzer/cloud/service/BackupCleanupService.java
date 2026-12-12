package com.fitnessanalyzer.cloud.service;

import com.fitnessanalyzer.cloud.backup.BackupObjectStore;
import com.fitnessanalyzer.cloud.backup.BackupProperties;
import com.fitnessanalyzer.cloud.domain.BackupDeletionTask;
import com.fitnessanalyzer.cloud.domain.BackupManifest;
import com.fitnessanalyzer.cloud.domain.BackupObject;
import com.fitnessanalyzer.cloud.domain.BackupUpload;
import com.fitnessanalyzer.cloud.repository.BackupDeletionTaskRepository;
import com.fitnessanalyzer.cloud.repository.BackupKeyRepository;
import com.fitnessanalyzer.cloud.repository.BackupManifestRepository;
import com.fitnessanalyzer.cloud.repository.BackupObjectRepository;
import com.fitnessanalyzer.cloud.repository.BackupQuotaRepository;
import com.fitnessanalyzer.cloud.repository.BackupUploadRepository;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 备份对象的后台清理：过期上传、异步删除任务、孤立对象。
 *
 * <p>清理由定时任务异步推进，带退避重试（默认 10 次后 FAILED）；删除任务在事务内
 * 领取（FOR UPDATE SKIP LOCKED），用 {@code next_retry_at} 作为 RUNNING 租约，
 * 进程中断后可以安全重试。清理幂等：文件删除用 deleteIfExists，配额只按实际删除
 * 的对象行回退。</p>
 */
@Service
public class BackupCleanupService {

    private static final Logger log = LoggerFactory.getLogger(BackupCleanupService.class);

    private final BackupManifestRepository manifests;
    private final BackupUploadRepository uploads;
    private final BackupObjectRepository objects;
    private final BackupQuotaRepository quotas;
    private final BackupKeyRepository keys;
    private final BackupDeletionTaskRepository deletionTasks;
    private final BackupObjectStore store;
    private final AuditService auditService;
    private final BackupProperties properties;
    private final TransactionTemplate transactionTemplate;

    public BackupCleanupService(BackupManifestRepository manifests,
            BackupUploadRepository uploads, BackupObjectRepository objects,
            BackupQuotaRepository quotas, BackupKeyRepository keys,
            BackupDeletionTaskRepository deletionTasks, BackupObjectStore store,
            AuditService auditService, BackupProperties properties,
            PlatformTransactionManager transactionManager) {
        this.manifests = manifests;
        this.uploads = uploads;
        this.objects = objects;
        this.quotas = quotas;
        this.keys = keys;
        this.deletionTasks = deletionTasks;
        this.store = store;
        this.auditService = auditService;
        this.properties = properties;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    // ------------------------------------------------------------------
    // 注销联动（同步入队，异步执行）
    // ------------------------------------------------------------------

    /** 工作区解绑：全部非 DELETED 备份入队删除任务并撤销恢复信封；幂等。 */
    @Transactional
    public void enqueueForWorkspace(UUID workspaceId, String reason) {
        EnqueueStats stats = doEnqueueForWorkspace(workspaceId, reason);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("reason", reason);
        detail.put("backups", stats.backups());
        detail.put("tasksQueued", stats.tasksQueued());
        detail.put("keysRevoked", stats.keysRevoked());
        auditService.recordSuccess(null, "backup.cleanup", "workspace",
                workspaceId.toString(), workspaceId, detail);
    }

    /** 账号注销：该账号作为 owner 的所有工作区备份入队删除；幂等。 */
    @Transactional
    public void enqueueForAccount(UUID accountId, String reason) {
        List<UUID> workspaceIds = manifests.listWorkspaceIdsForOwner(accountId);
        EnqueueStats total = new EnqueueStats(0, 0, 0);
        for (UUID workspaceId : workspaceIds) {
            EnqueueStats stats = doEnqueueForWorkspace(workspaceId, reason);
            total = new EnqueueStats(total.backups() + stats.backups(),
                    total.tasksQueued() + stats.tasksQueued(),
                    total.keysRevoked() + stats.keysRevoked());
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("reason", reason);
        detail.put("workspaces", workspaceIds.size());
        detail.put("backups", total.backups());
        detail.put("tasksQueued", total.tasksQueued());
        detail.put("keysRevoked", total.keysRevoked());
        auditService.recordSuccess(null, "backup.cleanup", "account",
                accountId.toString(), null, detail);
    }

    private EnqueueStats doEnqueueForWorkspace(UUID workspaceId, String reason) {
        List<UUID> backupIds = manifests.listNonDeletedIds(workspaceId);
        int queued = 0;
        for (UUID backupId : backupIds) {
            manifests.markDeletingFromVisible(workspaceId, backupId);
            uploads.abortForBackup(backupId);
            queued += deletionTasks.enqueue(backupId, workspaceId, null, reason);
        }
        int revokedKeys = keys.revokeAllForWorkspace(workspaceId);
        return new EnqueueStats(backupIds.size(), queued, revokedKeys);
    }

    // ------------------------------------------------------------------
    // 定时清理
    // ------------------------------------------------------------------

    @Scheduled(fixedDelayString = "${fa.backup.cleanup-interval-ms:60000}",
            initialDelayString = "${fa.backup.cleanup-initial-delay-ms:30000}")
    public void runScheduledCleanup() {
        if (!properties.isCleanupEnabled()) {
            return;
        }
        try {
            cleanupExpiredUploads();
        } catch (RuntimeException failure) {
            log.warn("backup upload expiry cleanup failed ({})", failure.getClass().getSimpleName());
        }
        try {
            processDeletionTasks();
        } catch (RuntimeException failure) {
            log.warn("backup deletion task processing failed ({})",
                    failure.getClass().getSimpleName());
        }
        try {
            cleanOrphanObjects();
        } catch (RuntimeException failure) {
            log.warn("backup orphan cleanup failed ({})", failure.getClass().getSimpleName());
        }
    }

    /** 过期 OPEN 上传 → EXPIRED + 删除暂存对象；返回处理数量。 */
    public int cleanupExpiredUploads() {
        int cleaned = 0;
        for (int index = 0; index < properties.getCleanupBatchSize(); index++) {
            Boolean processed = transactionTemplate.execute(status -> expireOneUpload());
            if (!Boolean.TRUE.equals(processed)) {
                break;
            }
            cleaned++;
        }
        return cleaned;
    }

    private boolean expireOneUpload() {
        List<UUID> candidates = uploads.listExpiredOpen(1);
        if (candidates.isEmpty()) {
            return false;
        }
        BackupUpload upload = uploads.findByIdForUpdate(candidates.get(0)).orElse(null);
        if (upload == null || !"OPEN".equals(upload.state())
                || upload.expiresAt().isAfter(Instant.now())) {
            return false;
        }
        List<BackupObject> storedObjects = objects.listByBackupId(upload.backupId());
        for (BackupObject object : storedObjects) {
            try {
                store.delete(upload.workspaceId(), upload.backupId(), object.chunkIndex());
            } catch (RuntimeException failure) {
                log.warn("unable to delete an expired upload object ({})",
                        failure.getClass().getSimpleName());
            }
        }
        objects.deleteByBackupReturningBytes(upload.workspaceId(), upload.backupId());
        uploads.markExpired(upload.id());
        manifests.markAborted(upload.workspaceId(), upload.backupId());
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("backupId", upload.backupId().toString());
        detail.put("reason", "upload_expired");
        detail.put("discardedChunks", storedObjects.size());
        auditService.recordSuccess(null, "backup.cleanup", "backup",
                upload.backupId().toString(), upload.workspaceId(), detail);
        return true;
    }

    /** 处理到期删除任务；成功 = 删文件 + 删对象行 + manifest DELETED + 配额回退。 */
    public int processDeletionTasks() {
        int processed = 0;
        for (int index = 0; index < properties.getCleanupBatchSize(); index++) {
            BackupDeletionTask task = transactionTemplate.execute(status -> deletionTasks.claimNext())
                    .orElse(null);
            if (task == null) {
                break;
            }
            try {
                List<BackupObject> storedObjects = task.backupId() == null ? List.of()
                        : objects.listByBackupId(task.backupId());
                for (BackupObject object : storedObjects) {
                    store.delete(task.workspaceId(), object.backupId(), object.chunkIndex());
                }
                if (task.objectKey() != null) {
                    store.deleteByKey(task.objectKey());
                }
                transactionTemplate.executeWithoutResult(status -> completeTask(task));
                processed++;
            } catch (RuntimeException failure) {
                recordFailure(task, failure);
            }
        }
        return processed;
    }

    private void completeTask(BackupDeletionTask task) {
        long freedBytes = 0;
        if (task.backupId() != null) {
            freedBytes += objects.deleteByBackupReturningBytes(task.workspaceId(), task.backupId());
            manifests.markDeleted(task.workspaceId(), task.backupId());
        }
        if (task.objectKey() != null) {
            freedBytes += objects.deleteByObjectKeyReturningBytes(task.workspaceId(),
                    task.objectKey());
        }
        quotas.release(task.workspaceId(), freedBytes);
        deletionTasks.markDone(task.id());
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("taskId", task.id().toString());
        detail.put("reason", task.reason());
        detail.put("freedBytes", freedBytes);
        if (task.backupId() != null) {
            detail.put("backupId", task.backupId().toString());
        }
        auditService.recordSuccess(null, "backup.cleanup", "backup",
                task.backupId() == null ? task.id().toString() : task.backupId().toString(),
                task.workspaceId(), detail);
    }

    private void recordFailure(BackupDeletionTask task, RuntimeException failure) {
        int attempts = task.attempts() + 1;
        boolean exhausted = attempts >= properties.getDeletionMaxAttempts();
        String error = sanitizeError(failure);
        try {
            transactionTemplate.executeWithoutResult(status -> {
                if (exhausted) {
                    deletionTasks.markFailed(task.id(), error);
                } else {
                    long backoffSeconds = Math.min(3600L, 30L * attempts);
                    deletionTasks.markPendingRetry(task.id(),
                            Instant.now().plusSeconds(backoffSeconds), error);
                }
                Map<String, Object> detail = new LinkedHashMap<>();
                detail.put("taskId", task.id().toString());
                detail.put("reason", task.reason());
                detail.put("attempts", attempts);
                detail.put("state", exhausted ? "FAILED" : "RETRY");
                auditService.recordFailure(null, "backup.cleanup", "backup",
                        task.id().toString(), task.workspaceId(), detail);
            });
        } catch (RuntimeException nested) {
            log.warn("unable to record a backup cleanup failure ({})",
                    nested.getClass().getSimpleName());
        }
    }

    private static String sanitizeError(RuntimeException failure) {
        String message = failure.getMessage() == null ? "" : failure.getMessage();
        String combined = (failure.getClass().getSimpleName() + ": " + message)
                .replaceAll("[\\r\\n\\t]", " ");
        return combined.length() <= 300 ? combined : combined.substring(0, 300);
    }

    /** 孤立对象：存储中超过 24h 且没有任何 fa_backup_object 引用的文件/临时文件/空目录。 */
    public int cleanOrphanObjects() {
        Instant cutoff = Instant.now().minus(properties.getOrphanMaxAgeHours(), ChronoUnit.HOURS);
        List<BackupObjectStore.StoredObject> candidates = store.listOlderThan(cutoff);
        int removed = 0;
        for (BackupObjectStore.StoredObject candidate : candidates) {
            if (objects.existsByObjectKey(candidate.key())) {
                continue;
            }
            try {
                store.deleteByKey(candidate.key());
                removed++;
            } catch (RuntimeException failure) {
                log.warn("unable to delete an orphan backup object ({})",
                        failure.getClass().getSimpleName());
            }
        }
        int directories = store.deleteEmptyDirectories();
        if (removed > 0 || directories > 0) {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("reason", "orphan_cleanup");
            detail.put("filesRemoved", removed);
            detail.put("directoriesRemoved", directories);
            auditService.recordSuccess(null, "backup.cleanup", "workspace", null, null, detail);
        }
        return removed;
    }

    private record EnqueueStats(int backups, int tasksQueued, int keysRevoked) {
    }
}
