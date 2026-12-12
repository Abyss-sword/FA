package com.fitnessanalyzer.cloud.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fitnessanalyzer.cloud.domain.Account;
import com.fitnessanalyzer.cloud.domain.SyncDeviceState;
import com.fitnessanalyzer.cloud.domain.SyncReceipt;
import com.fitnessanalyzer.cloud.domain.SyncRecord;
import com.fitnessanalyzer.cloud.repository.SyncDeviceStateRepository;
import com.fitnessanalyzer.cloud.repository.SyncReceiptRepository;
import com.fitnessanalyzer.cloud.repository.SyncRecordRepository;
import com.fitnessanalyzer.cloud.repository.SyncRecordRepository.EntityVersion;
import com.fitnessanalyzer.cloud.sync.SyncProperties;
import com.fitnessanalyzer.cloud.sync.SyncRateLimiter;
import com.fitnessanalyzer.cloud.web.ApiException;
import com.fitnessanalyzer.cloud.web.dto.SyncDtos.AckResponse;
import com.fitnessanalyzer.cloud.web.dto.SyncDtos.ChangesResponse;
import com.fitnessanalyzer.cloud.web.dto.SyncDtos.PushRequest;
import com.fitnessanalyzer.cloud.web.dto.SyncDtos.PushResponse;
import com.fitnessanalyzer.cloud.web.dto.SyncDtos.RecordInput;
import com.fitnessanalyzer.cloud.web.dto.SyncDtos.RecordResult;
import com.fitnessanalyzer.cloud.web.dto.SyncDtos.RecordView;
import com.fitnessanalyzer.cloud.web.dto.SyncDtos.StateResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 3.5-B Lite 同步服务：push / changes / ack / state。
 *
 * <p>授权链：开关（默认关闭）→ X-Device-Key 与请求 deviceId 一致 → workspace OWNER
 * membership。payload 被视为不透明密文；服务端只保存 payload 的 SHA-256 与必要版本元数据。
 * 相同 entity+revision 不同内容按契约同时保留（CONFLICT），从不静默覆盖。</p>
 */
@Service
public class SyncService {

    private static final Logger log = LoggerFactory.getLogger(SyncService.class);
    private static final Set<String> ENTITY_TYPES =
            Set.of("SCHEDULE", "SESSION", "KEY_ENVELOPE", "SYNC_CONFLICT");
    private static final int MAX_ENTITY_ID_LENGTH = 200;
    private static final int MAX_REVISION = 1_000_000;
    private static final String OUTCOME_STORED = "STORED";
    private static final String OUTCOME_DUPLICATE = "DUPLICATE";
    private static final String OUTCOME_CONFLICT = "CONFLICT";

    private final SyncProperties properties;
    private final SyncRateLimiter rateLimiter;
    private final WorkspaceService workspaceService;
    private final SyncRecordRepository records;
    private final SyncReceiptRepository receipts;
    private final SyncDeviceStateRepository states;
    private final AuditService auditService;
    private final ObjectMapper objectMapper;

    public SyncService(SyncProperties properties, SyncRateLimiter rateLimiter,
            WorkspaceService workspaceService, SyncRecordRepository records,
            SyncReceiptRepository receipts, SyncDeviceStateRepository states,
            AuditService auditService, ObjectMapper objectMapper) {
        this.properties = properties;
        this.rateLimiter = rateLimiter;
        this.workspaceService = workspaceService;
        this.records = records;
        this.receipts = receipts;
        this.states = states;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
    }

    // ------------------------------------------------------------------ push

