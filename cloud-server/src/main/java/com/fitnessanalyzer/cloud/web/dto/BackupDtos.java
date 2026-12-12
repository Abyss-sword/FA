package com.fitnessanalyzer.cloud.web.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 3.5-A 加密云备份 REST 契约（camelCase）。
 *
 * <p>请求体中的 workspaceId/accountId/role 等身份字段不参与授权：工作区只来自路径，
 * 账号只来自 JWT，资源归属由 service 层按 workspace_id + 资源 id 双重限定。</p>
 */
public final class BackupDtos {

    private BackupDtos() {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CreateUploadRequest(
            @NotNull(message = "clientBackupId is required") UUID clientBackupId,
            @NotNull(message = "manifest is required") ManifestInput manifest) {
    }

    /**
     * 客户端提交的备份清单。scope 在 service 层按白名单严格校验（未知键、非 boolean、
     * 全 false 都会被拒绝）；服务端只持久化重建后的公开清单。
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ManifestInput(
            String containerFormat,
            String cipherSuite,
            Integer schemaVersion,
            Integer keyVersion,
            Integer chunkSize,
            Integer chunkCount,
            Long plaintextBytes,
            Long ciphertextBytes,
            String contentSha256,
            Map<String, Object> scope,
            Instant createdAt,
            String deviceLabel) {
    }

    public record UploadProgressResponse(
            UUID uploadId,
            UUID backupId,
            String state,
            int chunkSize,
            int expectedChunks,
            List<Integer> receivedChunks,
            long bytesReceived,
            Instant expiresAt,
            long revision) {
    }

    public record ChunkUploadResponse(
            UUID uploadId,
            UUID backupId,
            int chunkIndex,
            String sha256,
            int ciphertextBytes,
            long bytesReceived,
            List<Integer> receivedChunks,
            long revision) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CommitRequest(
            @NotNull(message = "chunkHashes is required") List<String> chunkHashes,
            @NotNull(message = "contentSha256 is required") String contentSha256) {
    }

    public record BackupSummary(
            UUID backupId,
            String state,
            Instant createdAt,
            Instant committedAt,
            Integer schemaVersion,
            Map<String, Boolean> scope,
            Integer keyVersion,
            Integer chunkCount,
            Long plaintextBytes,
            Long ciphertextBytes,
            String deviceLabel,
            Instant retentionExpiresAt) {
    }

    public record BackupListResponse(List<BackupSummary> items, String nextCursor) {
    }

    public record BackupDetail(
            UUID backupId,
            String state,
            Instant createdAt,
            Instant committedAt,
            Integer schemaVersion,
            Map<String, Boolean> scope,
            Integer keyVersion,
            Integer chunkCount,
            Long plaintextBytes,
            Long ciphertextBytes,
            String contentSha256,
            String containerFormat,
            String cipherSuite,
            Integer chunkSize,
            String deviceLabel,
            Instant retentionExpiresAt,
            JsonNode manifest) {
    }

    public record CommitQuota(long usedBytes, long quotaBytes, long backupCount) {
    }

    public record CommitResponse(BackupDetail backup, CommitQuota quota) {
    }

    public record QuotaResponse(
            long usedBytes,
            long quotaBytes,
            long remainingBytes,
            long backupCount,
            int maxVersions,
            long maxBytes,
            int keepDays) {
    }

    public record PolicyResponse(int maxVersions, long maxBytes, int keepDays) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record UpdatePolicyRequest(
            @NotNull(message = "maxVersions is required")
            @Min(value = 1, message = "maxVersions must be at least 1")
            @Max(value = 200, message = "maxVersions must be at most 200")
            Integer maxVersions,
            @NotNull(message = "keepDays is required")
            @Min(value = 1, message = "keepDays must be at least 1")
            @Max(value = 3650, message = "keepDays must be at most 3650")
            Integer keepDays,
            @NotNull(message = "maxBytes is required")
            @Min(value = 1, message = "maxBytes must be positive")
            Long maxBytes) {
    }

    public record KeyEnvelopeResponse(
            UUID envelopeId,
            String envelopeType,
            Integer keyVersion,
            String kdf,
            Integer kdfIterations,
            String kdfSalt,
            String cipher,
            String ciphertext,
            String nonce,
            String aad,
            String label,
            Instant createdAt,
            Instant revokedAt) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CreateKeyEnvelopeRequest(
            String envelopeId,
            @NotNull(message = "envelopeType is required") String envelopeType,
            @NotNull(message = "keyVersion is required") Integer keyVersion,
            @NotNull(message = "kdf is required") String kdf,
            @NotNull(message = "kdfIterations is required") Integer kdfIterations,
            @NotNull(message = "kdfSalt is required") String kdfSalt,
            @NotNull(message = "cipher is required") String cipher,
            @NotNull(message = "ciphertext is required") String ciphertext,
            @NotNull(message = "nonce is required") String nonce,
            String aad,
            String label) {
    }

    public record KeyEnvelopeList(List<KeyEnvelopeResponse> items) {
    }
}
