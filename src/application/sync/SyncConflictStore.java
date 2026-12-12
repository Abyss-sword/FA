package application.sync;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import storage.Database;
import storage.StorageException;

/**
 * V21 {@code sync_conflict} 本地冲突日志：同实体同 revision 不同内容时保留双方，
 * 原始记录不动，派生记录以确定性 UUID 导入，并在这里留下可审计指针。
 */
public final class SyncConflictStore {

    public static final String ENTITY_SESSION = "SESSION";
    public static final String ENTITY_SCHEDULE = "SCHEDULE";
    public static final String REASON_SESSION_CONTENT_MISMATCH = "SESSION_CONTENT_MISMATCH";
    public static final String REASON_LOCAL_EXISTS_WITHOUT_RECEIPT = "LOCAL_EXISTS_WITHOUT_RECEIPT";

    /** 冲突日志行。 */
    public record Conflict(long id, String workspaceId, String entityType, String entityId,
                           String localUuid, Long remoteServerSeq, String remoteSha256,
                           String existingSha256, String reason, String createdAt) {
    }

    /**
     * 记录一条冲突；同 (workspace, type, entity, localUuid) 幂等去重。
     *
     * @return true 表示新写入，false 表示已存在（重放）
     */
    public boolean record(String workspaceId, String entityType, String entityId, String localUuid,
                          Long remoteServerSeq, String remoteSha256, String existingSha256,
                          String reason, String createdAt) {
        if (workspaceId == null || workspaceId.isBlank()) {
            throw new SyncException(SyncException.Code.INVALID_ARGUMENT, "workspaceId 不能为空");
        }
        if (entityType == null || entityType.isBlank() || entityId == null || entityId.isBlank()
                || localUuid == null || localUuid.isBlank()) {
            throw new SyncException(SyncException.Code.INVALID_ARGUMENT, "冲突身份字段不能为空");
        }
        return Database.inTransaction(connection -> {
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT OR IGNORE INTO sync_conflict (workspace_id, entity_type, entity_id,"
                            + " local_uuid, remote_server_seq, remote_sha256, existing_sha256,"
                            + " reason, created_at) VALUES (?,?,?,?,?,?,?,?,?)")) {
                insert.setString(1, workspaceId.trim());
                insert.setString(2, entityType.trim());
                insert.setString(3, entityId.trim());
                insert.setString(4, localUuid.trim());
                if (remoteServerSeq == null) {
                    insert.setNull(5, java.sql.Types.BIGINT);
                } else {
                    insert.setLong(5, remoteServerSeq);
                }
                insert.setString(6, remoteSha256);
                insert.setString(7, existingSha256);
                insert.setString(8, reason);
                insert.setString(9, createdAt == null ? java.time.Instant.now().toString()
                        : createdAt);
                return insert.executeUpdate() > 0;
            }
        }, "写入同步冲突日志失败");
    }

    /** 当前工作区冲突数量。 */
    public int count(String workspaceId) {
        if (workspaceId == null || workspaceId.isBlank()) {
            return 0;
        }
        try (Connection connection = Database.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT COUNT(*) FROM sync_conflict WHERE workspace_id = ?")) {
            statement.setString(1, workspaceId);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        } catch (SQLException e) {
            throw new StorageException("读取同步冲突数量失败", e);
        }
    }

    /** 最近冲突（按创建时间倒序）。 */
    public List<Conflict> list(String workspaceId, int limit) {
        List<Conflict> result = new ArrayList<>();
        if (workspaceId == null || workspaceId.isBlank()) {
            return result;
        }
        int pageSize = Math.max(1, Math.min(500, limit));
        try (Connection connection = Database.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT id, workspace_id, entity_type, entity_id, local_uuid,"
                             + " remote_server_seq, remote_sha256, existing_sha256, reason,"
                             + " created_at FROM sync_conflict WHERE workspace_id = ?"
                             + " ORDER BY created_at DESC, id DESC LIMIT ?")) {
            statement.setString(1, workspaceId);
            statement.setInt(2, pageSize);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    long seq = rs.getLong("remote_server_seq");
                    Long remoteSeq = rs.wasNull() ? null : seq;
                    result.add(new Conflict(rs.getLong("id"), rs.getString("workspace_id"),
                            rs.getString("entity_type"), rs.getString("entity_id"),
                            rs.getString("local_uuid"), remoteSeq, rs.getString("remote_sha256"),
                            rs.getString("existing_sha256"), rs.getString("reason"),
                            rs.getString("created_at")));
                }
            }
            return result;
        } catch (SQLException e) {
            throw new StorageException("读取同步冲突日志失败", e);
        }
    }
}