    @Transactional
    public PushResponse push(Account account, UUID workspaceId, String deviceKey,
            PushRequest request) {
        requireEnabled();
        UUID deviceId = requireDevice(deviceKey);
        rateLimiter.check(rateKey(workspaceId, deviceId));
        workspaceService.requireOwner(account, workspaceId);
        ValidatedPush input = validatePush(request, deviceId);
        String requestSha256 = requestSha256(input);

        // 同一 receipt 的并发请求先串行化，再读取已有响应。
        records.lock("sync-receipt|" + workspaceId + "|" + deviceId + "|" + input.receiptId());
        Optional<SyncReceipt> stored = receipts.find(workspaceId, deviceId, input.receiptId());
        if (stored.isPresent()) {
            if (!stored.get().requestSha256().equals(requestSha256)) {
                throw ApiException.receiptMismatch();
            }
            return readStoredResponse(stored.get());
        }

        // 同一 (entityType, entityId, revision) 的并发 push 按确定顺序串行化，避免死锁。
        input.records().stream()
                .map(record -> "sync-entity|" + workspaceId + "|" + record.entityType() + "|"
                        + record.entityId() + "|" + record.revision())
                .distinct()
                .sorted()
                .forEach(records::lock);

        List<RecordResult> results = new ArrayList<>(input.records().size());
        int storedCount = 0;
        int duplicateCount = 0;
        int conflictCount = 0;
        long storedPayloadBytes = 0L;

        for (ValidatedRecord record : input.records()) {
            List<EntityVersion> versions = records.findVersions(workspaceId,
                    record.entityType(), record.entityId(), record.revision());
            Optional<EntityVersion> sameContent = versions.stream()
                    .filter(version -> version.contentSha256().equals(record.sha256()))
                    .findFirst();

            String outcome;
            long serverSeq;
            if (sameContent.isPresent()) {
                outcome = OUTCOME_DUPLICATE;
                serverSeq = sameContent.get().serverSeq();
                duplicateCount++;
            } else {
                boolean conflict = !versions.isEmpty();
                Optional<Long> inserted = records.insert(UUID.randomUUID(), workspaceId,
                        record.entityType(), record.entityId(), record.revision(), record.deleted(),
                        deviceId, record.clientCreatedAt(), record.payload(), record.sha256());
                if (inserted.isPresent()) {
                    serverSeq = inserted.get();
                    outcome = conflict ? OUTCOME_CONFLICT : OUTCOME_STORED;
                    if (conflict) {
                        conflictCount++;
                    } else {
                        storedCount++;
                    }
                    storedPayloadBytes += record.payload()
                            .getBytes(StandardCharsets.UTF_8).length;
                } else {
                    // 防御性兜底：唯一键竞争（正常被 advisory lock 阻止）视为重复。
                    serverSeq = records.findSeqByContent(workspaceId, record.entityType(),
                                    record.entityId(), record.revision(), record.sha256())
                            .orElseThrow(() -> new IllegalStateException(
                                    "sync record disappeared after a unique-key conflict"));
                    outcome = OUTCOME_DUPLICATE;
                    duplicateCount++;
                }
            }
            results.add(new RecordResult(record.index(), record.entityType(), record.entityId(),
                    record.revision(), serverSeq, outcome, record.sha256()));
        }

        long serverMaxSeq = records.maxServerSeq(workspaceId);
        PushResponse response = new PushResponse(input.receiptId(), storedCount, duplicateCount,
                conflictCount, serverMaxSeq, List.copyOf(results));
        boolean receiptInserted;
        try {
            receiptInserted = receipts.insert(new SyncReceipt(workspaceId, deviceId,
                    input.receiptId(), requestSha256, writeJson(response), Instant.now()));
        } catch (RuntimeException failure) {
            // The receipt is committed with the records; never leave a half-applied push.
            log.error("unable to persist sync receipt workspace={} device={}", workspaceId,
                    deviceId, failure);
            throw failure;
        }
        if (!receiptInserted) {
            Optional<SyncReceipt> raced = receipts.find(workspaceId, deviceId, input.receiptId());
            if (raced.isPresent() && raced.get().requestSha256().equals(requestSha256)) {
                return readStoredResponse(raced.get());
            }
            throw ApiException.receiptMismatch();
        }
        if (storedCount + conflictCount > 0) {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("records", input.records().size());
            detail.put("stored", storedCount);
            detail.put("duplicates", duplicateCount);
            detail.put("conflicts", conflictCount);
            // Lite 不按 payload 计费：仅审计实际新增的密文字节量（契约 §4）。
            detail.put("payloadBytes", storedPayloadBytes);
            auditService.recordSuccess(account, "sync.push", "workspace",
                    workspaceId.toString(), workspaceId, detail);
        }
        return response;
    }

    // --------------------------------------------------------------- changes

