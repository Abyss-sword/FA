package com.fitnessanalyzer.cloud.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fitnessanalyzer.cloud.domain.Account;
import com.fitnessanalyzer.cloud.sync.SyncProperties;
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
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * 3.5-B Lite 同步真实 PostgreSQL 服务层测试（不需要 Keycloak）。
 *
 * <p>数据库不可用时整类跳过（与 {@code BackupFlowDatabaseTest} 相同的 FA_CLOUD_IT 本地库
 * 模式）。覆盖 V6 迁移、push 幂等/去重/冲突保留/上限、changes 分页与 cursor、ack 单调性、
 * receipt 不匹配、开关关闭、OWNER 门禁与跨 workspace 隔离。设备撤销/跨账号的 HTTP 级
 * 403 由 {@code SyncApiIntegrationTest} 覆盖。</p>
 */
@SpringBootTest(properties = {
        "fa.sync.enabled=true",
        "fa.backup.cleanup-enabled=false",
        "fa.keycloak-admin.base-url=http://127.0.0.1:1"})
@EnabledIf("databaseAvailable")
class SyncFlowDatabaseTest {

    private static final String SESSION = "SESSION";
    private static final String SCHEDULE = "SCHEDULE";

    @Autowired
    private SyncService syncService;

    @Autowired
    private SyncProperties syncProperties;

    @Autowired
    private JdbcClient jdbc;

    static boolean databaseAvailable() {
        String url = env("FA_CLOUD_DB_URL", "jdbc:postgresql://127.0.0.1:55432/fitnessanalyzer");
        String user = env("FA_CLOUD_DB_USER", "fa");
        String password = env("FA_CLOUD_DB_PASSWORD", "fa_dev_password");
        try (Connection connection = DriverManager.getConnection(url, user, password)) {
            return connection.isValid(2);
        } catch (SQLException unavailable) {
            return false;
        }
    }

    // ------------------------------------------------------------ V6 迁移

    @Test
    void flywayV6AppliesAndConflictRowsAreBothKept() {
        Integer applied = jdbc.sql("""
                        SELECT count(*) FROM flyway_schema_history
                        WHERE version = '6' AND success
                        """)
                .query(Integer.class)
                .single();
        assertThat(applied).isEqualTo(1);

        Fixture fixture = fixture();
        UUID entityId = UUID.randomUUID();
        String firstPayload = payload("first");
        String secondPayload = payload("second");

        PushResponse first = push(fixture, UUID.randomUUID(),
                record(SESSION, entityId.toString(), 1, firstPayload));
        assertThat(first.accepted()).isEqualTo(1);
        assertThat(first.conflicts()).isZero();

        PushResponse second = push(fixture, UUID.randomUUID(),
                record(SESSION, entityId.toString(), 1, secondPayload));
        assertThat(second.accepted()).isZero();
        assertThat(second.conflicts()).isEqualTo(1);
        assertThat(second.records().get(0).outcome()).isEqualTo("CONFLICT");
        assertThat(second.records().get(0).serverSeq())
                .isGreaterThan(first.records().get(0).serverSeq());

        List<String> hashes = jdbc.sql("""
                        SELECT content_sha256 FROM fa_sync_record
                        WHERE workspace_id = :workspaceId AND entity_id = :entityId
                        ORDER BY server_seq
                        """)
                .param("workspaceId", fixture.workspaceId())
                .param("entityId", entityId.toString())
                .query(String.class)
                .list();
        assertThat(hashes).containsExactly(sha256(firstPayload), sha256(secondPayload));

        PushResponse replay = push(fixture, UUID.randomUUID(),
                record(SESSION, entityId.toString(), 1, secondPayload));
        assertThat(replay.duplicates()).isEqualTo(1);
        assertThat(recordCount(fixture.workspaceId())).isEqualTo(2);
    }

