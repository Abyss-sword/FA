package com.fitnessanalyzer.cloud.web.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fitnessanalyzer.cloud.domain.Workspace;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.UUID;

/** Workspace request/response payloads. */
public final class WorkspaceDtos {

    private WorkspaceDtos() {
    }

    public record WorkspaceResponse(
            UUID id,
            String clientWorkspaceId,
            String displayName,
            Integer schemaVersion,
            String state,
            String role,
            Instant createdAt,
            Instant updatedAt) {

        public static WorkspaceResponse from(Workspace workspace) {
            return new WorkspaceResponse(workspace.id(), workspace.clientWorkspaceId(),
                    workspace.displayName(), workspace.schemaVersion(), workspace.state(),
                    workspace.role(), workspace.createdAt(), workspace.updatedAt());
        }
    }

    /**
     * The caller may send only these fields. ownerAccountId/accountId/role are deliberately not
     * part of the contract; if present in JSON they are ignored and the server binds the
     * workspace to the JWT account.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RegisterWorkspaceRequest(
            @NotBlank(message = "clientWorkspaceId is required")
            @Size(max = 200, message = "clientWorkspaceId must be at most 200 characters")
            @Pattern(regexp = "^[A-Za-z0-9][A-Za-z0-9._:-]{2,199}$",
                    message = "clientWorkspaceId must start with a letter or digit and contain only A-Z a-z 0-9 . _ : -")
            String clientWorkspaceId,
            @NotBlank(message = "displayName is required")
            @Size(max = 200, message = "displayName must be at most 200 characters")
            String displayName,
            @Min(value = 1, message = "schemaVersion must be at least 1")
            @Max(value = 10000, message = "schemaVersion must be at most 10000")
            Integer schemaVersion) {
    }
}
