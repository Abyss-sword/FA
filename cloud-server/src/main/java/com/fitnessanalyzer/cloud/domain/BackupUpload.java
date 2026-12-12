package com.fitnessanalyzer.cloud.domain;

import java.time.Instant;
import java.util.UUID;

/** 可恢复的分块上传会话；{@code expiresAt} 之后由清理任务标记 EXPIRED。 */
public record BackupUpload(
        UUID id,
        UUID backupId,
        UUID workspaceId,
        UUID accountId,
        UUID deviceId,
        String state,
        int expectedChunks,
        int chunkSize,
        long bytesReceived,
        Instant expiresAt,
        long revision,
        Instant createdAt,
        Instant updatedAt) {
}
