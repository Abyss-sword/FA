package com.fitnessanalyzer.cloud.web.dto;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.UUID;

/** Audit response payloads. */
public final class AuditDtos {

    private AuditDtos() {
    }

    public record AuditEventResponse(
            UUID id,
            String action,
            String resourceType,
            String resourceId,
            UUID workspaceId,
            String outcome,
            String requestId,
            JsonNode detail,
            Instant createdAt) {
    }
}
