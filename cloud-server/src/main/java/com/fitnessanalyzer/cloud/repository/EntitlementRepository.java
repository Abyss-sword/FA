package com.fitnessanalyzer.cloud.repository;

import com.fitnessanalyzer.cloud.domain.Entitlement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class EntitlementRepository {

    private final JdbcClient jdbc;

    public EntitlementRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Defaults for every workspace: local features are available locally, cloud features are
     * explicitly NOT_CONNECTED until a real entitlement is granted. Re-running is idempotent.
     */
    public void ensureDefaults(UUID workspaceId) {
        ensure(workspaceId, "local_core", "ACTIVE", 0);
        ensure(workspaceId, "local_agent", "ACTIVE", 1);
        ensure(workspaceId, "cloud_sync", "NOT_CONNECTED", 2);
        ensure(workspaceId, "cloud_backup", "NOT_CONNECTED", 3);
    }

    private void ensure(UUID workspaceId, String feature, String status, int orderHint) {
        jdbc.sql("""
                        INSERT INTO fa_entitlement (id, workspace_id, feature, status, source)
                        SELECT :id, :workspaceId, :feature, :status, 'LOCAL_DEFAULT'
                        WHERE NOT EXISTS (
                            SELECT 1 FROM fa_entitlement
                            WHERE workspace_id = :workspaceId AND feature = :feature AND deleted_at IS NULL
                        )
                        """)
                .param("id", UUID.randomUUID())
                .param("workspaceId", workspaceId)
                .param("feature", feature)
                .param("status", status)
                .update();
    }

    /** 当前生效的 feature 状态；没有行时按 NOT_CONNECTED 处理（安全默认）。 */
    public String findStatus(UUID workspaceId, String feature) {
        return jdbc.sql("""
                        SELECT status FROM fa_entitlement
                        WHERE workspace_id = :workspaceId AND feature = :feature AND deleted_at IS NULL
                        """)
                .param("workspaceId", workspaceId)
                .param("feature", feature)
                .query(String.class)
                .optional()
                .orElse("NOT_CONNECTED");
    }

    public List<Entitlement> listByWorkspace(UUID workspaceId) {
        return jdbc.sql("""
                        SELECT id, workspace_id, feature, status, source, created_at, updated_at
                        FROM fa_entitlement
                        WHERE workspace_id = :workspaceId AND deleted_at IS NULL
                        ORDER BY CASE feature
                                     WHEN 'local_core' THEN 0
                                     WHEN 'local_agent' THEN 1
                                     WHEN 'cloud_sync' THEN 2
                                     WHEN 'cloud_backup' THEN 3
                                     ELSE 4
                                 END, feature
                        """)
                .param("workspaceId", workspaceId)
                .query(this::mapEntitlement)
                .list();
    }

    private Entitlement mapEntitlement(ResultSet rs, int rowNum) throws SQLException {
        return new Entitlement(
                rs.getObject("id", UUID.class),
                rs.getObject("workspace_id", UUID.class),
                rs.getString("feature"),
                rs.getString("status"),
                rs.getString("source"),
                AccountRepository.toInstant(rs.getObject("created_at", OffsetDateTime.class)),
                AccountRepository.toInstant(rs.getObject("updated_at", OffsetDateTime.class)));
    }
}