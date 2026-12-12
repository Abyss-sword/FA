package com.fitnessanalyzer.cloud.domain;

import java.time.Instant;
import java.util.UUID;

/** 已写入对象存储的一个密文分块；{@code objectKey} 是服务端生成的相对路径。 */
public record BackupObject(
        UUID id,
        UUID backupId,
        int chunkIndex,
        String objectKey,
        String sha256,
        int ciphertextBytes,
        Instant createdAt) {
}