    @Test
    void acceptsContractEntityTypesTombstonesAndAuditsStoredBytes() {
        Fixture fixture = fixture();
        String envelopeId = "sync-key-v1";
        String conflictId = UUID.randomUUID().toString();
        String scheduleId = UUID.randomUUID().toString();
        String envelopePayload = payload("envelope");
        String conflictPayload = payload("conflict");
        String tombstonePayload = payload("schedule-tombstone");
        long expectedBytes = envelopePayload.getBytes(StandardCharsets.UTF_8).length
                + conflictPayload.getBytes(StandardCharsets.UTF_8).length
                + tombstonePayload.getBytes(StandardCharsets.UTF_8).length;

        PushResponse pushed = push(fixture, UUID.randomUUID(),
                record("KEY_ENVELOPE", envelopeId, 1, envelopePayload),
                record("SYNC_CONFLICT", conflictId, 1, conflictPayload),
                new RecordInput("SCHEDULE", scheduleId, 4, true,
                        Instant.parse("2026-12-07T08:00:00Z"), tombstonePayload));
        assertThat(pushed.accepted()).isEqualTo(3);
        assertThat(pushed.conflicts()).isZero();
        assertThat(pushed.records()).extracting(RecordResult::outcome)
                .containsOnly("STORED");

        ChangesResponse page = syncService.changes(fixture.account(), fixture.workspaceId(),
                fixture.deviceKey(), 0L, 100);
        assertThat(page.records()).extracting(RecordView::entityType)
                .containsExactlyInAnyOrder("KEY_ENVELOPE", "SYNC_CONFLICT", "SCHEDULE");
        RecordView tombstone = page.records().stream()
                .filter(record -> record.entityId().equals(scheduleId))
                .findFirst().orElseThrow();
        assertThat(tombstone.deleted()).isTrue();
        assertThat(tombstone.revision()).isEqualTo(4);
        assertThat(tombstone.payload()).isEqualTo(tombstonePayload);

        // 契约 §4：Lite 不做计费，但新增密文字节量必须留审计。
        String detail = jdbc.sql("""
                        SELECT detail::text FROM fa_audit_event
                        WHERE workspace_id = :workspaceId AND action = 'sync.push'
                        ORDER BY created_at DESC, id DESC
                        LIMIT 1
                        """)
                .param("workspaceId", fixture.workspaceId())
                .query(String.class)
                .single();
        // jsonb 的 ::text 输出在冒号后带空格。
        assertThat(detail).contains("\"stored\": 3")
                .contains("\"payloadBytes\": " + expectedBytes);
    }

    // ----------------------------------------------------------------- push

