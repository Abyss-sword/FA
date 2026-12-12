package storage;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * M2 动作提案（ActionProposal）持久化：DRAFT → AWAITING_CONFIRMATION → APPLIED / REJECTED / EXPIRED / CONFLICT。
 *
 * <p>提案只描述「如果用户确认将要发生什么」，本类不执行任何业务写入；
 * 应用由 application.ProposalService 在单事务中完成并写 audit_event。</p>
 *
 * <p>v15 起记录决策/目标/证据/策略版本/来源/父提案：旧行没有这些列值时读取为
 * {@code origin='LEGACY'}、空证据、无决策关联，保证旧提案可继续查看与确认。</p>
 */
public final class ProposalStorage {

    public static final String STATE_DRAFT = "DRAFT";
    public static final String STATE_AWAITING = "AWAITING_CONFIRMATION";
    public static final String STATE_APPLIED = "APPLIED";
    public static final String STATE_REJECTED = "REJECTED";
    public static final String STATE_EXPIRED = "EXPIRED";
    public static final String STATE_CONFLICT = "CONFLICT";

    public static final String ORIGIN_LEGACY = "LEGACY";

    /** 一条提案快照。payloadJson 为结构化操作参数（由 ProposalService 定义 schema）。 */
    public record StoredProposal(String id, String profileId, String kind, String payloadJson,
                                 String payloadHash, Long expectedRevision, String state,
                                 String createdAt, String resolvedAt, String appliedEntity,
                                 String appliedEntityId, String undoRef,
                                 String decisionId, String goalId, Integer goalRevision,
                                 String evidenceJson, String policyVersion, String origin,
                                 String parentProposalId) {

        /** 兼容 v15 之前的 13 参数构造：新列取安全默认（旧提案 = LEGACY）。 */
        public StoredProposal(String id, String profileId, String kind, String payloadJson,
                              String payloadHash, Long expectedRevision, String state,
                              String createdAt, String resolvedAt, String appliedEntity,
                              String appliedEntityId, String undoRef) {
            this(id, profileId, kind, payloadJson, payloadHash, expectedRevision, state,
                    createdAt, resolvedAt, appliedEntity, appliedEntityId, undoRef,
                    null, null, null, "[]", "", ORIGIN_LEGACY, null);
        }

        public StoredProposal {
            origin = origin == null || origin.isBlank()
                    ? ORIGIN_LEGACY : origin.trim().toUpperCase(Locale.ROOT);
            evidenceJson = evidenceJson == null || evidenceJson.isBlank() ? "[]" : evidenceJson;
            policyVersion = policyVersion == null ? "" : policyVersion;
        }
    }

    private static final String SELECT_SQL = """
        SELECT id, profile_id, kind, payload_json, payload_hash, expected_revision, state,
               created_at, resolved_at, applied_entity, applied_entity_id, undo_ref,
               decision_id, goal_id, goal_revision, evidence_json, policy_version, origin,
               parent_proposal_id
        FROM action_proposal
        """;

    private static final String DEFAULT_PROFILE = Database.DEFAULT_PROFILE_ID;

