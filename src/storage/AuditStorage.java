package storage;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * M2 审计事件（audit_event）持久化：任何提案应用/撤销都应留下不可变记录。
 *
 * <p>事件只追加，不更新、不删除；before/after 存 JSON 摘要（不含敏感凭据）。
 */
public final class AuditStorage {

    /** 一条审计事件。 */
    public record AuditEvent(String id, String at, String actor, String action, String entity,
                             String entityId, String beforeJson, String afterJson,
                             String proposalId, String requestId) {
    }

    /** 追加一条审计事件。 */
    public void append(AuditEvent event) {
        if (event == null || event.id() == null || event.id().isBlank() || event.action() == null) {
            throw new StorageException("审计事件缺少 id/action");
        }
        Database.inTransaction(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO audit_event(id, at, actor, action, entity, entity_id, before_json," +
                            " after_json, proposal_id, request_id) VALUES (?,?,?,?,?,?,?,?,?,?)")) {
                ps.setString(1, event.id());
                ps.setString(2, event.at());
                ps.setString(3, event.actor());
                ps.setString(4, event.action());
                ps.setString(5, event.entity());
                ps.setString(6, event.entityId());
                ps.setString(7, event.beforeJson());
                ps.setString(8, event.afterJson());
                ps.setString(9, event.proposalId());
                ps.setString(10, event.requestId());
                ps.executeUpdate();
            }
            return null;
        }, "写入审计事件失败");
    }

    /** 最近审计事件（按时间倒序）。 */
    public List<AuditEvent> recent(int limit) {
        List<AuditEvent> result = new ArrayList<>();
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     "SELECT id, at, actor, action, entity, entity_id, before_json, after_json," +
                             " proposal_id, request_id FROM audit_event ORDER BY at DESC LIMIT ?")) {
            ps.setInt(1, Math.max(1, limit));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    result.add(new AuditEvent(rs.getString("id"), rs.getString("at"),
                            rs.getString("actor"), rs.getString("action"), rs.getString("entity"),
                            rs.getString("entity_id"), rs.getString("before_json"),
                            rs.getString("after_json"), rs.getString("proposal_id"),
                            rs.getString("request_id")));
                }
            }
        } catch (SQLException e) {
            throw new StorageException("读取审计事件失败", e);
        }
        return result;
    }
}