package com.fitnessanalyzer.cloud.repository;

import com.fitnessanalyzer.cloud.domain.SyncRecord;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * {@code fa_sync_record} 访问。所有查询都以 workspace_id 作为第一限定条件；
 * server_seq 是数据库全局单调序号，按 workspace 取最大值作为同步上界。
 */
@Repository
public class SyncRecordRepository {

    private static final String COLUMNS = """
            id, workspace_id, entity_type, entity_id, revision, deleted, origin_device_id,
            client_created_at, payload, content_sha256, server_seq, stored_at
            """;

    private final JdbcClient jdbc;

    public SyncRecordRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 事务级 advisory lock：同一 (workspace, entityType, entityId, revision) 的并发 push
     * 串行化，保证 STORED/DUPLICATE/CONFLICT 判定与插入一致。调用方必须处于事务中。
     */
    public void lock(String key) {
        // PostgreSQL void return type: consume the row without reading the column value.
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))")
                .param("key", key)
                .query((rs, rowNum) -> Boolean.TRUE)
                .list();
    }

    /** 已有内容哈希与该实体 revision 的全部 server_seq（冲突双方都保留）。 */
    public List<EntityVersion> findVersions(UUID workspaceId, String entityType, String entityId,
            int revision) {
        return jdbc.sql("""
                        SELECT content_sha256, server_seq
                        FROM fa_sync_record
                        WHERE workspace_id = :workspaceId
                          AND entity_type = :entityType
                          AND entity_id = :entityId
                          AND revision = :revision
                        ORDER BY server_seq
                        """)
                .param("workspaceId", workspaceId)
                .param("entityType", entityType)
                .param("entityId", entityId)
                .param("revision", revision)
                .query((rs, rowNum) -> new EntityVersion(rs.getString("content_sha256"),
                        rs.getLong("server_seq")))
                .list();
    }

    public Optional<Long> findSeqByContent(UUID workspaceId, String entityType, String entityId,
            int revision, String contentSha256) {
        return jdbc.sql("""
                        SELECT server_seq
                        FROM fa_sync_record
                        WHERE workspace_id = :workspaceId
                          AND entity_type = :entityType
                          AND entity_id = :entityId
                          AND revision = :revision
                          AND content_sha256 = :contentSha256
                        """)
                .param("workspaceId", workspaceId)
                .param("entityType", entityType)
                .param("entityId", entityId)
                .param("revision", revision)
                .param("contentSha256", contentSha256)
                .query(Long.class)
                .optional();
    }

    /**
     * 插入一条记录。唯一键冲突（相同内容重放）返回 empty，由调用方按 DUPLICATE 处理；
     * 相同 entity+revision 不同内容会插入成第二条（冲突保留双方）。
     */
    public Optional<Long> insert(UUID id, UUID workspaceId, String entityType, String entityId,
            int revision, boolean deleted, UUID originDeviceId, java.time.Instant clientCreatedAt,
            String payload, String contentSha256) {
        return jdbc.sql("""
                        INSERT INTO fa_sync_record
                            (id, workspace_id, entity_type, entity_id, revision, deleted,
                             origin_device_id, client_created_at, payload, content_sha256)
                        VALUES (:id, :workspaceId, :entityType, :entityId, :revision, :deleted,
                                :originDeviceId, CAST(:clientCreatedAt AS timestamptz),
                                :payload, :contentSha256)
                        ON CONFLICT (workspace_id, entity_type, entity_id, revision, content_sha256)
                            DO NOTHING
                        RETURNING server_seq
                        """)
                .param("id", id)
                .param("workspaceId", workspaceId)
                .param("entityType", entityType)
                .param("entityId", entityId)
                .param("revision", revision)
                .param("deleted", deleted)
                .param("originDeviceId", originDeviceId)
                .param("clientCreatedAt", clientCreatedAt == null ? null : clientCreatedAt.toString())
                .param("payload", payload)
                .param("contentSha256", contentSha256)
                .query(Long.class)
                .optional();
    }

    public List<SyncRecord> listAfter(UUID workspaceId, long afterSeq, int limit) {
        return jdbc.sql("SELECT " + COLUMNS + """
                        FROM fa_sync_record
                        WHERE workspace_id = :workspaceId AND server_seq > :afterSeq
                        ORDER BY server_seq
                        LIMIT :limit
                        """)
                .param("workspaceId", workspaceId)
                .param("afterSeq", afterSeq)
                .param("limit", limit)
                .query(this::map)
                .list();
    }

    /** 该 workspace 已存储记录的最大 server_seq；空工作区为 0。 */
    public long maxServerSeq(UUID workspaceId) {
        Long max = jdbc.sql("""
                        SELECT COALESCE(MAX(server_seq), 0) FROM fa_sync_record
                        WHERE workspace_id = :workspaceId
                        """)
                .param("workspaceId", workspaceId)
                .query(Long.class)
                .single();
        return max == null ? 0L : max;
    }

    private SyncRecord map(ResultSet rs, int rowNum) throws SQLException {
        return new SyncRecord(
                rs.getObject("id", UUID.class),
                rs.getObject("workspace_id", UUID.class),
                rs.getString("entity_type"),
                rs.getString("entity_id"),
                rs.getInt("revision"),
                rs.getBoolean("deleted"),
                rs.getObject("origin_device_id", UUID.class),
                AccountRepository.toInstant(rs.getObject("client_created_at", OffsetDateTime.class)),
                rs.getString("payload"),
                rs.getString("content_sha256"),
                rs.getLong("server_seq"),
                AccountRepository.toInstant(rs.getObject("stored_at", OffsetDateTime.class)));
    }

    public record EntityVersion(String contentSha256, long serverSeq) {
    }
}