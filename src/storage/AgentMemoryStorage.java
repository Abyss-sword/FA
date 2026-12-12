package storage;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * M4 Agent 长期记忆（agent_memory，schema v11）持久化。
 *
 * <p>设计约束（§6.7 MEM-01）：</p>
 * <ul>
 *   <li>记忆与业务事实（训练/饮食/身体数据）分离，本表只存用户/规则确认后的记忆条目；</li>
 *   <li>同一档案 + 类别 + 键唯一（v11 唯一索引）；软删除保留行以便审计与备份说明；</li>
 *   <li>revision 从 1 开始，所有更新都是 CAS（WHERE revision = ?），并发冲突由调用方处理；</li>
 *   <li>本类不做业务判断、不写 audit_event，语义在 {@code agent.MemoryService}。</li>
 * </ul>
 *
 * <p>表由 {@code storage.migration.V11AgentMemoryMigration} 创建；本类只读写。</p>
 */
public final class AgentMemoryStorage {

    /** 一条记忆行（deletedAt 非空表示软删除）。 */
    public record StoredMemory(String id, String profileId, String category, String memoryKey,
                               String value, String source, String confidence, String createdAt,
                               String updatedAt, String deletedAt, long revision) {

        /** 是否已软删除。 */
        public boolean deleted() {
            return deletedAt != null && !deletedAt.isBlank();
        }
    }

    private static final String COLUMNS = "id, profile_id, category, memory_key, value, source,"
            + " confidence, created_at, updated_at, deleted_at, revision";

