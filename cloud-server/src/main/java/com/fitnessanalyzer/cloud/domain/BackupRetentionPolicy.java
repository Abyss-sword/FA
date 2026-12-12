package com.fitnessanalyzer.cloud.domain;

import java.time.Instant;
import java.util.UUID;

/** 工作区备份保留策略；新备份始终保留，旧版本在提交时按此策略标记删除。 */
public record BackupRetentionPolicy(
        UUID workspaceId,
        int maxVersions,
        long maxBytes,
        int keepDays,
        Instant updatedAt) {
}
