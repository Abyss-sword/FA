package com.fitnessanalyzer.cloud.repository;

import com.fitnessanalyzer.cloud.domain.BackupRetentionPolicy;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** {@code fa_backup_retention_policy} 访问。 */
@Repository
public class BackupPolicyRepository {

    private final JdbcClient jdbc;

    public BackupPolicyRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void ensure(UUID workspaceId) {
        jdbc.sql("""
                        INSERT INTO fa_backup_retention_policy (workspace_id, max_versions, max_bytes, keep_days)
                        VALUES (:workspaceId, 10, 1073741824, 90)
                        ON CONFLICT (workspace_id) DO NOTHING
                        """)
                .param("workspaceId", workspaceId)
                .update();
    }

    public Optional<BackupRetentionPolicy> find(UUID workspaceId) {
        return jdbc.sql("""
                        SELECT workspace_id, max_versions, max_bytes, keep_days, updated_at
                        FROM fa_backup_retention_policy WHERE workspace_id = :workspaceId
                        """)
                .param("workspaceId", workspaceId)
                .query(this::map)
                .optional();
    }

    public int update(UUID workspaceId, int maxVersions, long maxBytes, int keepDays) {
        return jdbc.sql("""
                        UPDATE fa_backup_retention_policy
                        SET max_versions = :maxVersions,
                            max_bytes = :maxBytes,
                            keep_days = :keepDays,
                            updated_at = now()
                        WHERE workspace_id = :workspaceId
                        """)
                .param("workspaceId", workspaceId)
                .param("maxVersions", maxVersions)
                .param("maxBytes", maxBytes)
                .param("keepDays", keepDays)
                .update();
    }

    private BackupRetentionPolicy map(ResultSet rs, int rowNum) throws SQLException {
        return new BackupRetentionPolicy(
                rs.getObject("workspace_id", UUID.class),
                rs.getInt("max_versions"),
                rs.getLong("max_bytes"),
                rs.getInt("keep_days"),
                AccountRepository.toInstant(rs.getObject("updated_at", OffsetDateTime.class)));
    }
}
