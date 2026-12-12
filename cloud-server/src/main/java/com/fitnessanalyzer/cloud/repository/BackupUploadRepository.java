package com.fitnessanalyzer.cloud.repository;

import com.fitnessanalyzer.cloud.domain.BackupUpload;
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

/** {@code fa_backup_upload} 访问；进度更新与状态机迁移都带 workspace 限定。 */
@Repository
public class BackupUploadRepository {

    private static final String COLUMNS = """
            id, backup_id, workspace_id, account_id, device_id, state, expected_chunks,
            chunk_size, bytes_received, expires_at, revision, created_at, updated_at
            """;

    private final JdbcClient jdbc;

    public BackupUploadRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(BackupUpload upload) {
        jdbc.sql("""
                        INSERT INTO fa_backup_upload
                            (id, backup_id, workspace_id, account_id, device_id, state,
                             expected_chunks, chunk_size, bytes_received, expires_at, revision, created_at)
                        VALUES (:id, :backupId, :workspaceId, :accountId, :deviceId, :state,
                                :expectedChunks, :chunkSize, :bytesReceived, :expiresAt, :revision, :createdAt)
                        """)
                .param("id", upload.id())
                .param("backupId", upload.backupId())
                .param("workspaceId", upload.workspaceId())
                .param("accountId", upload.accountId())
                .param("deviceId", upload.deviceId())
                .param("state", upload.state())
                .param("expectedChunks", upload.expectedChunks())
                .param("chunkSize", upload.chunkSize())
                .param("bytesReceived", upload.bytesReceived())
                .param("expiresAt", timestamp(upload.expiresAt()))
                .param("revision", upload.revision())
                .param("createdAt", timestamp(upload.createdAt()))
                .update();
    }

    public Optional<BackupUpload> findByBackupId(UUID backupId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM fa_backup_upload WHERE backup_id = :backupId")
                .param("backupId", backupId)
                .query(this::map)
                .optional();
    }

    public Optional<BackupUpload> findByIdAndWorkspace(UUID uploadId, UUID workspaceId) {
        return jdbc.sql("SELECT " + COLUMNS + """
                        FROM fa_backup_upload
                        WHERE id = :id AND workspace_id = :workspaceId
                        """)
                .param("id", uploadId)
                .param("workspaceId", workspaceId)
                .query(this::map)
                .optional();
    }

    /** 清理任务用：id 来自数据库候选集，因此不需要客户端 workspace 参数。 */
    public Optional<BackupUpload> findByIdForUpdate(UUID uploadId) {
        return jdbc.sql("SELECT " + COLUMNS + """
                        FROM fa_backup_upload
                        WHERE id = :id
                        FOR UPDATE
                        """)
                .param("id", uploadId)
                .query(this::map)
                .optional();
    }

    public Optional<BackupUpload> findByIdAndWorkspaceForUpdate(UUID uploadId, UUID workspaceId) {
        return jdbc.sql("SELECT " + COLUMNS + """
                        FROM fa_backup_upload
                        WHERE id = :id AND workspace_id = :workspaceId
                        FOR UPDATE
                        """)
                .param("id", uploadId)
                .param("workspaceId", workspaceId)
                .query(this::map)
                .optional();
    }

    public int addBytes(UUID uploadId, long delta) {
        return jdbc.sql("""
                        UPDATE fa_backup_upload
                        SET bytes_received = bytes_received + :delta,
                            revision = revision + 1,
                            updated_at = now()
                        WHERE id = :id
                        """)
                .param("id", uploadId)
                .param("delta", delta)
                .update();
    }

    public int markCommitted(UUID uploadId) {
        return changeState(uploadId, "OPEN", "COMMITTED");
    }

    public int markAborted(UUID uploadId) {
        return jdbc.sql("""
                        UPDATE fa_backup_upload
                        SET state = 'ABORTED', revision = revision + 1, updated_at = now()
                        WHERE id = :id AND state IN ('OPEN', 'COMMITTING')
                        """)
                .param("id", uploadId)
                .update();
    }

    public int markExpired(UUID uploadId) {
        return jdbc.sql("""
                        UPDATE fa_backup_upload
                        SET state = 'EXPIRED', revision = revision + 1, updated_at = now()
                        WHERE id = :id AND state = 'OPEN'
                        """)
                .param("id", uploadId)
                .update();
    }

    /** 工作区/账号注销时停止接受仍在进行的分块上传。 */
    public int abortForBackup(UUID backupId) {
        return jdbc.sql("""
                        UPDATE fa_backup_upload
                        SET state = 'ABORTED', revision = revision + 1, updated_at = now()
                        WHERE backup_id = :backupId AND state IN ('OPEN', 'COMMITTING')
                        """)
                .param("backupId", backupId)
                .update();
    }

    public List<UUID> listExpiredOpen(int limit) {
        return jdbc.sql("""
                        SELECT id FROM fa_backup_upload
                        WHERE state = 'OPEN' AND expires_at < now()
                        ORDER BY expires_at
                        FOR UPDATE SKIP LOCKED
                        LIMIT :limit
                        """)
                .param("limit", limit)
                .query(UUID.class)
                .list();
    }

    private int changeState(UUID uploadId, String from, String to) {
        return jdbc.sql("""
                        UPDATE fa_backup_upload
                        SET state = :to, revision = revision + 1, updated_at = now()
                        WHERE id = :id AND state = :from
                        """)
                .param("id", uploadId)
                .param("from", from)
                .param("to", to)
                .update();
    }

    private BackupUpload map(ResultSet rs, int rowNum) throws SQLException {
        return new BackupUpload(
                rs.getObject("id", UUID.class),
                rs.getObject("backup_id", UUID.class),
                rs.getObject("workspace_id", UUID.class),
                rs.getObject("account_id", UUID.class),
                rs.getObject("device_id", UUID.class),
                rs.getString("state"),
                rs.getInt("expected_chunks"),
                rs.getInt("chunk_size"),
                rs.getLong("bytes_received"),
                AccountRepository.toInstant(rs.getObject("expires_at", OffsetDateTime.class)),
                rs.getLong("revision"),
                AccountRepository.toInstant(rs.getObject("created_at", OffsetDateTime.class)),
                AccountRepository.toInstant(rs.getObject("updated_at", OffsetDateTime.class)));
    }

    private static OffsetDateTime timestamp(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}