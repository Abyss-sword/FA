package com.fitnessanalyzer.cloud.domain;

import java.time.Instant;
import java.util.UUID;

/** 工作区密文存储配额；{@code usedBytes} 只统计已提交（COMMITTED/DELETING）的密文对象。 */
public record BackupQuota(
        UUID workspaceId,
        long usedBytes,
        long quotaBytes,
        long revision,
        Instant updatedAt) {
}
