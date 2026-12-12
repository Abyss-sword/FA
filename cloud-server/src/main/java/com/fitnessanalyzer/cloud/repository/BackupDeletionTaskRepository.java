package com.fitnessanalyzer.cloud.repository;

import com.fitnessanalyzer.cloud.domain.BackupDeletionTask;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * {@code fa_backup_deletion_task} 访问。{@code next_retry_at} 在 RUNNING 状态下是
 * 租约到期时间：进程中断后任务会被重新领取，不会永久卡住。
 */
@Repository
public class BackupDeletionTaskRepository {

    private static final String COLUMNS = """
            id, backup_id, workspace_id, object_key, reason, state, attempts, next_retry_at,
            last_error, created_at, completed_at
            """;

    private static final int LEASE_SECONDS = 3600;

    private final JdbcClient jdbc;

    public BackupDeletionTaskRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** 幂等入队：同一 backup 已有 PENDING/RUNNING 任务时不重复插入。 */
    public int enqueue(UUID backupId, UUID workspaceId, String objectKey, String reason) {
        return jdbc.sql("""
                        INSERT INTO fa_backup_deletion_task
                            (id, backup_id, workspace_id, object_key, reason, state, next_retry_at)
                        SELECT :id, :backupId, :workspaceId, :objectKey, :reason, 'PENDING', now()
                        WHERE NOT EXISTS (
                            SELECT 1 FROM fa_backup_deletion_task
                            WHERE backup_id = :backupId AND state IN ('PENDING', 'RUNNING')
                        )
                        """)
                .param("id", UUID.randomUUID())
                .param("backupId", backupId)
                .param("workspaceId", workspaceId)
                .param("objectKey", objectKey)
                .param("reason", reason)
                .update();
    }

    /** 在调用方事务内领取一个到期任务（SKIP LOCKED），并设置一小时租约。 */
    public Optional<BackupDeletionTask> claimNext() {
        Optional<BackupDeletionTask> candidate = jdbc.sql("SELECT " + COLUMNS + """
                        FROM fa_backup_deletion_task
                        WHERE state IN ('PENDING', 'RUNNING') AND next_retry_at <= now()
                        ORDER BY created_at, id
                        FOR UPDATE SKIP LOCKED
                        LIMIT 1
                        """)
                .query(this::map)
                .optional();
        if (candidate.isEmpty()) {
            return Optional.empty();
        }
        int updated = jdbc.sql("""
                        UPDATE fa_backup_deletion_task
                        SET state = 'RUNNING',
                            next_retry_at = now() + make_interval(secs => :leaseSeconds)
                        WHERE id = :id
                        """)
                .param("id", candidate.get().id())
                .param("leaseSeconds", LEASE_SECONDS)
                .update();
        if (updated != 1) {
            return Optional.empty();
        }
        return candidate;
    }

    public int markDone(UUID taskId) {
        return jdbc.sql("""
                        UPDATE fa_backup_deletion_task
                        SET state = 'DONE', completed_at = now(), last_error = NULL
                        WHERE id = :id
                        """)
                .param("id", taskId)
                .update();
    }

    public int markPendingRetry(UUID taskId, Instant nextRetryAt, String error) {
        return jdbc.sql("""
                        UPDATE fa_backup_deletion_task
                        SET state = 'PENDING',
                            attempts = attempts + 1,
                            next_retry_at = :nextRetryAt,
                            last_error = :error
                        WHERE id = :id
                        """)
                .param("id", taskId)
                .param("nextRetryAt", OffsetDateTime.ofInstant(nextRetryAt, ZoneOffset.UTC))
                .param("error", error)
                .update();
    }

    public int markFailed(UUID taskId, String error) {
        return jdbc.sql("""
                        UPDATE fa_backup_deletion_task
                        SET state = 'FAILED', attempts = attempts + 1,
                            last_error = :error, completed_at = now()
                        WHERE id = :id
                        """)
                .param("id", taskId)
                .param("error", error)
                .update();
    }

    private BackupDeletionTask map(ResultSet rs, int rowNum) throws SQLException {
        return new BackupDeletionTask(
                rs.getObject("id", UUID.class),
                rs.getObject("backup_id", UUID.class),
                rs.getObject("workspace_id", UUID.class),
                rs.getString("object_key"),
                rs.getString("reason"),
                rs.getString("state"),
                rs.getInt("attempts"),
                AccountRepository.toInstant(rs.getObject("next_retry_at", OffsetDateTime.class)),
                rs.getString("last_error"),
                AccountRepository.toInstant(rs.getObject("created_at", OffsetDateTime.class)),
                AccountRepository.toInstant(rs.getObject("completed_at", OffsetDateTime.class)));
    }
}
