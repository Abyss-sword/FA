package com.fitnessanalyzer.cloud.domain;

import java.time.Instant;
import java.util.UUID;

/** Feature entitlement scoped to a workspace (MVP) or an account. */
public record Entitlement(
        UUID id,
        UUID workspaceId,
        String feature,
        String status,
        String source,
        Instant createdAt,
        Instant updatedAt) {
}
