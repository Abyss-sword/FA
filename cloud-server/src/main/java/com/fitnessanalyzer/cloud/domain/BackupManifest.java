package com.fitnessanalyzer.cloud.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * 一次加密备份的服务器元数据。{@code publicManifest} 是服务端从已校验字段重建的
 * 公开清单 JSON，绝不直接保存客户端提交的任意内容；{@code scopeSummary} 是脱敏的
 * 数据范围布尔摘要。
 */
public record BackupManifest(
        UUID id,
        UUID workspaceId,
        UUID createdByAccountId,
        UUID deviceId,
        UUID clientBackupId,
        String state,
        String containerFormat,
        String cipherSuite,
        Integer schemaVersion,
        String scopeSummary,
        Integer keyVersion,
        Integer chunkSize,
        Integer chunkCount,
        Long plaintextBytes,
        Long ciphertextBytes,
        String contentSha256,
        String publicManifest,
        Instant createdAt,
        Instant committedAt,
        Instant deletedAt,
        Instant retentionExpiresAt) {
}
