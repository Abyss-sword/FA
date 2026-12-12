package com.fitnessanalyzer.cloud.domain;

import java.time.Instant;
import java.util.UUID;

/** Append-only audit event with sanitized detail JSON. */
public record AuditEvent(
        UUID id,
        UUID actorAccountId,
        String action,
        String resourceType,
        String resourceId,
        UUID workspaceId,
        String outcome,
        String requestId,
        String detail,
        Instant createdAt) {
}