    @Transactional(readOnly = true)
    public ChangesResponse changes(Account account, UUID workspaceId, String deviceKey,
            Long afterSeq, Integer limit) {
        requireEnabled();
        UUID deviceId = requireDevice(deviceKey);
        rateLimiter.check(rateKey(workspaceId, deviceId));
        workspaceService.requireOwner(account, workspaceId);
        long cursor = afterSeq == null ? 0L : afterSeq;
        if (cursor < 0) {
            throw ApiException.invalidCursor("afterSeq must be a non-negative integer");
        }
        int pageSize = limit == null ? properties.validatedDefaultChangesLimit() : limit;
        int maxLimit = properties.validatedMaxChangesLimit();
        if (pageSize < 1 || pageSize > maxLimit) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "validation_error",
                    "limit must be between 1 and " + maxLimit);
        }
        List<SyncRecord> rows = records.listAfter(workspaceId, cursor, pageSize + 1);
        // Read the upper bound after the page so nextSeq <= serverMaxSeq stays true even when
        // another device pushes concurrently between the two reads.
        long serverMaxSeq = records.maxServerSeq(workspaceId);
        boolean hasMore = rows.size() > pageSize;
        List<SyncRecord> page = hasMore ? rows.subList(0, pageSize) : rows;
        long nextSeq = page.isEmpty() ? cursor : page.get(page.size() - 1).serverSeq();
        List<RecordView> views = page.stream().map(SyncService::view).toList();
        return new ChangesResponse(views, nextSeq, hasMore, serverMaxSeq);
    }

    // ------------------------------------------------------------------- ack

    @Transactional
    public AckResponse ack(Account account, UUID workspaceId, String deviceKey, Long cursor) {
        requireEnabled();
        UUID deviceId = requireDevice(deviceKey);
        rateLimiter.check(rateKey(workspaceId, deviceId));
        workspaceService.requireOwner(account, workspaceId);
        if (cursor == null || cursor < 0) {
            throw ApiException.invalidCursor("cursor must be a non-negative integer");
        }
        long serverMaxSeq = records.maxServerSeq(workspaceId);
        if (cursor > serverMaxSeq) {
            throw ApiException.invalidCursor(
                    "cursor must not exceed the workspace serverMaxSeq");
        }
        Instant lastSyncAt = states.acknowledge(workspaceId, deviceId, cursor)
                .orElseThrow(() -> ApiException.invalidCursor(
                        "cursor must not decrease below the stored lastAckSeq"));
        return new AckResponse(cursor, lastSyncAt);
    }

    // ----------------------------------------------------------------- state

    @Transactional(readOnly = true)
    public StateResponse state(Account account, UUID workspaceId, String deviceKey) {
        requireEnabled();
        UUID deviceId = requireDevice(deviceKey);
        rateLimiter.check(rateKey(workspaceId, deviceId));
        workspaceService.requireOwner(account, workspaceId);
        Optional<SyncDeviceState> state = states.find(workspaceId, deviceId);
        long serverMaxSeq = records.maxServerSeq(workspaceId);
        return new StateResponse(deviceId,
                state.map(SyncDeviceState::lastAckSeq).orElse(0L),
                state.map(SyncDeviceState::lastSyncAt).orElse(null),
                serverMaxSeq);
    }

    // --------------------------------------------------------------- helpers

    private void requireEnabled() {
        if (!properties.isEnabled()) {
            throw ApiException.syncNotEnabled();
        }
    }

    /** X-Device-Key 必须是客户端稳定设备 UUID；返回规范化小写 UUID。 */
    private static UUID requireDevice(String deviceKey) {
        if (deviceKey == null || deviceKey.isBlank()) {
            throw ApiException.deviceMismatch();
        }
        try {
            UUID parsed = UUID.fromString(deviceKey.trim());
            return UUID.fromString(parsed.toString());
        } catch (IllegalArgumentException invalid) {
            throw ApiException.deviceMismatch();
        }
    }

    private ValidatedPush validatePush(PushRequest request, UUID deviceId) {
        if (request == null) {
            throw ApiException.invalidRecord("Request body is required");
        }
        if (request.receiptId() == null) {
            throw ApiException.invalidRecord("receiptId is required");
        }
        if (request.deviceId() == null) {
            throw ApiException.invalidRecord("deviceId is required");
        }
        if (!request.deviceId().equals(deviceId)) {
            throw ApiException.deviceMismatch();
        }
        if (request.records() == null || request.records().isEmpty()) {
            throw ApiException.invalidRecord("records must contain at least one record");
        }
        int maxRecords = properties.validatedMaxRecordsPerBatch();
        if (request.records().size() > maxRecords) {
            throw ApiException.tooManyRecords(
                    "A sync push may contain at most " + maxRecords + " records");
        }
        int maxPayloadChars = properties.validatedMaxPayloadChars();
        List<ValidatedRecord> validated = new ArrayList<>(request.records().size());
        for (int index = 0; index < request.records().size(); index++) {
            RecordInput record = request.records().get(index);
            if (record == null) {
                throw ApiException.invalidRecord("records[" + index + "] must not be null");
            }
            String entityType = record.entityType();
            if (entityType == null || !ENTITY_TYPES.contains(entityType)) {
                throw ApiException.invalidRecord("records[" + index
                        + "].entityType must be one of SCHEDULE, SESSION, KEY_ENVELOPE, SYNC_CONFLICT");
            }
            String entityId = record.entityId();
            if (entityId == null || entityId.isBlank()
                    || entityId.length() > MAX_ENTITY_ID_LENGTH) {
                throw ApiException.invalidRecord("records[" + index
                        + "].entityId must be 1-200 characters");
            }
            Integer revision = record.revision();
            if (revision == null || revision < 1 || revision > MAX_REVISION) {
                throw ApiException.invalidRecord("records[" + index
                        + "].revision must be between 1 and 1000000");
            }
            String payload = record.payload();
            if (payload == null) {
                throw ApiException.invalidRecord("records[" + index + "].payload is required");
            }
            if (payload.length() > maxPayloadChars) {
                throw ApiException.payloadTooLarge("records[" + index
                        + "].payload must be at most " + maxPayloadChars + " characters");
            }
            validated.add(new ValidatedRecord(index, entityType, entityId, revision,
                    Boolean.TRUE.equals(record.deleted()), record.clientCreatedAt(), payload,
                    sha256Hex(payload.getBytes(StandardCharsets.UTF_8))));
        }
        return new ValidatedPush(request.receiptId(), deviceId, validated);
    }

    private String requestSha256(ValidatedPush input) {
        StringBuilder canonical = new StringBuilder();
        append(canonical, "FA-SYNC-PUSH/1");
        append(canonical, input.receiptId().toString());
        append(canonical, input.deviceId().toString());
        append(canonical, Integer.toString(input.records().size()));
        for (ValidatedRecord record : input.records()) {
            append(canonical, Integer.toString(record.index()));
            append(canonical, record.entityType());
            append(canonical, record.entityId());
            append(canonical, Integer.toString(record.revision()));
            append(canonical, Boolean.toString(record.deleted()));
            append(canonical, record.clientCreatedAt() == null
                    ? "-" : record.clientCreatedAt().toString());
            append(canonical, record.payload());
            append(canonical, record.sha256());
        }
        return sha256Hex(canonical.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static void append(StringBuilder canonical, String value) {
        canonical.append(value.length()).append(':').append(value).append('\n');
    }

    private PushResponse readStoredResponse(SyncReceipt receipt) {
        try {
            return objectMapper.readValue(receipt.responseJson(), PushResponse.class);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("stored sync receipt is not valid JSON", failure);
        }
    }

    private String writeJson(PushResponse response) {
        try {
            return objectMapper.writeValueAsString(response);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("unable to serialize sync push response", failure);
        }
    }

    private static RecordView view(SyncRecord record) {
        return new RecordView(record.serverSeq(), record.entityType(), record.entityId(),
                record.revision(), record.deleted(), record.originDeviceId(),
                record.clientCreatedAt(), record.payload(), record.contentSha256(),
                record.storedAt());
    }

    private static String rateKey(UUID workspaceId, UUID deviceId) {
        return workspaceId + "|" + deviceId;
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 is unavailable", unavailable);
        }
    }

    private record ValidatedRecord(int index, String entityType, String entityId, int revision,
            boolean deleted, Instant clientCreatedAt, String payload, String sha256) {
    }

    private record ValidatedPush(UUID receiptId, UUID deviceId, List<ValidatedRecord> records) {
    }
}