    @Test
    void pushStoresRecordsAndReplaysReceiptIdempotently() {
        Fixture fixture = fixture();
        UUID receiptId = UUID.randomUUID();
        String sessionId = UUID.randomUUID().toString();
        String workoutId = UUID.randomUUID().toString();
        String sessionPayload = payload("session-a");
        String schedulePayload = payload("schedule-a");
        PushRequest request = new PushRequest(receiptId, fixture.deviceId(), List.of(
                record(SESSION, sessionId, 1, sessionPayload),
                record(SCHEDULE, workoutId, 3, schedulePayload)));

        long maxBefore = syncService.state(fixture.account(), fixture.workspaceId(),
                fixture.deviceKey()).serverMaxSeq();
        assertThat(maxBefore).isZero();

        PushResponse first = syncService.push(fixture.account(), fixture.workspaceId(),
                fixture.deviceKey(), request);
        assertThat(first.receiptId()).isEqualTo(receiptId);
        assertThat(first.accepted()).isEqualTo(2);
        assertThat(first.duplicates()).isZero();
        assertThat(first.conflicts()).isZero();
        assertThat(first.records()).hasSize(2);
        assertThat(first.records().get(0).outcome()).isEqualTo("STORED");
        assertThat(first.records().get(0).sha256()).isEqualTo(sha256(sessionPayload));
        assertThat(first.records().get(1).sha256()).isEqualTo(sha256(schedulePayload));
        assertThat(first.serverMaxSeq()).isEqualTo(first.records().get(1).serverSeq());
        assertThat(first.records().get(0).serverSeq())
                .isLessThan(first.records().get(1).serverSeq());
        assertThat(recordCount(fixture.workspaceId())).isEqualTo(2);

        // 同一 receipt + 同一请求：原响应回放，不再插入。
        PushResponse replay = syncService.push(fixture.account(), fixture.workspaceId(),
                fixture.deviceKey(), request);
        assertThat(replay).isEqualTo(first);
        assertThat(recordCount(fixture.workspaceId())).isEqualTo(2);
        assertThat(receiptCount(fixture.workspaceId())).isEqualTo(1);

        // clientCreatedAt 可选：缺失时保存 NULL 并在 changes 中回放 null。
        String nullableEntityId = UUID.randomUUID().toString();
        PushResponse nullableTimestamp = push(fixture, UUID.randomUUID(),
                new RecordInput(SESSION, nullableEntityId, 1, false, null, payload("no-created-at")));
        assertThat(nullableTimestamp.accepted()).isEqualTo(1);
        ChangesResponse nullablePage = syncService.changes(fixture.account(),
                fixture.workspaceId(), fixture.deviceKey(), 0L, 100);
        assertThat(nullablePage.records().stream()
                .filter(record -> record.entityId().equals(nullableEntityId))
                .findFirst().orElseThrow().clientCreatedAt()).isNull();

        // 同一内容、新 receipt：按内容哈希去重，不新增记录。
        PushResponse duplicateReceipt = syncService.push(fixture.account(),
                fixture.workspaceId(), fixture.deviceKey(), new PushRequest(UUID.randomUUID(),
                        fixture.deviceId(), request.records()));
        assertThat(duplicateReceipt.duplicates()).isEqualTo(2);
        assertThat(duplicateReceipt.accepted()).isZero();
        assertThat(duplicateReceipt.records()).extracting(record -> record.serverSeq())
                .containsExactly(first.records().get(0).serverSeq(),
                        first.records().get(1).serverSeq());
        assertThat(recordCount(fixture.workspaceId())).isEqualTo(3);

        // X-Device-Key 大小写不敏感（UUID 语义）；deviceId 仍必须相等。
        Fixture upper = fixture();
        PushResponse upperCase = syncService.push(upper.account(), upper.workspaceId(),
                upper.deviceKey().toUpperCase(), new PushRequest(UUID.randomUUID(),
                        upper.deviceId(), List.of(record(SESSION,
                                UUID.randomUUID().toString(), 1, payload("upper")))));
        assertThat(upperCase.accepted()).isEqualTo(1);
    }

    @Test
    void pushRejectsInvalidBatchesAndLimits() {
        Fixture fixture = fixture();
        List<RecordInput> tooMany = new ArrayList<>();
        for (int index = 0; index < 101; index++) {
            tooMany.add(record(SESSION, UUID.randomUUID().toString(), 1, payload("bulk-" + index)));
        }

        assertCode(() -> syncService.push(fixture.account(), fixture.workspaceId(),
                fixture.deviceKey(), new PushRequest(UUID.randomUUID(), UUID.randomUUID(),
                        List.of(record(SESSION, UUID.randomUUID().toString(), 1,
                                payload("mismatch"))))),
                403, "device_mismatch");
        assertCode(() -> syncService.push(fixture.account(), fixture.workspaceId(),
                fixture.deviceKey(), new PushRequest(UUID.randomUUID(), fixture.deviceId(),
                        tooMany)), 400, "too_many_records");
        assertCode(() -> syncService.push(fixture.account(), fixture.workspaceId(),
                fixture.deviceKey(), new PushRequest(UUID.randomUUID(), fixture.deviceId(),
                        List.of(record(SESSION, UUID.randomUUID().toString(), 1,
                                "a".repeat(262_145))))),
                413, "payload_too_large");
        assertCode(() -> syncService.push(fixture.account(), fixture.workspaceId(),
                fixture.deviceKey(), new PushRequest(UUID.randomUUID(), fixture.deviceId(),
                        List.of(record("UNKNOWN", UUID.randomUUID().toString(), 1,
                                payload("type"))))),
                400, "invalid_record");
        assertCode(() -> syncService.push(fixture.account(), fixture.workspaceId(),
                fixture.deviceKey(), new PushRequest(UUID.randomUUID(), fixture.deviceId(),
                        List.of(record(SESSION, UUID.randomUUID().toString(), 0,
                                payload("revision"))))),
                400, "invalid_record");
        assertCode(() -> syncService.push(fixture.account(), fixture.workspaceId(),
                fixture.deviceKey(), new PushRequest(UUID.randomUUID(), fixture.deviceId(),
                        List.of(record(SESSION, UUID.randomUUID().toString(), 1, null)))),
                400, "invalid_record");
        assertCode(() -> syncService.push(fixture.account(), fixture.workspaceId(),
                fixture.deviceKey(), new PushRequest(null, fixture.deviceId(),
                        List.of(record(SESSION, UUID.randomUUID().toString(), 1,
                                payload("receipt"))))),
                400, "invalid_record");
        assertCode(() -> syncService.push(fixture.account(), fixture.workspaceId(),
                fixture.deviceKey(), new PushRequest(UUID.randomUUID(), fixture.deviceId(),
                        List.of())),
                400, "invalid_record");

        assertThat(recordCount(fixture.workspaceId())).isZero();
    }

