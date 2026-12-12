package com.fitnessanalyzer.cloud.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fitnessanalyzer.cloud.backup.BackupManifestValidator;
import com.fitnessanalyzer.cloud.backup.BackupObjectStore;
import com.fitnessanalyzer.cloud.domain.Account;
import com.fitnessanalyzer.cloud.repository.BackupObjectRepository;
import com.fitnessanalyzer.cloud.web.ApiException;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.BackupDetail;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.BackupListResponse;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.CommitRequest;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.CommitResponse;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.CreateKeyEnvelopeRequest;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.CreateUploadRequest;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.KeyEnvelopeResponse;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.ManifestInput;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.PolicyResponse;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.QuotaResponse;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.UpdatePolicyRequest;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.UploadProgressResponse;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 真实 PostgreSQL 下的云备份服务端到端测试（不需要 Keycloak）。
 *
 * <p>直接调用 service 层，覆盖上传/分块/幂等/提交/下载/删除/配额 CAS/保留策略/
 * 权益门禁/OWNER 限制/跨工作区 404/envelope_in_use/注销联动。数据库不可用时整类跳过。</p>
 */
@SpringBootTest(properties = {
        "fa.backup.cleanup-enabled=false",
        "fa.keycloak-admin.base-url=http://127.0.0.1:1"})
@EnabledIf("databaseAvailable")
class BackupFlowDatabaseTest {

    private static final Path STORAGE = Path.of(System.getProperty("java.io.tmpdir"),
            "fa-backup-db-test-" + UUID.randomUUID());
    private static final int CHUNK_SIZE = 65_536;
    private static final int LAST_CHUNK_BYTES = 1000;

    @DynamicPropertySource
    static void storageDirectory(DynamicPropertyRegistry registry) {
        registry.add("fa.backup.storage-dir", STORAGE::toString);
    }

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

