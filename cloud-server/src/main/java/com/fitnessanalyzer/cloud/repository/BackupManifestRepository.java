package com.fitnessanalyzer.cloud.repository;

import com.fitnessanalyzer.cloud.domain.BackupManifest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * {@code fa_backup_manifest} 访问。所有方法都要求 workspace_id，资源 id 只作为
 * 附加限定条件，绝不单独用于读取。
 */
@Repository
public class BackupManifestRepository {

    private static final String COLUMNS = """
            id, workspace_id, created_by_account_id, device_id, client_backup_id, state,
            container_format, cipher_suite, schema_version, scope_summary::text AS scope_text,
            key_version, chunk_size, chunk_count, plaintext_bytes, ciphertext_bytes,
            content_sha256, public_manifest::text AS manifest_text, created_at, committed_at,
            deleted_at, retention_expires_at
            """;

    private final JdbcClient jdbc;

    public BackupManifestRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(BackupManifest manifest) {
        jdbc.sql("""
                        INSERT INTO fa_backup_manifest
                            (id, workspace_id, created_by_account_id, device_id, client_backup_id,
                             state, container_format, cipher_suite, schema_version, scope_summary,
                             key_version, chunk_size, chunk_count, plaintext_bytes, ciphertext_bytes,
                             content_sha256, public_manifest, created_at)
                        VALUES (:id, :workspaceId, :accountId, :deviceId, :clientBackupId, :state,
                                :containerFormat, :cipherSuite, :schemaVersion, CAST(:scope AS jsonb),
                                :keyVersion, :chunkSize, :chunkCount, :plaintextBytes, :ciphertextBytes,
                                :contentSha256, CAST(:publicManifest AS jsonb), :createdAt)
                        """)
                .param("id", manifest.id())
                .param("workspaceId", manifest.workspaceId())
                .param("accountId", manifest.createdByAccountId())
                .param("deviceId", manifest.deviceId())
                .param("clientBackupId", manifest.clientBackupId())
                .param("state", manifest.state())
                .param("containerFormat", manifest.containerFormat())
                .param("cipherSuite", manifest.cipherSuite())
                .param("schemaVersion", manifest.schemaVersion())
                .param("scope", manifest.scopeSummary())
                .param("keyVersion", manifest.keyVersion())
                .param("chunkSize", manifest.chunkSize())
                .param("chunkCount", manifest.chunkCount())
                .param("plaintextBytes", manifest.plaintextBytes())
                .param("ciphertextBytes", manifest.ciphertextBytes())
                .param("contentSha256", manifest.contentSha256())
                .param("publicManifest", manifest.publicManifest())
                .param("createdAt", timestamp(manifest.createdAt()))
                .update();
    }

    public Optional<BackupManifest> findByWorkspaceAndClientBackupId(UUID workspaceId,
            UUID clientBackupId) {
        return jdbc.sql("SELECT " + COLUMNS + """
                        FROM fa_backup_manifest
                        WHERE workspace_id = :workspaceId AND client_backup_id = :clientBackupId
                        """)
                .param("workspaceId", workspaceId)
                .param("clientBackupId", clientBackupId)
                .query(this::map)
                .optional();
    }

    public Optional<BackupManifest> findByWorkspaceAndId(UUID workspaceId, UUID backupId) {
        return jdbc.sql("SELECT " + COLUMNS + """
                        FROM fa_backup_manifest
                        WHERE workspace_id = :workspaceId AND id = :id
                        """)
                .param("workspaceId", workspaceId)
                .param("id", backupId)
                .query(this::map)
                .optional();
    }

    public Optional<BackupManifest> findByIdForUpdate(UUID workspaceId, UUID backupId) {
        return jdbc.sql("SELECT " + COLUMNS + """
                        FROM fa_backup_manifest
                        WHERE workspace_id = :workspaceId AND id = :id
                        FOR UPDATE
                        """)
                .param("workspaceId", workspaceId)
                .param("id", backupId)
                .query(this::map)
                .optional();
    }

    /** Keyset 分页：created_at DESC, id DESC。仅在服务端解析出的 workspace 内查询。 */
    public List<BackupManifest> listCommitted(UUID workspaceId, Instant cursorCreatedAt,
            UUID cursorId, int limit) {
        StringBuilder sql = new StringBuilder("SELECT " + COLUMNS + """
                FROM fa_backup_manifest
                WHERE workspace_id = :workspaceId AND state = 'COMMITTED'
                """);
        if (cursorCreatedAt != null && cursorId != null) {
            sql.append(" AND (created_at, id) < (:cursorCreatedAt, :cursorId)");
        }
        sql.append(" ORDER BY created_at DESC, id DESC LIMIT :limit");
        var spec = jdbc.sql(sql.toString())
                .param("workspaceId", workspaceId)
                .param("limit", limit);
        if (cursorCreatedAt != null && cursorId != null) {
            spec = spec.param("cursorCreatedAt", timestamp(cursorCreatedAt))
                    .param("cursorId", cursorId);
        }
        return spec.query(this::map).list();
    }

    public long countCommitted(UUID workspaceId) {
        Long count = jdbc.sql("""
                        SELECT count(*) FROM fa_backup_manifest
                        WHERE workspace_id = :workspaceId AND state = 'COMMITTED'
                        """)
                .param("workspaceId", workspaceId)
                .query(Long.class)
                .single();
        return count == null ? 0L : count;
    }