    @Test
    void receiptMismatchReturns409AndKeepsOriginalResponse() {
        Fixture fixture = fixture();
        UUID receiptId = UUID.randomUUID();
        String entityId = UUID.randomUUID().toString();
        PushResponse first = push(fixture, receiptId, record(SESSION, entityId, 1,
                payload("original")));
        assertThat(first.accepted()).isEqualTo(1);

        assertCode(() -> syncService.push(fixture.account(), fixture.workspaceId(),
                fixture.deviceKey(), new PushRequest(receiptId, fixture.deviceId(),
                        List.of(record(SESSION, entityId, 1, payload("changed"))))),
                409, "receipt_mismatch");
        assertThat(recordCount(fixture.workspaceId())).isEqualTo(1);
        String storedResponse = jdbc.sql("""
                        SELECT response_json FROM fa_sync_receipt
                        WHERE workspace_id = :workspaceId AND device_id = :deviceId
                          AND receipt_id = :receiptId
                        """)
                .param("workspaceId", fixture.workspaceId())
                .param("deviceId", fixture.deviceId())
                .param("receiptId", receiptId)
                .query(String.class)
                .single();
        assertThat(storedResponse).contains("\"accepted\":1");
    }

    // -------------------------------------------------------------- changes

    @Test
    void changesPagesInServerSeqOrderAndRespectsCursor() {
        Fixture fixture = fixture();
        List<RecordInput> records = new ArrayList<>();
        for (int index = 0; index < 5; index++) {
            records.add(record(SESSION, UUID.randomUUID().toString(), 1, payload("page-" + index)));
        }
        PushResponse pushed = push(fixture, UUID.randomUUID(), records.toArray(RecordInput[]::new));
        assertThat(pushed.accepted()).isEqualTo(5);

        ChangesResponse first = syncService.changes(fixture.account(), fixture.workspaceId(),
                fixture.deviceKey(), 0L, 2);
        assertThat(first.records()).hasSize(2);
        assertThat(first.records().get(0).serverSeq())
                .isLessThan(first.records().get(1).serverSeq());
        assertThat(first.records().get(0).originDeviceId()).isEqualTo(fixture.deviceId());
        assertThat(first.records().get(0).sha256())
                .isEqualTo(sha256(first.records().get(0).payload()));
        assertThat(first.records().get(0).storedAt()).isNotNull();
        assertThat(first.hasMore()).isTrue();
        assertThat(first.nextSeq()).isEqualTo(first.records().get(1).serverSeq());
        assertThat(first.serverMaxSeq()).isEqualTo(pushed.serverMaxSeq());

        ChangesResponse second = syncService.changes(fixture.account(), fixture.workspaceId(),
                fixture.deviceKey(), first.nextSeq(), 2);
        assertThat(second.records()).hasSize(2);
        assertThat(second.records().get(0).serverSeq()).isGreaterThan(first.nextSeq());
        assertThat(second.hasMore()).isTrue();

        ChangesResponse third = syncService.changes(fixture.account(), fixture.workspaceId(),
                fixture.deviceKey(), second.nextSeq(), 2);
        assertThat(third.records()).hasSize(1);
        assertThat(third.hasMore()).isFalse();
        assertThat(third.nextSeq()).isEqualTo(third.records().get(0).serverSeq());
        assertThat(third.serverMaxSeq()).isEqualTo(pushed.serverMaxSeq());

        ChangesResponse empty = syncService.changes(fixture.account(), fixture.workspaceId(),
                fixture.deviceKey(), third.nextSeq(), 100);
        assertThat(empty.records()).isEmpty();
        assertThat(empty.hasMore()).isFalse();
        assertThat(empty.nextSeq()).isEqualTo(third.nextSeq());
        assertThat(empty.serverMaxSeq()).isEqualTo(pushed.serverMaxSeq());

        assertCode(() -> syncService.changes(fixture.account(), fixture.workspaceId(),
                fixture.deviceKey(), -1L, 10), 400, "invalid_cursor");
        assertCode(() -> syncService.changes(fixture.account(), fixture.workspaceId(),
                fixture.deviceKey(), 0L, 0), 400, "validation_error");
        assertCode(() -> syncService.changes(fixture.account(), fixture.workspaceId(),
                fixture.deviceKey(), 0L, 501), 400, "validation_error");

        ChangesResponse defaultPage = syncService.changes(fixture.account(),
                fixture.workspaceId(), fixture.deviceKey(), 0L, null);
        assertThat(defaultPage.records()).hasSize(5);
        assertThat(defaultPage.hasMore()).isFalse();
    }

