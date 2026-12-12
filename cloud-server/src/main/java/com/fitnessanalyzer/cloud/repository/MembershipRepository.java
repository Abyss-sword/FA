package com.fitnessanalyzer.cloud.repository;

import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class MembershipRepository {

    private final JdbcClient jdbc;

    public MembershipRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Creates the OWNER membership or restores a previously revoked one. */
    public void ensureOwner(UUID workspaceId, UUID accountId) {
        jdbc.sql("""
                        INSERT INTO fa_workspace_membership (id, workspace_id, account_id, role, state)
                        VALUES (:id, :workspaceId, :accountId, 'OWNER', 'ACTIVE')
                        ON CONFLICT (workspace_id, account_id) WHERE deleted_at IS NULL
                        DO UPDATE SET role = 'OWNER',
                                      state = 'ACTIVE',
                                      revoked_at = NULL,
                                      updated_at = now()
                        """)
                .param("id", UUID.randomUUID())
                .param("workspaceId", workspaceId)
                .param("accountId", accountId)
                .update();
    }

    public Optional<String> findActiveRole(UUID workspaceId, UUID accountId) {
        return jdbc.sql("""
                        SELECT role
                        FROM fa_workspace_membership
                        WHERE workspace_id = :workspaceId AND account_id = :accountId
                          AND state = 'ACTIVE' AND deleted_at IS NULL
                        """)
                .param("workspaceId", workspaceId)
                .param("accountId", accountId)
                .query(String.class)
                .optional();
    }

    public void revokeAllForWorkspace(UUID workspaceId) {
        jdbc.sql("""
                        UPDATE fa_workspace_membership
                        SET state = 'REVOKED', revoked_at = now(), updated_at = now()
                        WHERE workspace_id = :workspaceId AND state = 'ACTIVE'
                        """)
                .param("workspaceId", workspaceId)
                .update();
    }
}