    /** 新增一条记忆；唯一约束冲突抛 {@link StorageException}。 */
    public void insert(StoredMemory memory) {
        requireValid(memory);
        Database.inTransaction(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO agent_memory(" + COLUMNS + ") VALUES (?,?,?,?,?,?,?,?,?,?,?)")) {
                bind(ps, memory);
                ps.executeUpdate();
            }
            return null;
        }, "保存 Agent 记忆失败：" + memory.id());
    }

    /** 按 id 读取（包含软删除行）。 */
    public Optional<StoredMemory> find(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     "SELECT " + COLUMNS + " FROM agent_memory WHERE id = ?")) {
            ps.setString(1, id.trim());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(read(rs)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new StorageException("读取 Agent 记忆失败：" + id, e);
        }
    }

    /** 按唯一身份读取（包含软删除行；用于创建/复活判断）。 */
    public Optional<StoredMemory> findByKey(String profileId, String category, String memoryKey) {
        if (profileId == null || profileId.isBlank() || category == null || category.isBlank()
                || memoryKey == null || memoryKey.isBlank()) {
            return Optional.empty();
        }
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     "SELECT " + COLUMNS + " FROM agent_memory"
                             + " WHERE profile_id = ? AND category = ? AND memory_key = ?")) {
            ps.setString(1, profileId.trim());
            ps.setString(2, category.trim());
            ps.setString(3, memoryKey.trim());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(read(rs)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new StorageException("读取 Agent 记忆失败：" + category + "/" + memoryKey, e);
        }
    }

    /**
     * 列出某档案的记忆，按更新时间倒序。
     *
     * @param category       类别；null 表示全部
     * @param includeDeleted 是否包含软删除行
     * @param limit          上限（<=0 按 50）
     */
    public List<StoredMemory> list(String profileId, String category, boolean includeDeleted, int limit) {
        if (profileId == null || profileId.isBlank()) {
            return List.of();
        }
        StringBuilder sql = new StringBuilder("SELECT " + COLUMNS + " FROM agent_memory WHERE profile_id = ?");
        if (category != null && !category.isBlank()) {
            sql.append(" AND category = ?");
        }
        if (!includeDeleted) {
            sql.append(" AND deleted_at IS NULL");
        }
        sql.append(" ORDER BY updated_at DESC, id LIMIT ?");
        List<StoredMemory> result = new ArrayList<>();
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(sql.toString())) {
            int index = 1;
            ps.setString(index++, profileId.trim());
            if (category != null && !category.isBlank()) {
                ps.setString(index++, category.trim());
            }
            ps.setInt(index, Math.max(1, limit));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    result.add(read(rs));
                }
            }
        } catch (SQLException e) {
            throw new StorageException("读取 Agent 记忆列表失败", e);
        }
        return result;
    }

    /** CAS 更新未删除记忆的 value；返回是否命中（命中即 revision+1）。 */
    public boolean updateActiveValue(String id, long expectedRevision, String value, String updatedAt) {
        if (expectedRevision < 1) {
            throw new StorageException("expectedRevision 必须 >= 1");
        }
        return Database.inTransaction(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "UPDATE agent_memory SET value = ?, updated_at = ?, revision = revision + 1"
                            + " WHERE id = ? AND revision = ? AND deleted_at IS NULL")) {
                ps.setString(1, value);
                ps.setString(2, updatedAt);
                ps.setString(3, id);
                ps.setLong(4, expectedRevision);
                return ps.executeUpdate() > 0;
            }
        }, "更新 Agent 记忆失败：" + id);
    }

    /** CAS 复活软删除记忆（清空 deleted_at，更新值/来源/置信度）。 */
    public boolean resurrect(String id, long expectedRevision, String value, String source,
                             String confidence, String updatedAt) {
        if (expectedRevision < 1) {
            throw new StorageException("expectedRevision 必须 >= 1");
        }
        return Database.inTransaction(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "UPDATE agent_memory SET value = ?, source = ?, confidence = ?,"
                            + " deleted_at = NULL, updated_at = ?, revision = revision + 1"
                            + " WHERE id = ? AND revision = ? AND deleted_at IS NOT NULL")) {
                ps.setString(1, value);
                ps.setString(2, source);
                ps.setString(3, confidence);
                ps.setString(4, updatedAt);
                ps.setString(5, id);
                ps.setLong(6, expectedRevision);
                return ps.executeUpdate() > 0;
            }
        }, "复活 Agent 记忆失败：" + id);
    }

    /** CAS 软删除；返回是否命中（命中即 revision+1 并写 deleted_at）。 */
    public boolean softDelete(String id, long expectedRevision, String deletedAt) {
        if (expectedRevision < 1) {
            throw new StorageException("expectedRevision 必须 >= 1");
        }
        return Database.inTransaction(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "UPDATE agent_memory SET deleted_at = ?, updated_at = ?, revision = revision + 1"
                            + " WHERE id = ? AND revision = ? AND deleted_at IS NULL")) {
                ps.setString(1, deletedAt);
                ps.setString(2, deletedAt);
                ps.setString(3, id);
                ps.setLong(4, expectedRevision);
                return ps.executeUpdate() > 0;
            }
        }, "删除 Agent 记忆失败：" + id);
    }

    /** 某档案未删除记忆数。 */
    public long countActive(String profileId) {
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(
                     "SELECT COUNT(*) FROM agent_memory WHERE profile_id = ? AND deleted_at IS NULL")) {
            ps.setString(1, profileId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        } catch (SQLException e) {
            throw new StorageException("统计 Agent 记忆失败", e);
        }
    }

    private static void bind(PreparedStatement ps, StoredMemory memory) throws SQLException {
        ps.setString(1, memory.id());
        ps.setString(2, memory.profileId());
        ps.setString(3, memory.category());
        ps.setString(4, memory.memoryKey());
        ps.setString(5, memory.value());
        ps.setString(6, memory.source());
        ps.setString(7, memory.confidence());
        ps.setString(8, memory.createdAt());
        ps.setString(9, memory.updatedAt());
        ps.setString(10, memory.deletedAt());
        ps.setLong(11, memory.revision());
    }

    private static StoredMemory read(ResultSet rs) throws SQLException {
        return new StoredMemory(rs.getString("id"), rs.getString("profile_id"),
                rs.getString("category"), rs.getString("memory_key"), rs.getString("value"),
                rs.getString("source"), rs.getString("confidence"), rs.getString("created_at"),
                rs.getString("updated_at"), rs.getString("deleted_at"), rs.getLong("revision"));
    }

    private static void requireValid(StoredMemory memory) {
        if (memory == null) {
            throw new StorageException("Agent 记忆不能为空");
        }
        requireText(memory.id(), "id");
        requireText(memory.profileId(), "profile_id");
        requireText(memory.category(), "category");
        requireText(memory.memoryKey(), "memory_key");
        requireText(memory.value(), "value");
        requireText(memory.confidence(), "confidence");
        requireText(memory.createdAt(), "created_at");
        requireText(memory.updatedAt(), "updated_at");
        if (memory.revision() < 1) {
            throw new StorageException("Agent 记忆 revision 必须 >= 1");
        }
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new StorageException("Agent 记忆缺少 " + field);
        }
    }
}
