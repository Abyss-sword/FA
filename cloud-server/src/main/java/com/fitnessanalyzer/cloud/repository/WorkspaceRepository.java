package com.fitnessanalyzer.cloud.repository;

import com.fitnessanalyzer.cloud.domain.Workspace;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class WorkspaceRepository {

    private static final String COLUMNS = """
            w.id, w.client_workspace_id, w.owner_account_id, w.display_name, w.schema_version,
            w.state, w.created_at, w.updated_at, w.deleted_at
            """;

    private final JdbcClient jdbc;

    public WorkspaceRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Workspace> findById(UUID workspaceId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM fa_workspace w WHERE w.id = :id")
                .param("id", workspaceId)
                .query((rs, rowNum) -> mapWorkspace(rs, null))
                .optional();
    }

    public Optional<Workspace> findByClientWorkspaceId(String clientWorkspaceId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM fa_workspace w WHERE w.client_workspace_id = :clientId")
                .param("clientId", clientWorkspaceId)
                .query((rs, rowNum) -> mapWorkspace(rs, null))
                .optional();
    }

    public List<Workspace> listForAccount(UUID accountId) {
        return jdbc.sql("""
                        SELECT w.id, w.client_workspace_id, w.owner_account_id, w.display_name,
                               w.schema_version, w.state, w.created_at, w.updated_at, w.deleted_at,
                               m.role
                        FROM fa_workspace w
                        JOIN fa_workspace_membership m ON m.workspace_id = w.id
                        WHERE m.account_id = :accountId
                          AND m.state = 'ACTIVE' AND m.deleted_at IS NULL
                          AND w.state = 'ACTIVE' AND w.deleted_at IS NULL
                        ORDER BY w.created_at DESC, w.id
                        """)
                .param("accountId", accountId)
                .query((rs, rowNum) -> mapWorkspace(rs, rs.getString("role")))
                .list();
    }

    public void insert(UUID id, String clientWorkspaceId, UUID ownerAccountId, String displayName,
            int schemaVersion) {
        jdbc.sql("""
                        INSERT INTO fa_workspace
                            (id, client_workspace_id, owner_account_id, display_name, schema_version, state)
                        VALUES (:id, :clientId, :ownerId, :displayName, :schemaVersion, 'ACTIVE')
                        """)
                .param("id", id)
                .param("clientId", clientWorkspaceId)
                .param("ownerId", ownerAccountId)
                .param("displayName", displayName)
                .param("schemaVersion", schemaVersion)
                .update();
    }

    /** Re-activates an UNBOUND workspace after the same owner registers it again. */
    public void reactivate(UUID id, String displayName, int schemaVersion) {
        jdbc.sql("""
                        UPDATE fa_workspace
                        SET state = 'ACTIVE',
                            deleted_at = NULL,
                            display_name = :displayName,
                            schema_version = :schemaVersion,
                            revision = revision + 1,
                            updated_at = now()
                        WHERE id = :id
                        """)
                .param("id", id)
                .param("displayName", displayName)
                .param("schemaVersion", schemaVersion)
                .update();
    }

    /** Local-only unbind: the row is soft-deleted, never physically removed. */
    public void unbind(UUID id) {
        jdbc.sql("""
                        UPDATE fa_workspace
                        SET state = 'UNBOUND',
                            deleted_at = now(),
                            revision = revision + 1,
                            updated_at = now()
                        WHERE id = :id
                        """)
                .param("id", id)
                .update();
    }

    private Workspace mapWorkspace(ResultSet rs, String role) throws SQLException {
        return new Workspace(
                rs.getObject("id", UUID.class),
                rs.getString("client_workspace_id"),
                rs.getObject("owner_account_id", UUID.class),
                rs.getString("display_name"),
                rs.getInt("schema_version"),
                rs.getString("state"),
                role,
                AccountRepository.toInstant(rs.getObject("created_at", OffsetDateTime.class)),
                AccountRepository.toInstant(rs.getObject("updated_at", OffsetDateTime.class)),
                AccountRepository.toInstant(rs.getObject("deleted_at", OffsetDateTime.class)));
    }
}