    // ------------------------------------------------------------------ ack

    @Test
    void ackIsMonotonicAndBoundedByServerMaxSeq() {
        Fixture fixture = fixture();
        PushResponse pushed = push(fixture, UUID.randomUUID(),
                record(SESSION, UUID.randomUUID().toString(), 1, payload("ack")),
                record(SESSION, UUID.randomUUID().toString(), 1, payload("ack-2")));
        long max = pushed.serverMaxSeq();

        StateResponse initial = syncService.state(fixture.account(), fixture.workspaceId(),
                fixture.deviceKey());
        assertThat(initial.deviceId()).isEqualTo(fixture.deviceId());
        assertThat(initial.lastAckSeq()).isZero();
        assertThat(initial.lastSyncAt()).isNull();
        assertThat(initial.serverMaxSeq()).isEqualTo(max);

        assertCode(() -> syncService.ack(fixture.account(), fixture.workspaceId(),
                fixture.deviceKey(), max + 1), 400, "invalid_cursor");
        AckResponse acked = syncService.ack(fixture.account(), fixture.workspaceId(),
                fixture.deviceKey(), max);
        assertThat(acked.acknowledgedCursor()).isEqualTo(max);
        assertThat(acked.lastSyncAt()).isNotNull();

        StateResponse afterAck = syncService.state(fixture.account(), fixture.workspaceId(),
                fixture.deviceKey());
        assertThat(afterAck.lastAckSeq()).isEqualTo(max);
        assertThat(afterAck.lastSyncAt()).isEqualTo(acked.lastSyncAt());

        assertCode(() -> syncService.ack(fixture.account(), fixture.workspaceId(),
                fixture.deviceKey(), max - 1), 400, "invalid_cursor");
        AckResponse repeated = syncService.ack(fixture.account(), fixture.workspaceId(),
                fixture.deviceKey(), max);
        assertThat(repeated.acknowledgedCursor()).isEqualTo(max);

        PushResponse more = push(fixture, UUID.randomUUID(),
                record(SESSION, UUID.randomUUID().toString(), 1, payload("ack-3")));
        long newMax = more.serverMaxSeq();
        assertThat(newMax).isGreaterThan(max);
        assertCode(() -> syncService.ack(fixture.account(), fixture.workspaceId(),
                fixture.deviceKey(), newMax + 1), 400, "invalid_cursor");
        AckResponse advanced = syncService.ack(fixture.account(), fixture.workspaceId(),
                fixture.deviceKey(), newMax);
        assertThat(advanced.acknowledgedCursor()).isEqualTo(newMax);

        // 空 workspace 的 serverMaxSeq = 0；cursor 0 合法，1 越界。
        Fixture empty = fixture();
        assertThat(syncService.state(empty.account(), empty.workspaceId(), empty.deviceKey())
                .serverMaxSeq()).isZero();
        assertThat(syncService.ack(empty.account(), empty.workspaceId(), empty.deviceKey(), 0L)
                .acknowledgedCursor()).isZero();
        assertCode(() -> syncService.ack(empty.account(), empty.workspaceId(),
                empty.deviceKey(), 1L), 400, "invalid_cursor");
    }

