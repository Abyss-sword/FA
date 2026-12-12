package com.fitnessanalyzer.cloud.domain;

import java.time.Instant;
import java.util.UUID;

/** Stored response of an idempotent push, replayed for a matching request hash. */
public record SyncReceipt(
        UUID workspaceId,
        UUID deviceId,
        UUID receiptId,
        String requestSha256,
        String responseJson,
        Instant createdAt) {
}
