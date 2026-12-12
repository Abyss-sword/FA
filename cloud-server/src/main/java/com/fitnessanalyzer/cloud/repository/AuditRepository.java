package com.fitnessanalyzer.cloud.repository;

import com.fitnessanalyzer.cloud.domain.AuditEvent;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class AuditRepository {

    private final JdbcClient jdbc;

    public AuditRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(UUID id, UUID actorAccountId, String action, String resourceType,
            String resourceId, UUID workspaceId, String outcome, String requestId, String detailJson) {
        jdbc.sql("""
                        INSERT INTO fa_audit_event
                            (id, actor_account_id, action, resource_type, resource_id, workspace_id,
                             outcome, request_id, detail)
                        VALUES (:id, :actorAccountId, :action, :resourceType, :resourceId, :workspaceId,
                                :outcome, :requestId, CAST(:detail AS jsonb))
                        """)
                .param("id", id)
                .param("actorAccountId", actorAccountId)
                .param("action", action)
                .param("resourceType", resourceType)
                .param("resourceId", resourceId)
                .param("workspaceId", workspaceId)
                .param("outcome", outcome)
                .param("requestId", requestId)
                .param("detail", detailJson)
                .update();
    }

    public List<AuditEvent> listForActor(UUID actorAccountId, int limit, int offset) {
        return jdbc.sql("""
                        SELECT id, actor_account_id, action, resource_type, resource_id, workspace_id,
                               outcome, request_id, detail::text AS detail_text, created_at
                        FROM fa_audit_event
                        WHERE actor_account_id = :actorAccountId AND deleted_at IS NULL
                        ORDER BY created_at DESC, id DESC
                        LIMIT :limit OFFSET :offset
                        """)
                .param("actorAccountId", actorAccountId)
                .param("limit", limit)
                .param("offset", offset)
                .query(this::mapAudit)
                .list();
    }

    public long countForActor(UUID actorAccountId) {
        Long count = jdbc.sql("""
                        SELECT count(*)
                        FROM fa_audit_event
                        WHERE actor_account_id = :actorAccountId AND deleted_at IS NULL
                        """)
                .param("actorAccountId", actorAccountId)
                .query(Long.class)
                .single();
        return count == null ? 0L : count;
    }

    private AuditEvent mapAudit(ResultSet rs, int rowNum) throws SQLException {
        return new AuditEvent(
                rs.getObject("id", UUID.class),
                rs.getObject("actor_account_id", UUID.class),
                rs.getString("action"),
                rs.getString("resource_type"),
                rs.getString("resource_id"),
                rs.getObject("workspace_id", UUID.class),
                rs.getString("outcome"),
                rs.getString("request_id"),
                rs.getString("detail_text"),
                AccountRepository.toInstant(rs.getObject("created_at", OffsetDateTime.class)));
    }
}