    // ------------------------------------------------------ 门禁与隔离

    @Test
    void disabledSwitchRejectsEveryOperation() {
        Fixture fixture = fixture();
        push(fixture, UUID.randomUUID(),
                record(SESSION, UUID.randomUUID().toString(), 1, payload("enabled")));

        syncProperties.setEnabled(false);
        try {
            assertCode(() -> syncService.push(fixture.account(), fixture.workspaceId(),
                    fixture.deviceKey(), new PushRequest(UUID.randomUUID(), fixture.deviceId(),
                            List.of(record(SESSION, UUID.randomUUID().toString(), 1,
                                    payload("disabled"))))),
                    403, "sync_not_enabled");
            assertCode(() -> syncService.changes(fixture.account(), fixture.workspaceId(),
                    fixture.deviceKey(), 0L, 10), 403, "sync_not_enabled");
            assertCode(() -> syncService.ack(fixture.account(), fixture.workspaceId(),
                    fixture.deviceKey(), 0L), 403, "sync_not_enabled");
            assertCode(() -> syncService.state(fixture.account(), fixture.workspaceId(),
                    fixture.deviceKey()), 403, "sync_not_enabled");
            assertThat(recordCount(fixture.workspaceId())).isEqualTo(1);
        } finally {
            syncProperties.setEnabled(true);
        }
    }

    @Test
    void nonOwnerAndForeignWorkspacesCannotSync() {
        Fixture owner = fixture();
        UUID otherAccountId = insertAccount("intruder");
        Account intruder = account(otherAccountId, "intruder");
        jdbc.sql("""
                        INSERT INTO fa_workspace_membership (id, workspace_id, account_id, role, state)
                        VALUES (:id, :workspaceId, :accountId, 'MEMBER', 'ACTIVE')
                        """)
                .param("id", UUID.randomUUID())
                .param("workspaceId", owner.workspaceId())
                .param("accountId", otherAccountId)
                .update();

        assertCode(() -> syncService.push(intruder, owner.workspaceId(),
                owner.deviceKey(), new PushRequest(UUID.randomUUID(), owner.deviceId(),
                        List.of(record(SESSION, UUID.randomUUID().toString(), 1,
                                payload("intruder"))))),
                403, "forbidden");
        assertCode(() -> syncService.changes(intruder, owner.workspaceId(),
                owner.deviceKey(), 0L, 10), 403, "forbidden");
        assertThat(recordCount(owner.workspaceId())).isZero();

        // 同一账号的第二个 workspace 完全隔离：serverMaxSeq 与 changes 互不影响。
        Fixture first = fixture();
        Fixture second = fixture();
        push(first, UUID.randomUUID(),
                record(SESSION, UUID.randomUUID().toString(), 1, payload("first")));
        assertThat(syncService.state(second.account(), second.workspaceId(),
                second.deviceKey()).serverMaxSeq()).isZero();
        assertThat(syncService.changes(second.account(), second.workspaceId(),
                second.deviceKey(), 0L, 10).records()).isEmpty();
        assertCode(() -> syncService.ack(second.account(), second.workspaceId(),
                second.deviceKey(), 1L), 400, "invalid_cursor");
    }

