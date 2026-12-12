package com.fitnessanalyzer.cloud.web.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * 3.5-B Lite 同步 REST 契约（camelCase，见 docs/3.5-B_Lite_同步契约.md §5）。
 *
 * <p>workspaceId 只来自路径、account 只来自 JWT、device 只来自 X-Device-Key；请求体中的
 * deviceId 只用于一致性校验（必须等于 X-Device-Key），不参与授权。payload 是不透明密文，
 * 服务端不解析。</p>
 */
public final class SyncDtos {

    private SyncDtos() {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PushRequest(
            UUID receiptId,
            UUID deviceId,
            List<RecordInput> records) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RecordInput(
            String entityType,
            String entityId,
            Integer revision,
            Boolean deleted,
            Instant clientCreatedAt,
            String payload) {
    }

    public record RecordResult(
            int index,
            String entityType,
            String entityId,
            int revision,
            long serverSeq,
            String outcome,
            String sha256) {
    }

    public record PushResponse(
            UUID receiptId,
            int accepted,
            int duplicates,
            int conflicts,
            long serverMaxSeq,
            List<RecordResult> records) {
    }

    public record RecordView(
            long serverSeq,
            String entityType,
            String entityId,
            int revision,
            boolean deleted,
            UUID originDeviceId,
            Instant clientCreatedAt,
            String payload,
            String sha256,
            Instant storedAt) {
    }

    public record ChangesResponse(
            List<RecordView> records,
            long nextSeq,
            boolean hasMore,
            long serverMaxSeq) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AckRequest(Long cursor) {
    }

    public record AckResponse(long acknowledgedCursor, Instant lastSyncAt) {
    }

    public record StateResponse(UUID deviceId, long lastAckSeq, Instant lastSyncAt,
            long serverMaxSeq) {
    }
}
