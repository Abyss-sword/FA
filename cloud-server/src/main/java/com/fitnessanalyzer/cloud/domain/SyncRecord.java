package com.fitnessanalyzer.cloud.domain;

import java.time.Instant;
import java.util.UUID;

/** One opaque encrypted sync record. The server never parses {@code payload}. */
public record SyncRecord(
        UUID id,
        UUID workspaceId,
        String entityType,
        String entityId,
        int revision,
        boolean deleted,
        UUID originDeviceId,
        Instant clientCreatedAt,
        String payload,
        String contentSha256,
        long serverSeq,
        Instant storedAt) {
}
