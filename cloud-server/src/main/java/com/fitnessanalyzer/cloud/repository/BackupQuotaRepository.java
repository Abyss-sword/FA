package com.fitnessanalyzer.cloud.repository;

import com.fitnessanalyzer.cloud.domain.BackupQuota;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** {@code fa_storage_quota} 访问；提交时的配额检查使用原子 CAS UPDATE。 */
@Repository
public class BackupQuotaRepository {

    private final JdbcClient jdbc;

    public BackupQuotaRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void ensure(UUID workspaceId, long quotaBytes) {
        jdbc.sql("""
                        INSERT INTO fa_storage_quota (workspace_id, used_bytes, quota_bytes, revision)
                        VALUES (:workspaceId, 0, :quotaBytes, 1)
                        ON CONFLICT (workspace_id) DO NOTHING
                        """)
                .param("workspaceId", workspaceId)
                .param("quotaBytes", quotaBytes)
                .update();
    }

    public Optional<BackupQuota> find(UUID workspaceId) {
        return jdbc.sql("""
                        SELECT workspace_id, used_bytes, quota_bytes, revision, updated_at
                        FROM fa_storage_quota WHERE workspace_id = :workspaceId
                        """)
                .param("workspaceId", workspaceId)
                .query(this::map)
                .optional();
    }

    /**
     * 原子配额占用：只有 {@code used_bytes + delta <= quota_bytes} 才会成功，
     * 并发提交不会超额。返回 0 表示配额不足。
     */
    public int tryConsume(UUID workspaceId, long delta) {
        return jdbc.sql("""
                        UPDATE fa_storage_quota
                        SET used_bytes = used_bytes + :delta,
                            revision = revision + 1,
                            updated_at = now()
                        WHERE workspace_id = :workspaceId
                          AND used_bytes + :delta <= quota_bytes
                        """)
                .param("workspaceId", workspaceId)
                .param("delta", delta)
                .update();
    }

    /** 删除任务成功后回退配额；不会低于 0。 */
    public int release(UUID workspaceId, long bytes) {
        if (bytes <= 0) {
            return 0;
        }
        return jdbc.sql("""
                        UPDATE fa_storage_quota
                        SET used_bytes = GREATEST(0, used_bytes - :bytes),
                            revision = revision + 1,
                            updated_at = now()
                        WHERE workspace_id = :workspaceId
                        """)
                .param("workspaceId", workspaceId)
                .param("bytes", bytes)
                .update();
    }

    private BackupQuota map(ResultSet rs, int rowNum) throws SQLException {
        return new BackupQuota(
                rs.getObject("workspace_id", UUID.class),
                rs.getLong("used_bytes"),
                rs.getLong("quota_bytes"),
                rs.getLong("revision"),
                AccountRepository.toInstant(rs.getObject("updated_at", OffsetDateTime.class)));
    }
}
