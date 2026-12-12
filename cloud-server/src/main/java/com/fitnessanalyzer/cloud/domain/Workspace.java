package com.fitnessanalyzer.cloud.domain;

import java.time.Instant;
import java.util.UUID;

/** Cloud workspace binding owned by an FA account. */
public record Workspace(
        UUID id,
        String clientWorkspaceId,
        UUID ownerAccountId,
        String displayName,
        int schemaVersion,
        String state,
        String role,
        Instant createdAt,
        Instant updatedAt,
        Instant deletedAt) {

    public boolean active() {
        return "ACTIVE".equals(state) && deletedAt == null;
    }
}