    // -------------------------------------------------------------- helpers

    private Fixture fixture() {
        UUID accountId = insertAccount("sync");
        Account account = account(accountId, "sync-owner");
        UUID workspaceId = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO fa_workspace
                            (id, client_workspace_id, owner_account_id, display_name, schema_version,
                             state)
                        VALUES (:id, :clientId, :ownerId, 'Sync DB Workspace', 1, 'ACTIVE')
                        """)
                .param("id", workspaceId)
                .param("clientId", "it-sync-" + UUID.randomUUID())
                .param("ownerId", accountId)
                .update();
        jdbc.sql("""
                        INSERT INTO fa_workspace_membership (id, workspace_id, account_id, role, state)
                        VALUES (:id, :workspaceId, :accountId, 'OWNER', 'ACTIVE')
                        """)
                .param("id", UUID.randomUUID())
                .param("workspaceId", workspaceId)
                .param("accountId", accountId)
                .update();
        UUID deviceId = UUID.randomUUID();
        return new Fixture(account, workspaceId, deviceId, deviceId.toString());
    }

    private UUID insertAccount(String prefix) {
        UUID accountId = UUID.randomUUID();
        String email = prefix + "-" + UUID.randomUUID() + "@example.test";
        jdbc.sql("""
                        INSERT INTO fa_account (id, email, display_name, status)
                        VALUES (:id, :email, 'Sync Test', 'ACTIVE')
                        """)
                .param("id", accountId)
                .param("email", email)
                .update();
        jdbc.sql("""
                        INSERT INTO fa_identity_link (id, account_id, issuer, subject, email_at_provider)
                        VALUES (:id, :accountId, 'http://issuer.test', :subject, :email)
                        """)
                .param("id", UUID.randomUUID())
                .param("accountId", accountId)
                .param("subject", UUID.randomUUID().toString())
                .param("email", email)
                .update();
        return accountId;
    }

    private static Account account(UUID accountId, String displayName) {
        return new Account(accountId, null, displayName, "ACTIVE", null, null, Instant.now(),
                Instant.now());
    }

    private PushResponse push(Fixture fixture, UUID receiptId, RecordInput... records) {
        return syncService.push(fixture.account(), fixture.workspaceId(), fixture.deviceKey(),
                new PushRequest(receiptId, fixture.deviceId(), List.of(records)));
    }

    private static RecordInput record(String entityType, String entityId, int revision,
            String payload) {
        return new RecordInput(entityType, entityId, revision, false,
                Instant.parse("2026-12-07T08:00:00Z"), payload);
    }

    private static void assertCode(Runnable action, int status, String code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(ApiException.class, exception -> {
            assertThat(exception.status().value()).as(exception.getMessage()).isEqualTo(status);
            assertThat(exception.code()).isEqualTo(code);
        });
    }

    private long recordCount(UUID workspaceId) {
        Long count = jdbc.sql("SELECT count(*) FROM fa_sync_record WHERE workspace_id = :id")
                .param("id", workspaceId)
                .query(Long.class)
                .single();
        return count == null ? 0L : count;
    }

    private long receiptCount(UUID workspaceId) {
        Long count = jdbc.sql("SELECT count(*) FROM fa_sync_receipt WHERE workspace_id = :id")
                .param("id", workspaceId)
                .query(Long.class)
                .single();
        return count == null ? 0L : count;
    }

    private static String payload(String label) {
        return "base64(" + label + ")";
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    private static String env(String name, String defaultValue) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? defaultValue : value;
    }

    private record Fixture(Account account, UUID workspaceId, UUID deviceId, String deviceKey) {
    }
}