    @AfterAll
    static void removeStorageDirectory() throws IOException {
        if (Files.exists(STORAGE)) {
            try (Stream<Path> paths = Files.walk(STORAGE)) {
                paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException ignored) {
                        // 测试清理失败不影响断言结果
                    }
                });
            }
        }
    }

    @Autowired
    private BackupService backupService;
    @Autowired
    private BackupKeyService backupKeyService;
    @Autowired
    private BackupSettingsService backupSettingsService;
    @Autowired
    private BackupCleanupService backupCleanupService;
    @Autowired
    private WorkspaceService workspaceService;
    @Autowired
    private BackupObjectStore store;
    @Autowired
    private BackupObjectRepository objectRepository;
    @Autowired
    private JdbcClient jdbc;

    // ------------------------------------------------------------------
    // 生命周期的正向与幂等路径
    // ------------------------------------------------------------------

    @Test
    void uploadChunkCommitDownloadDeleteLifecycle() throws IOException {
        Fixture fixture = fixture("ACTIVE");
        Chunks chunks = chunks(3);
        UUID clientBackupId = UUID.randomUUID();

        BackupService.CreateUploadOutcome created = create(fixture, clientBackupId, chunks, 1);
        assertThat(created.created()).isTrue();
        assertThat(created.upload().state()).isEqualTo("OPEN");
        assertThat(created.upload().expectedChunks()).isEqualTo(3);

        BackupService.CreateUploadOutcome repeated = create(fixture, clientBackupId, chunks, 1);
        assertThat(repeated.created()).isFalse();
        assertThat(repeated.upload().uploadId()).isEqualTo(created.upload().uploadId());

        Chunks changed = chunks(3);
        assertThatThrownBy(() -> create(fixture, clientBackupId, changed, 1))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.code()).isEqualTo("backup_conflict"));

        UUID uploadId = created.upload().uploadId();
        assertThatThrownBy(() -> backupService.uploadChunk(fixture.account(),
                fixture.workspaceId(), uploadId, 0, null,
                new ByteArrayInputStream(chunks.chunks().get(0)), chunks.chunks().get(0).length))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.code()).isEqualTo("validation_error"));
        upload(fixture, uploadId, chunks, 0);
        upload(fixture, uploadId, chunks, 1);
        upload(fixture, uploadId, chunks, 2);
        upload(fixture, uploadId, chunks, 0);

        assertThatThrownBy(() -> uploadBytes(fixture, uploadId, 0, chunks.chunks().get(0), 0,
                "b".repeat(64)))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.code()).isEqualTo("checksum_mismatch"));
        assertThatThrownBy(() -> uploadBytes(fixture, uploadId, 0, changed.chunks().get(0), 0,
                changed.hashes().get(0)))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.code()).isEqualTo("chunk_conflict"));
        assertThatThrownBy(() -> uploadBytes(fixture, uploadId, 0, chunks.chunks().get(0), 70_000,
                chunks.hashes().get(0)))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.code()).isEqualTo("validation_error"));

        UploadProgressResponse progress = backupService.uploadProgress(fixture.account(),
                fixture.workspaceId(), uploadId);
        assertThat(progress.receivedChunks()).containsExactly(0, 1, 2);
        assertThat(progress.bytesReceived()).isEqualTo(chunks.ciphertextBytes());

        assertThatThrownBy(() -> commitRaw(fixture, uploadId,
                List.of(chunks.hashes().get(0), chunks.hashes().get(1)), chunks.contentSha256()))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.code()).isEqualTo("upload_incomplete"));
        assertThatThrownBy(() -> commitRaw(fixture, uploadId, chunks.hashes(), "f".repeat(64)))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.code()).isEqualTo("checksum_mismatch"));

        CommitResponse commit = commit(fixture, uploadId, chunks);
        assertThat(commit.backup().state()).isEqualTo("COMMITTED");
        assertThat(commit.backup().contentSha256()).isEqualTo(chunks.contentSha256());
        assertThat(commit.backup().manifest().get("deviceLabel").asText()).isEqualTo("DB Device");
        assertThat(commit.quota().usedBytes()).isEqualTo(chunks.ciphertextBytes());
        assertThat(commit.quota().backupCount()).isEqualTo(1);

        CommitResponse repeatedCommit = commit(fixture, uploadId, chunks);
        assertThat(repeatedCommit.backup().backupId())
                .isEqualTo(commit.backup().backupId());

        BackupDetail detail = backupService.get(fixture.account(), fixture.workspaceId(),
                commit.backup().backupId());
        assertThat(detail.scope()).containsEntry("training", true);
        assertThat(detail.manifest().get("chunkCount").asInt()).isEqualTo(3);

        BackupListResponse page = backupService.list(fixture.account(), fixture.workspaceId(),
                null, null);
        assertThat(page.items()).hasSize(1);
        assertThat(page.items().get(0).backupId()).isEqualTo(commit.backup().backupId());

        BackupService.BackupChunkContent chunk = backupService.openChunk(fixture.account(),
                fixture.workspaceId(), commit.backup().backupId(), 1);
        assertThat(chunk.stream().readAllBytes()).isEqualTo(chunks.chunks().get(1));

        BackupService.DownloadContent download = backupService.openDownload(fixture.account(),
                fixture.workspaceId(), commit.backup().backupId());
        ByteArrayOutputStream downloaded = new ByteArrayOutputStream();
        backupService.writeDownload(download, downloaded);
        assertThat(downloaded.toByteArray()).isEqualTo(chunks.concatenated());
        assertThat(download.totalBytes()).isEqualTo(chunks.ciphertextBytes());

        backupService.delete(fixture.account(), fixture.workspaceId(),
                commit.backup().backupId());
        assertThat(backupService.list(fixture.account(), fixture.workspaceId(), null, null)
                .items()).isEmpty();
        assertThatThrownBy(() -> backupService.get(fixture.account(), fixture.workspaceId(),
                commit.backup().backupId()))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.code()).isEqualTo("backup_not_found"));
        backupService.delete(fixture.account(), fixture.workspaceId(),
                commit.backup().backupId());

        assertThat(backupCleanupService.processDeletionTasks()).isGreaterThanOrEqualTo(1);
        assertThat(manifestState(fixture.workspaceId(), commit.backup().backupId()))
                .isEqualTo("DELETED");
        assertThat(objectRepository.listByBackupId(commit.backup().backupId())).isEmpty();
        assertThat(quotaUsed(fixture.workspaceId())).isZero();
        assertThat(store.exists(fixture.workspaceId(), commit.backup().backupId(), 0)).isFalse();
        String commitDetail = jdbc.sql("""
                        SELECT detail::text FROM fa_audit_event
                        WHERE action = 'backup.commit' AND resource_id = :id
                        ORDER BY created_at DESC LIMIT 1
                        """)
                .param("id", commit.backup().backupId().toString())
                .query(String.class)
                .single();
        assertThat(commitDetail).contains("chunkCount").contains("ciphertextBytes")
                .doesNotContain("contentSha256").doesNotContain("cipherSuite")
                .doesNotContain("scope");
    }

    // ------------------------------------------------------------------
    // 配额 CAS
    // ------------------------------------------------------------------

    @Test
    void quotaCasRejectsCommitWhenOverLimit() {
        Fixture fixture = fixture("ACTIVE");
        Chunks first = chunks(2);
        UUID firstBackup = commitNew(fixture, first, 1).backup().backupId();
        jdbc.sql("UPDATE fa_storage_quota SET quota_bytes = used_bytes WHERE workspace_id = :id")
                .param("id", fixture.workspaceId()).update();
        long usedBefore = quotaUsed(fixture.workspaceId());

        Chunks second = chunks(2);
        BackupService.CreateUploadOutcome pending = create(fixture, UUID.randomUUID(), second, 1);
        upload(fixture, pending.upload().uploadId(), second, 0);
        upload(fixture, pending.upload().uploadId(), second, 1);

        assertThatThrownBy(() -> commit(fixture, pending.upload().uploadId(), second))
                .isInstanceOfSatisfying(ApiException.class, ex -> {
                    assertThat(ex.status().value()).isEqualTo(409);
                    assertThat(ex.code()).isEqualTo("quota_exceeded");
                });
        assertThat(quotaUsed(fixture.workspaceId())).isEqualTo(usedBefore);
        assertThat(manifestState(fixture.workspaceId(), firstBackup))
                .isEqualTo("COMMITTED");
    }

    // ------------------------------------------------------------------
    // 保留策略
    // ------------------------------------------------------------------

    @Test
    void retentionMaxVersionsAndMaxBytesRetireOldVersions() {
        Fixture fixture = fixture("ACTIVE");
        backupSettingsService.updatePolicy(fixture.account(), fixture.workspaceId(),
                new UpdatePolicyRequest(1, 90, 1_073_741_824L));

        UUID first = commitNew(fixture, chunks(2), 1).backup().backupId();
        UUID second = commitNew(fixture, chunks(2), 1).backup().backupId();
        assertThat(manifestState(fixture.workspaceId(), first)).isEqualTo("DELETING");
        assertThat(taskReason(fixture.workspaceId(), first)).isEqualTo("RETENTION");
        assertThat(backupCleanupService.processDeletionTasks()).isGreaterThanOrEqualTo(1);
        assertThat(manifestState(fixture.workspaceId(), first)).isEqualTo("DELETED");
        assertThat(manifestState(fixture.workspaceId(), second)).isEqualTo("COMMITTED");
        assertThat(backupService.list(fixture.account(), fixture.workspaceId(), null, null)
                .items()).hasSize(1);

        Fixture bytesFixture = fixture("ACTIVE");
        backupSettingsService.updatePolicy(bytesFixture.account(), bytesFixture.workspaceId(),
                new UpdatePolicyRequest(200, 3650, 1L));
        UUID old = commitNew(bytesFixture, chunks(2), 1).backup().backupId();
        UUID newest = commitNew(bytesFixture, chunks(2), 1).backup().backupId();
        assertThat(manifestState(bytesFixture.workspaceId(), old))
                .isEqualTo("DELETING");
        assertThat(manifestState(bytesFixture.workspaceId(), newest))
                .isEqualTo("COMMITTED");

        Fixture daysFixture = fixture("ACTIVE");
        backupSettingsService.updatePolicy(daysFixture.account(), daysFixture.workspaceId(),
                new UpdatePolicyRequest(200, 1, 1_073_741_824L));
        UUID aged = commitNew(daysFixture, chunks(2), 1).backup().backupId();
        jdbc.sql("UPDATE fa_backup_manifest SET committed_at = now() - interval '10 days' WHERE id = :id")
                .param("id", aged).update();
        UUID fresh = commitNew(daysFixture, chunks(2), 1).backup().backupId();
        assertThat(manifestState(daysFixture.workspaceId(), aged))
                .isEqualTo("DELETING");
        assertThat(manifestState(daysFixture.workspaceId(), fresh))
                .isEqualTo("COMMITTED");
    }

    // ------------------------------------------------------------------
    // 授权
    // ------------------------------------------------------------------

    @Test
    void entitlementAndOwnerGatesReturn403() {
        Fixture withoutEntitlement = fixture("NOT_CONNECTED");
        assertThatThrownBy(() -> create(withoutEntitlement, UUID.randomUUID(), chunks(1), 1))
                .isInstanceOfSatisfying(ApiException.class, ex -> {
                    assertThat(ex.status().value()).isEqualTo(403);
                    assertThat(ex.code()).isEqualTo("entitlement_required");
                });

        Fixture ownerFixture = fixture("ACTIVE");
        UUID memberId = insertAccount("member");
        jdbc.sql("""
                        INSERT INTO fa_workspace_membership (id, workspace_id, account_id, role, state)
                        VALUES (:id, :workspaceId, :accountId, 'MEMBER', 'ACTIVE')
                        """)
                .param("id", UUID.randomUUID())
                .param("workspaceId", ownerFixture.workspaceId())
                .param("accountId", memberId)
                .update();
        Account member = account(memberId, "member");
        assertThatThrownBy(() -> backupService.createUpload(member, ownerFixture.workspaceId(),
                ownerFixture.deviceId(), request(UUID.randomUUID(), chunks(1), 1)))
                .isInstanceOfSatisfying(ApiException.class, ex -> {
                    assertThat(ex.status().value()).isEqualTo(403);
                    assertThat(ex.code()).isEqualTo("forbidden");
                });
    }

    @Test
    void crossWorkspaceResourcesAreNotFound() {
        Fixture ownerFixture = fixture("ACTIVE");
        Fixture otherWorkspace = extraWorkspace(ownerFixture);
        // 同一账号拥有两个工作区，确保“跨工作区”不是“非成员”场景。
        UUID backupId = commitNew(ownerFixture, chunks(2), 1).backup().backupId();
        BackupService.CreateUploadOutcome pending = create(ownerFixture, UUID.randomUUID(),
                chunks(2), 1);

        assertThatThrownBy(() -> backupService.get(ownerFixture.account(),
                otherWorkspace.workspaceId(), backupId))
                .isInstanceOfSatisfying(ApiException.class, ex -> {
                    assertThat(ex.status().value()).isEqualTo(404);
                    assertThat(ex.code()).isEqualTo("backup_not_found");
                });
        assertThat(backupService.list(ownerFixture.account(), otherWorkspace.workspaceId(),
                null, null).items()).isEmpty();
        assertThatThrownBy(() -> backupService.uploadProgress(ownerFixture.account(),
                otherWorkspace.workspaceId(), pending.upload().uploadId()))
                .isInstanceOfSatisfying(ApiException.class, ex -> {
                    assertThat(ex.status().value()).isEqualTo(404);
                    assertThat(ex.code()).isEqualTo("upload_not_found");
                });
    }

    // ------------------------------------------------------------------
    // 密钥信封
    // ------------------------------------------------------------------

    @Test
    void envelopeInUseRequiresForce() {
        Fixture fixture = fixture("ACTIVE");
        commitNew(fixture, chunks(1), 1);
        KeyEnvelopeResponse first = backupKeyService.create(fixture.account(),
                fixture.workspaceId(), keyRequest(1, "laptop"));
        KeyEnvelopeResponse second = backupKeyService.create(fixture.account(),
                fixture.workspaceId(), keyRequest(1, "desktop"));

        backupKeyService.revoke(fixture.account(), fixture.workspaceId(), first.envelopeId(),
                false);
        assertThat(backupKeyService.list(fixture.account(), fixture.workspaceId()))
                .filteredOn(envelope -> envelope.envelopeId().equals(first.envelopeId()))
                .singleElement()
                .satisfies(envelope -> assertThat(envelope.revokedAt()).isNotNull());

        assertThatThrownBy(() -> backupKeyService.revoke(fixture.account(),
                fixture.workspaceId(), second.envelopeId(), false))
                .isInstanceOfSatisfying(ApiException.class, ex -> {
                    assertThat(ex.status().value()).isEqualTo(409);
                    assertThat(ex.code()).isEqualTo("envelope_in_use");
                });
        backupKeyService.revoke(fixture.account(), fixture.workspaceId(), second.envelopeId(),
                true);
        assertThat(backupKeyService.list(fixture.account(), fixture.workspaceId()))
                .allSatisfy(envelope -> assertThat(envelope.revokedAt()).isNotNull());
    }

    // ------------------------------------------------------------------
    // 取消 / 过期
    // ------------------------------------------------------------------

    @Test
    void cancelAndExpiredUploadsReleaseObjectsWithoutQuotaImpact() {
        Fixture fixture = fixture("ACTIVE");
        Chunks chunks = chunks(2);
        UUID cancelClientId = UUID.randomUUID();
        BackupService.CreateUploadOutcome cancel = create(fixture, cancelClientId, chunks, 1);
        upload(fixture, cancel.upload().uploadId(), chunks, 0);
        backupService.cancelUpload(fixture.account(), fixture.workspaceId(),
                cancel.upload().uploadId());
        assertThatThrownBy(() -> upload(fixture, cancel.upload().uploadId(), chunks, 1))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.code()).isEqualTo("upload_closed"));
        assertThat(backupService.uploadProgress(fixture.account(), fixture.workspaceId(),
                cancel.upload().uploadId()).state()).isEqualTo("ABORTED");
        assertThat(backupService.list(fixture.account(), fixture.workspaceId(), null, null)
                .items()).isEmpty();
        assertThat(quotaUsed(fixture.workspaceId())).isZero();
        // 重复取消是幂等的。
        backupService.cancelUpload(fixture.account(), fixture.workspaceId(),
                cancel.upload().uploadId());
        // 已取消的上传允许用同一 clientBackupId 重新开始。
        BackupService.CreateUploadOutcome restarted = create(fixture, cancelClientId, chunks, 1);
        assertThat(restarted.created()).isTrue();
        backupService.cancelUpload(fixture.account(), fixture.workspaceId(),
                restarted.upload().uploadId());

        BackupService.CreateUploadOutcome expired = create(fixture, UUID.randomUUID(), chunks, 1);
        upload(fixture, expired.upload().uploadId(), chunks, 0);
        jdbc.sql("UPDATE fa_backup_upload SET expires_at = now() - interval '1 hour' WHERE id = :id")
                .param("id", expired.upload().uploadId()).update();
        assertThat(backupCleanupService.cleanupExpiredUploads()).isGreaterThanOrEqualTo(1);
        assertThat(backupService.uploadProgress(fixture.account(), fixture.workspaceId(),
                expired.upload().uploadId()).state()).isEqualTo("EXPIRED");
        assertThat(manifestState(fixture.workspaceId(),
                expired.upload().backupId())).isEqualTo("ABORTED");
        assertThat(quotaUsed(fixture.workspaceId())).isZero();
        assertThatThrownBy(() -> upload(fixture, expired.upload().uploadId(), chunks, 1))
                .isInstanceOfSatisfying(ApiException.class, ex -> {
                    assertThat(ex.status().value()).isEqualTo(410);
                    assertThat(ex.code()).isEqualTo("upload_expired");
                });
    }

    @Test
    void commitRejectsTotalBytesOrContainerHashMismatch() {
        Fixture fixture = fixture("ACTIVE");
        Chunks chunks = chunks(3);
        // 声明容器 196608 字节（ceil=3），实际分块只有 132072 字节：总字节不一致。
        CreateUploadRequest wrongTotalRequest = new CreateUploadRequest(UUID.randomUUID(),
                new ManifestInput("FABK-1", "AES-256-GCM-CHUNKED-1", 1, 1, CHUNK_SIZE, 3,
                        chunks.plaintextBytes(), 196_608L, chunks.contentSha256(),
                        Map.<String, Object>of("training", true), Instant.now(), "DB Device"));
        BackupService.CreateUploadOutcome wrongTotal = backupService.createUpload(
                fixture.account(), fixture.workspaceId(), fixture.deviceId(), wrongTotalRequest);
        for (int index = 0; index < chunks.chunks().size(); index++) {
            upload(fixture, wrongTotal.upload().uploadId(), chunks, index);
        }
        assertThatThrownBy(() -> commit(fixture, wrongTotal.upload().uploadId(), chunks))
                .isInstanceOfSatisfying(ApiException.class, ex -> {
                    assertThat(ex.status().value()).isEqualTo(409);
                    assertThat(ex.code()).isEqualTo("checksum_mismatch");
                });

        // 声明了错误的 container SHA-256：提交时对分块拼接复算会失败。
        Chunks hashedChunks = chunks(2);
        String wrongSha = "f".repeat(64);
        CreateUploadRequest wrongHashRequest = new CreateUploadRequest(UUID.randomUUID(),
                new ManifestInput("FABK-1", "AES-256-GCM-CHUNKED-1", 1, 1, CHUNK_SIZE, 2,
                        hashedChunks.plaintextBytes(), hashedChunks.ciphertextBytes(), wrongSha,
                        Map.<String, Object>of("training", true), Instant.now(), "DB Device"));
        BackupService.CreateUploadOutcome wrongHash = backupService.createUpload(
                fixture.account(), fixture.workspaceId(), fixture.deviceId(), wrongHashRequest);
        for (int index = 0; index < hashedChunks.chunks().size(); index++) {
            upload(fixture, wrongHash.upload().uploadId(), hashedChunks, index);
        }
        assertThatThrownBy(() -> backupService.commit(fixture.account(), fixture.workspaceId(),
                wrongHash.upload().uploadId(),
                new CommitRequest(hashedChunks.hashes(), wrongSha)))
                .isInstanceOfSatisfying(ApiException.class, ex -> {
                    assertThat(ex.status().value()).isEqualTo(409);
                    assertThat(ex.code()).isEqualTo("checksum_mismatch");
                });
    }

    // ------------------------------------------------------------------
    // 历史分页 / 孤立对象清理
    // ------------------------------------------------------------------

    @Test
    void historyCursorPaginationAndListValidation() {
        Fixture fixture = fixture("ACTIVE");
        for (int index = 0; index < 3; index++) {
            commitNew(fixture, chunks(1), 1);
        }
        BackupListResponse firstPage = backupService.list(fixture.account(),
                fixture.workspaceId(), 2, null);
        assertThat(firstPage.items()).hasSize(2);
        assertThat(firstPage.nextCursor()).isNotBlank();
        BackupListResponse secondPage = backupService.list(fixture.account(),
                fixture.workspaceId(), 2, firstPage.nextCursor());
        assertThat(secondPage.items()).hasSize(1);
        assertThat(secondPage.nextCursor()).isNull();
        assertThat(secondPage.items().get(0).backupId())
                .isNotEqualTo(firstPage.items().get(0).backupId());
        assertThatThrownBy(() -> backupService.list(fixture.account(), fixture.workspaceId(),
                0, null))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.code()).isEqualTo("validation_error"));
        assertThatThrownBy(() -> backupService.list(fixture.account(), fixture.workspaceId(),
                20, "not-a-cursor"))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.code()).isEqualTo("validation_error"));
    }

    @Test
    void orphanObjectsOlderThan24HoursAreCleaned() throws IOException {
        Fixture fixture = fixture("ACTIVE");
        UUID backupId = UUID.randomUUID();
        String key = store.put(fixture.workspaceId(), backupId, 0,
                new ByteArrayInputStream("orphan".getBytes(StandardCharsets.UTF_8)), 64);
        assertThat(store.existsByKey(key)).isTrue();
        Path file = STORAGE.resolve(key);
        Files.setLastModifiedTime(file,
                java.nio.file.attribute.FileTime.from(Instant.now().minus(48, java.time.temporal.ChronoUnit.HOURS)));

        assertThat(backupCleanupService.cleanOrphanObjects()).isGreaterThanOrEqualTo(1);
        assertThat(store.existsByKey(key)).isFalse();
        assertThat(file.getParent()).doesNotExist();
    }

    // ------------------------------------------------------------------
    // 注销联动
    // ------------------------------------------------------------------

    @Test
    void workspaceUnbindAndAccountDeletionEnqueueBackupDeletion() {
        Fixture unbindFixture = fixture("ACTIVE");
        UUID unbindBackup = commitNew(unbindFixture, chunks(1), 1).backup().backupId();
        backupKeyService.create(unbindFixture.account(), unbindFixture.workspaceId(),
                keyRequest(1, "unbind"));
        workspaceService.unbind(unbindFixture.account(), unbindFixture.workspaceId());
        assertThat(manifestState(unbindFixture.workspaceId(), unbindBackup))
                .isEqualTo("DELETING");
        assertThat(taskReason(unbindFixture.workspaceId(), unbindBackup))
                .isEqualTo("WORKSPACE_DELETE");
        assertThat(activeKeyCount(unbindFixture.workspaceId())).isZero();

        Fixture accountFixture = fixture("ACTIVE");
        UUID accountBackup = commitNew(accountFixture, chunks(1), 1).backup().backupId();
        backupKeyService.create(accountFixture.account(), accountFixture.workspaceId(),
                keyRequest(1, "account"));
        backupCleanupService.enqueueForAccount(accountFixture.accountId(), "ACCOUNT_DELETE");
        assertThat(manifestState(accountFixture.workspaceId(), accountBackup))
                .isEqualTo("DELETING");
        assertThat(taskReason(accountFixture.workspaceId(), accountBackup))
                .isEqualTo("ACCOUNT_DELETE");
        assertThat(activeKeyCount(accountFixture.workspaceId())).isZero();
        assertThat(backupCleanupService.processDeletionTasks()).isGreaterThanOrEqualTo(1);
    }

    // ------------------------------------------------------------------
    // 配额 / 策略接口
    // ------------------------------------------------------------------

    @Test
    void quotaAndPolicyEndpointsValidateRanges() {
        Fixture fixture = fixture("ACTIVE");
        QuotaResponse quota = backupSettingsService.quota(fixture.account(),
                fixture.workspaceId());
        assertThat(quota.quotaBytes()).isPositive();
        assertThat(quota.backupCount()).isZero();
        assertThat(quota.maxVersions()).isEqualTo(10);
        assertThat(quota.keepDays()).isEqualTo(90);

        PolicyResponse updated = backupSettingsService.updatePolicy(fixture.account(),
                fixture.workspaceId(), new UpdatePolicyRequest(5, 30, 2_147_483_648L));
        assertThat(updated.maxVersions()).isEqualTo(5);
        assertThat(backupSettingsService.quota(fixture.account(), fixture.workspaceId())
                .maxBytes()).isEqualTo(2_147_483_648L);

        assertThatThrownBy(() -> backupSettingsService.updatePolicy(fixture.account(),
                fixture.workspaceId(), new UpdatePolicyRequest(0, 30, 1024L)))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.code()).isEqualTo("validation_error"));
        assertThatThrownBy(() -> backupSettingsService.updatePolicy(fixture.account(),
                fixture.workspaceId(),
                new UpdatePolicyRequest(5, 30, 100L * 1024 * 1024 * 1024 + 1)))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.code()).isEqualTo("validation_error"));
    }

    // ------------------------------------------------------------------
    // fixtures / helpers
    // ------------------------------------------------------------------

    private Fixture fixture(String entitlementStatus) {
        UUID accountId = insertAccount("owner");
        Account account = account(accountId, "owner");
        UUID workspaceId = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO fa_workspace
                            (id, client_workspace_id, owner_account_id, display_name, schema_version, state)
                        VALUES (:id, :clientId, :ownerId, 'Backup IT Workspace', 1, 'ACTIVE')
                        """)
                .param("id", workspaceId)
                .param("clientId", "it-backup-" + UUID.randomUUID())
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
        jdbc.sql("""
                        INSERT INTO fa_entitlement (id, workspace_id, feature, status, source)
                        VALUES (:id, :workspaceId, 'cloud_backup', :status, 'ADMIN')
                        """)
                .param("id", UUID.randomUUID())
                .param("workspaceId", workspaceId)
                .param("status", entitlementStatus)
                .update();
        UUID deviceId = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO fa_device (id, workspace_id, account_id, device_key, name, platform, state)
                        VALUES (:id, :workspaceId, :accountId, :deviceKey, 'DB Device', 'WINDOWS', 'ACTIVE')
                        """)
                .param("id", deviceId)
                .param("workspaceId", workspaceId)
                .param("accountId", accountId)
                .param("deviceKey", UUID.randomUUID().toString())
                .update();
        return new Fixture(accountId, workspaceId, deviceId, account);
    }

    /** 同一 owner 的第二个工作区（含独立设备），用于跨工作区 404 测试。 */
    private Fixture extraWorkspace(Fixture owner) {
        UUID workspaceId = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO fa_workspace
                            (id, client_workspace_id, owner_account_id, display_name, schema_version, state)
                        VALUES (:id, :clientId, :ownerId, 'Backup IT Second Workspace', 1, 'ACTIVE')
                        """)
                .param("id", workspaceId)
                .param("clientId", "it-backup-" + UUID.randomUUID())
                .param("ownerId", owner.accountId())
                .update();
        jdbc.sql("""
                        INSERT INTO fa_workspace_membership (id, workspace_id, account_id, role, state)
                        VALUES (:id, :workspaceId, :accountId, 'OWNER', 'ACTIVE')
                        """)
                .param("id", UUID.randomUUID())
                .param("workspaceId", workspaceId)
                .param("accountId", owner.accountId())
                .update();
        jdbc.sql("""
                        INSERT INTO fa_entitlement (id, workspace_id, feature, status, source)
                        VALUES (:id, :workspaceId, 'cloud_backup', 'ACTIVE', 'ADMIN')
                        """)
                .param("id", UUID.randomUUID())
                .param("workspaceId", workspaceId)
                .update();
        UUID deviceId = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO fa_device (id, workspace_id, account_id, device_key, name, platform, state)
                        VALUES (:id, :workspaceId, :accountId, :deviceKey, 'DB Device 2', 'WINDOWS', 'ACTIVE')
                        """)
                .param("id", deviceId)
                .param("workspaceId", workspaceId)
                .param("accountId", owner.accountId())
                .param("deviceKey", UUID.randomUUID().toString())
                .update();
        return new Fixture(owner.accountId(), workspaceId, deviceId, owner.account());
    }

    private UUID insertAccount(String prefix) {
        UUID accountId = UUID.randomUUID();
        String email = prefix + "-" + UUID.randomUUID() + "@example.test";
        jdbc.sql("""
                        INSERT INTO fa_account (id, email, display_name, status)
                        VALUES (:id, :email, 'Backup Test', 'ACTIVE')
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

    private CreateUploadRequest request(UUID clientBackupId, Chunks chunks, int keyVersion) {
        return new CreateUploadRequest(clientBackupId,
                new ManifestInput("FABK-1", "AES-256-GCM-CHUNKED-1", 1, keyVersion, CHUNK_SIZE,
                        chunks.chunks().size(), chunks.plaintextBytes(), chunks.ciphertextBytes(),
                        chunks.contentSha256(), Map.<String, Object>of("training", true),
                        Instant.now(), "DB Device"));
    }

    private BackupService.CreateUploadOutcome create(Fixture fixture, UUID clientBackupId,
            Chunks chunks, int keyVersion) {
        return backupService.createUpload(fixture.account(), fixture.workspaceId(),
                fixture.deviceId(), request(clientBackupId, chunks, keyVersion));
    }

    private void upload(Fixture fixture, UUID uploadId, Chunks chunks, int index) {
        uploadBytes(fixture, uploadId, index, chunks.chunks().get(index), chunks.hashes().get(index));
    }

    private void uploadBytes(Fixture fixture, UUID uploadId, int index, byte[] bytes, String sha) {
        uploadBytes(fixture, uploadId, index, bytes, bytes.length, sha);
    }

    private void uploadBytes(Fixture fixture, UUID uploadId, int index, byte[] bytes,
            long contentLength, String sha) {
        backupService.uploadChunk(fixture.account(), fixture.workspaceId(), uploadId, index, sha,
                new ByteArrayInputStream(bytes), contentLength);
    }

    private CommitResponse commit(Fixture fixture, UUID uploadId, Chunks chunks) {
        return backupService.commit(fixture.account(), fixture.workspaceId(), uploadId,
                new CommitRequest(chunks.hashes(), chunks.contentSha256()));
    }

    private CommitResponse commitRaw(Fixture fixture, UUID uploadId, List<String> hashes,
            String contentSha256) {
        return backupService.commit(fixture.account(), fixture.workspaceId(), uploadId,
                new CommitRequest(hashes, contentSha256));
    }

    private CommitResponse commitNew(Fixture fixture, Chunks chunks, int keyVersion) {
        BackupService.CreateUploadOutcome upload = create(fixture, UUID.randomUUID(), chunks,
                keyVersion);
        for (int index = 0; index < chunks.chunks().size(); index++) {
            upload(fixture, upload.upload().uploadId(), chunks, index);
        }
        return commit(fixture, upload.upload().uploadId(), chunks);
    }

    private CreateKeyEnvelopeRequest keyRequest(int keyVersion, String label) {
        Base64.Encoder encoder = Base64.getEncoder();
        return new CreateKeyEnvelopeRequest(null, "RECOVERY", keyVersion, "PBKDF2-HMAC-SHA256",
                600_000,
                encoder.encodeToString(randomBytes(16)), "AES-256-GCM",
                encoder.encodeToString(randomBytes(48)), encoder.encodeToString(randomBytes(12)),
                encoder.encodeToString(randomBytes(8)), label);
    }

    private String manifestState(UUID workspaceId, UUID backupId) {
        return jdbc.sql("""
                        SELECT state FROM fa_backup_manifest
                        WHERE workspace_id = :workspaceId AND id = :backupId
                        """)
                .param("workspaceId", workspaceId)
                .param("backupId", backupId)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    private long quotaUsed(UUID workspaceId) {
        return jdbc.sql("SELECT used_bytes FROM fa_storage_quota WHERE workspace_id = :id")
                .param("id", workspaceId)
                .query(Long.class)
                .optional()
                .orElse(0L);
    }

    private String taskReason(UUID workspaceId, UUID backupId) {
        return jdbc.sql("""
                        SELECT reason FROM fa_backup_deletion_task
                        WHERE workspace_id = :workspaceId AND backup_id = :backupId
                        ORDER BY created_at DESC LIMIT 1
                        """)
                .param("workspaceId", workspaceId)
                .param("backupId", backupId)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    private long activeKeyCount(UUID workspaceId) {
        Long count = jdbc.sql("""
                        SELECT count(*) FROM fa_workspace_key_envelope
                        WHERE workspace_id = :workspaceId AND revoked_at IS NULL
                        """)
                .param("workspaceId", workspaceId)
                .query(Long.class)
                .single();
        return count == null ? 0L : count;
    }

    private static byte[] randomBytes(int length) {
        byte[] bytes = new byte[length];
        new Random().nextBytes(bytes);
        return bytes;
    }

    /**
     * 传输分块：除最后一块外都是 chunkSize，最后一块允许更小；
     * plaintextBytes 是客户端报告的容器内归档明文，服务端只做范围校验。
     */
    private static Chunks chunks(int count) {
        Random random = new Random(UUID.randomUUID().getMostSignificantBits());
        List<byte[]> chunks = new ArrayList<>();
        List<String> hashes = new ArrayList<>();
        ByteArrayOutputStream concatenated = new ByteArrayOutputStream();
        for (int index = 0; index < count; index++) {
            byte[] chunk = new byte[index == count - 1 ? LAST_CHUNK_BYTES : CHUNK_SIZE];
            random.nextBytes(chunk);
            chunks.add(chunk);
            hashes.add(sha256(chunk));
            concatenated.writeBytes(chunk);
        }
        long ciphertextBytes = concatenated.size();
        long plaintextBytes = Math.max(0L, ciphertextBytes - 100L);
        return new Chunks(chunks, hashes, plaintextBytes, ciphertextBytes,
                sha256(concatenated.toByteArray()), concatenated.toByteArray());
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String env(String name, String defaultValue) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? defaultValue : value;
    }

    private record Fixture(UUID accountId, UUID workspaceId, UUID deviceId, Account account) {
    }

    private record Chunks(List<byte[]> chunks, List<String> hashes, long plaintextBytes,
            long ciphertextBytes, String contentSha256, byte[] concatenated) {
    }
}