    /** 保存提案（同 id 覆盖，便于重试与测试；正式应用状态仍由 CAS 更新保护）。 */
    public void save(StoredProposal proposal) {
        if (proposal == null || proposal.id() == null || proposal.id().isBlank()) {
            throw new StorageException("提案 id 不能为空");
        }
        Database.inTransaction(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT OR REPLACE INTO action_proposal" +
                            "(id, profile_id, kind, payload_json, payload_hash, expected_revision, state," +
                            " created_at, resolved_at, applied_entity, applied_entity_id, undo_ref," +
                            " decision_id, goal_id, goal_revision, evidence_json, policy_version, origin," +
                            " parent_proposal_id)" +
                            " VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
                ps.setString(1, proposal.id());
                ps.setString(2, proposal.profileId() == null || proposal.profileId().isBlank()
                        ? DEFAULT_PROFILE : proposal.profileId());
                ps.setString(3, proposal.kind());
                ps.setString(4, proposal.payloadJson());
                ps.setString(5, proposal.payloadHash());
                if (proposal.expectedRevision() == null) {
                    ps.setNull(6, java.sql.Types.INTEGER);
                } else {
                    ps.setLong(6, proposal.expectedRevision());
                }
                ps.setString(7, proposal.state());
                ps.setString(8, proposal.createdAt());
                ps.setString(9, proposal.resolvedAt());
                ps.setString(10, proposal.appliedEntity());
                ps.setString(11, proposal.appliedEntityId());
                ps.setString(12, proposal.undoRef());
                ps.setString(13, proposal.decisionId());
                ps.setString(14, proposal.goalId());
                if (proposal.goalRevision() == null) {
                    ps.setNull(15, java.sql.Types.INTEGER);
                } else {
                    ps.setInt(15, proposal.goalRevision());
                }
                ps.setString(16, proposal.evidenceJson());
                ps.setString(17, proposal.policyVersion());
                ps.setString(18, proposal.origin());
                ps.setString(19, proposal.parentProposalId());
                ps.executeUpdate();
            }
            return null;
        }, "保存提案失败：" + proposal.id());
    }

    public Optional<StoredProposal> find(String id) {
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(SELECT_SQL + " WHERE id = ?")) {
            ps.setString(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(read(rs)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new StorageException("读取提案失败：" + id, e);
        }
    }

    public List<StoredProposal> listByState(String state, int limit) {
        List<StoredProposal> result = new ArrayList<>();
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     SELECT_SQL + " WHERE state = ? ORDER BY created_at DESC LIMIT ?")) {
            ps.setString(1, state);
            ps.setInt(2, Math.max(1, limit));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    result.add(read(rs));
                }
            }
        } catch (SQLException e) {
            throw new StorageException("读取提案列表失败", e);
        }
        return result;
    }

    /** 某决策关联的提案（按创建时间倒序；只读）。 */
    public List<StoredProposal> findByDecision(String decisionId, int limit) {
        List<StoredProposal> result = new ArrayList<>();
        if (decisionId == null || decisionId.isBlank()) {
            return result;
        }
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     SELECT_SQL + " WHERE decision_id = ? ORDER BY created_at DESC LIMIT ?")) {
            ps.setString(1, decisionId);
            ps.setInt(2, Math.max(1, Math.min(limit, 200)));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    result.add(read(rs));
                }
            }
        } catch (SQLException e) {
            throw new StorageException("读取决策关联提案失败", e);
        }
        return result;
    }

    /** 某决策当前待确认提案；没有返回 empty。 */
    public Optional<StoredProposal> findActiveByDecision(String decisionId) {
        if (decisionId == null || decisionId.isBlank()) {
            return Optional.empty();
        }
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     SELECT_SQL + " WHERE decision_id = ? AND state = ?"
                             + " ORDER BY created_at DESC LIMIT 1")) {
            ps.setString(1, decisionId);
            ps.setString(2, STATE_AWAITING);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(read(rs)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new StorageException("读取决策待确认提案失败", e);
        }
    }

    /** 仅当当前状态为 expectedState 时更新，返回是否更新成功（CAS）。 */
    public boolean transition(String id, String expectedState, String newState, String resolvedAt,
                              String appliedEntity, String appliedEntityId, String undoRef) {
        return Database.inTransaction(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "UPDATE action_proposal SET state = ?, resolved_at = ?, applied_entity = ?," +
                            " applied_entity_id = ?, undo_ref = ? WHERE id = ? AND state = ?")) {
                ps.setString(1, newState);
                ps.setString(2, resolvedAt);
                ps.setString(3, appliedEntity);
                ps.setString(4, appliedEntityId);
                ps.setString(5, undoRef);
                ps.setString(6, id);
                ps.setString(7, expectedState);
                return ps.executeUpdate() > 0;
            }
        }, "更新提案状态失败：" + id);
    }

    /** SHA-256 十六进制摘要，用于 payloadHash 防篡改与冲突诊断。 */
    public static String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest((text == null ? "" : text)
                    .getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new StorageException("SHA-256 不可用", e);
        }
    }

    private static StoredProposal read(ResultSet rs) throws SQLException {
        long revision = rs.getLong("expected_revision");
        Long expectedRevision = rs.wasNull() ? null : revision;
        long goalRevision = rs.getLong("goal_revision");
        Integer goalRevisionValue = rs.wasNull() ? null : (int) goalRevision;
        String origin = rs.getString("origin");
        return new StoredProposal(rs.getString("id"), rs.getString("profile_id"),
                rs.getString("kind"), rs.getString("payload_json"), rs.getString("payload_hash"),
                expectedRevision, rs.getString("state"), rs.getString("created_at"),
                rs.getString("resolved_at"), rs.getString("applied_entity"),
                rs.getString("applied_entity_id"), rs.getString("undo_ref"),
                rs.getString("decision_id"), rs.getString("goal_id"), goalRevisionValue,
                rs.getString("evidence_json"), rs.getString("policy_version"),
                origin == null || origin.isBlank() ? ORIGIN_LEGACY : origin,
                rs.getString("parent_proposal_id"));
    }
}