    /** 保留策略候选：按提交时间从新到旧（新备份始终在第一位附近）。 */
    public List<BackupManifest> listCommittedForRetention(UUID workspaceId) {
        return jdbc.sql("SELECT " + COLUMNS + """
                        FROM fa_backup_manifest
                        WHERE workspace_id = :workspaceId AND state = 'COMMITTED'
                        ORDER BY committed_at DESC NULLS LAST, id DESC
                        """)
                .param("workspaceId", workspaceId)
                .query(this::map)
                .list();
    }

    public long countCommittedForKeyVersion(UUID workspaceId, int keyVersion) {
        Long count = jdbc.sql("""
                        SELECT count(*) FROM fa_backup_manifest
                        WHERE workspace_id = :workspaceId AND key_version = :keyVersion
                          AND state = 'COMMITTED'
                        """)
                .param("workspaceId", workspaceId)
                .param("keyVersion", keyVersion)
                .query(Long.class)
                .single();
        return count == null ? 0L : count;
    }

    public int markCommitted(UUID workspaceId, UUID backupId, Instant committedAt,
            Instant retentionExpiresAt) {
        return jdbc.sql("""
                        UPDATE fa_backup_manifest
                        SET state = 'COMMITTED',
                            committed_at = :committedAt,
                            retention_expires_at = :retentionExpiresAt
                        WHERE workspace_id = :workspaceId AND id = :id AND state = 'PENDING'
                        """)
                .param("workspaceId", workspaceId)
                .param("id", backupId)
                .param("committedAt", timestamp(committedAt))
                .param("retentionExpiresAt", timestamp(retentionExpiresAt))
                .update();
    }

    /** COMMITTED → DELETING：立即对历史/下载不可见，等待异步对象清理。 */
    public int markDeleting(UUID workspaceId, UUID backupId) {
        return jdbc.sql("""
                        UPDATE fa_backup_manifest
                        SET state = 'DELETING'
                        WHERE workspace_id = :workspaceId AND id = :id AND state = 'COMMITTED'
                        """)
                .param("workspaceId", workspaceId)
                .param("id", backupId)
                .update();
    }

    /** 工作区/账号注销时把 PENDING/COMMITTED 直接推进到 DELETING。 */
    public int markDeletingFromVisible(UUID workspaceId, UUID backupId) {
        return jdbc.sql("""
                        UPDATE fa_backup_manifest
                        SET state = 'DELETING'
                        WHERE workspace_id = :workspaceId AND id = :id
                          AND state IN ('PENDING', 'COMMITTED')
                        """)
                .param("workspaceId", workspaceId)
                .param("id", backupId)
                .update();
    }

    public int markAborted(UUID workspaceId, UUID backupId) {
        return jdbc.sql("""
                        UPDATE fa_backup_manifest
                        SET state = 'ABORTED'
                        WHERE workspace_id = :workspaceId AND id = :id AND state = 'PENDING'
                        """)
                .param("workspaceId", workspaceId)
                .param("id", backupId)
                .update();
    }

    public int markDeleted(UUID workspaceId, UUID backupId) {
        return jdbc.sql("""
                        UPDATE fa_backup_manifest
                        SET state = 'DELETED', deleted_at = now()
                        WHERE workspace_id = :workspaceId AND id = :id AND state = 'DELETING'
                        """)
                .param("workspaceId", workspaceId)
                .param("id", backupId)
                .update();
    }

    /** 仅用于“已取消的上传可用同一 clientBackupId 重新开始”。 */
    public int deleteByIdAndWorkspace(UUID workspaceId, UUID backupId) {
        return jdbc.sql("""
                        DELETE FROM fa_backup_manifest
                        WHERE workspace_id = :workspaceId AND id = :id AND state = 'ABORTED'
                        """)
                .param("workspaceId", workspaceId)
                .param("id", backupId)
                .update();
    }

    public List<UUID> listNonDeletedIds(UUID workspaceId) {
        return jdbc.sql("""
                        SELECT id FROM fa_backup_manifest
                        WHERE workspace_id = :workspaceId AND state <> 'DELETED'
                        ORDER BY created_at
                        """)
                .param("workspaceId", workspaceId)
                .query(UUID.class)
                .list();
    }

    /** 账号注销联动：该账号作为 owner 的工作区 id（含已软删除的工作区）。 */
    public List<UUID> listWorkspaceIdsForOwner(UUID accountId) {
        return jdbc.sql("SELECT id FROM fa_workspace WHERE owner_account_id = :accountId")
                .param("accountId", accountId)
                .query(UUID.class)
                .list();
    }

    private BackupManifest map(ResultSet rs, int rowNum) throws SQLException {
        return new BackupManifest(
                rs.getObject("id", UUID.class),
                rs.getObject("workspace_id", UUID.class),
                rs.getObject("created_by_account_id", UUID.class),
                rs.getObject("device_id", UUID.class),
                rs.getObject("client_backup_id", UUID.class),
                rs.getString("state"),
                rs.getString("container_format"),
                rs.getString("cipher_suite"),
                (Integer) rs.getObject("schema_version"),
                rs.getString("scope_text"),
                (Integer) rs.getObject("key_version"),
                (Integer) rs.getObject("chunk_size"),
                (Integer) rs.getObject("chunk_count"),
                rs.getObject("plaintext_bytes", Long.class),
                rs.getObject("ciphertext_bytes", Long.class),
                rs.getString("content_sha256"),
                rs.getString("manifest_text"),
                AccountRepository.toInstant(rs.getObject("created_at", OffsetDateTime.class)),
                AccountRepository.toInstant(rs.getObject("committed_at", OffsetDateTime.class)),
                AccountRepository.toInstant(rs.getObject("deleted_at", OffsetDateTime.class)),
                AccountRepository.toInstant(rs.getObject("retention_expires_at", OffsetDateTime.class)));
    }

    private static OffsetDateTime timestamp(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
