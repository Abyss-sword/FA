package com.fitnessanalyzer.cloud.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * 异步删除任务。{@code objectKey} 为空表示删除该备份的全部对象；
 * {@code nextRetryAt} 同时充当 RUNNING 任务的租约到期时间，避免进程中断后永久卡住。
 */
public record BackupDeletionTask(
        UUID id,
        UUID backupId,
        UUID workspaceId,
        String objectKey,
        String reason,
        String state,
        int attempts,
        Instant nextRetryAt,
        String lastError,
        Instant createdAt,
        Instant completedAt) {
}
