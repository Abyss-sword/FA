package storage;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * M2 推荐（Recommendation）持久化：可追溯算法版本、证据、置信度与状态。
 *
 * <p>表结构由 DB-01 v8 迁移创建；本类只做读写，不生成业务规则。
 * 状态：ACTIVE / DISMISSED / ACCEPTED / EXPIRED / SUPERSEDED。
 */
public final class RecommendationStorage {

    public static final String STATUS_ACTIVE = "ACTIVE";
    public static final String STATUS_DISMISSED = "DISMISSED";
    public static final String STATUS_ACCEPTED = "ACCEPTED";
    public static final String STATUS_EXPIRED = "EXPIRED";

    /** 一条推荐快照。payloadJson 为完整推荐信封（含 decision/reasonCodes/evidenceRefs 等）。 */
    public record StoredRecommendation(String id, String profileId, String type, String decision,
                                       String payloadJson, String evidenceJson, String algorithmVersion,
                                       String confidence, String status, String createdAt, String expiresAt,
                                       String proposalId) {
    }

    private static final String INSERT_SQL = """
        INSERT INTO recommendation(id, profile_id, type, decision, payload_json, evidence_json,
            algorithm_version, confidence, status, created_at, expires_at, proposal_id)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
        """;

    private static final String SELECT_SQL = """
        SELECT id, profile_id, type, decision, payload_json, evidence_json, algorithm_version,
               confidence, status, created_at, expires_at, proposal_id
        FROM recommendation
        """;

    private static final String DEFAULT_PROFILE = "00000000-0000-0000-0000-000000000001";

    /** 保存或覆盖同 id 推荐（幂等重试安全）。 */
    public void save(StoredRecommendation recommendation) {
        if (recommendation == null || recommendation.id() == null || recommendation.id().isBlank()) {
            throw new StorageException("推荐 id 不能为空");
        }
        Database.inTransaction(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT OR REPLACE INTO recommendation" +
                            "(id, profile_id, type, decision, payload_json, evidence_json," +
                            " algorithm_version, confidence, status, created_at, expires_at, proposal_id)" +
                            " VALUES (?,?,?,?,?,?,?,?,?,?,?,?)")) {
                ps.setString(1, recommendation.id());
                ps.setString(2, blankToDefault(recommendation.profileId()));
                ps.setString(3, recommendation.type());
                ps.setString(4, recommendation.decision());
                ps.setString(5, recommendation.payloadJson());
                ps.setString(6, recommendation.evidenceJson());
                ps.setString(7, recommendation.algorithmVersion());
                ps.setString(8, recommendation.confidence());
                ps.setString(9, recommendation.status());
                ps.setString(10, recommendation.createdAt());
                ps.setString(11, recommendation.expiresAt());
                ps.setString(12, recommendation.proposalId());
                ps.executeUpdate();
            }
            return null;
        }, "保存推荐失败：" + recommendation.id());
    }

    public Optional<StoredRecommendation> find(String id) {
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(SELECT_SQL + " WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(read(rs)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new StorageException("读取推荐失败：" + id, e);
        }
    }

    /** 按状态列出（按创建时间倒序）；ACTIVE 默认过滤过期项。 */
    public List<StoredRecommendation> listByStatus(String status, int limit) {
        String sql = SELECT_SQL + " WHERE status = ? ORDER BY created_at DESC LIMIT ?";
        List<StoredRecommendation> result = new ArrayList<>();
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, status);
            ps.setInt(2, Math.max(1, limit));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    result.add(read(rs));
                }
            }
        } catch (SQLException e) {
            throw new StorageException("读取推荐列表失败", e);
        }
        return result;
    }

    public List<StoredRecommendation> active(int limit) {
        return listByStatus(STATUS_ACTIVE, limit);
    }

    /** 更新状态（幂等）；不存在返回 false。 */
    public boolean updateStatus(String id, String status) {
        return Database.inTransaction(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "UPDATE recommendation SET status = ? WHERE id = ?")) {
                ps.setString(1, status);
                ps.setString(2, id);
                return ps.executeUpdate() > 0;
            }
        }, "更新推荐状态失败：" + id);
    }

    private static StoredRecommendation read(ResultSet rs) throws SQLException {
        return new StoredRecommendation(rs.getString("id"), rs.getString("profile_id"),
                rs.getString("type"), rs.getString("decision"), rs.getString("payload_json"),
                rs.getString("evidence_json"), rs.getString("algorithm_version"),
                rs.getString("confidence"), rs.getString("status"), rs.getString("created_at"),
                rs.getString("expires_at"), rs.getString("proposal_id"));
    }

    private static String blankToDefault(String value) {
        return value == null || value.isBlank() ? DEFAULT_PROFILE : value;
    }
}