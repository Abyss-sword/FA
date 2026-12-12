package storage;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.IntFunction;

/**
 * 计划版本（plan_version）持久化（M2 TR-01）。
 *
 * <p>版本是<strong>不可变</strong>的：每次发布只追加新行（version 自动 +1），
 * 已有版本永不 UPDATE。表结构由 v8 迁移（{@code V8DomainMigration}）创建：</p>
 * <pre>
 * plan_version(id TEXT PK, plan_id INTEGER, plan_uuid TEXT, version INTEGER NOT NULL,
 *              created_at TIMESTAMP, reason TEXT, parent_version_id TEXT,
 *              snapshot_json TEXT NOT NULL, published INTEGER NOT NULL DEFAULT 1,
 *              UNIQUE(plan_uuid, version))
 * </pre>
 *
 * <p>并发/重试防护：version 由事务内 {@code MAX(version)+1} 计算；万一 UNIQUE 约束冲突
 * （同一计划被并发发布），整笔事务回滚后重算版本号重试，最多 {@link #MAX_PUBLISH_ATTEMPTS} 次。
 * {@code snapshotFactory} 重载保证「快照 JSON 里的 version 字段」与「版本行号」始终一致。</p>
 */
public final class PlanVersionStorage {

    /** 单次 publish 的 UNIQUE 冲突重试次数上限。 */
    public static final int MAX_PUBLISH_ATTEMPTS = 5;

    /** 用户手动发布版本时的默认原因。 */
    public static final String REASON_MANUAL = "MANUAL";

    private static final String SELECT_COLUMNS = "id, plan_id, plan_uuid, version, created_at, "
            + "reason, parent_version_id, snapshot_json, published";

    /** 一条不可变计划版本。snapshotJson 结构见 {@code application.planning.PlanSnapshotCodec}。 */
    public record PlanVersion(String id, Integer planId, String planUuid, int version, String createdAt,
                              String reason, String parentVersionId, String snapshotJson,
                              boolean published) {
        public PlanVersion {
            if (id == null || id.isBlank()) {
                throw new IllegalArgumentException("版本 id 不能为空");
            }
            if (planUuid == null || planUuid.isBlank()) {
                throw new IllegalArgumentException("计划 uuid 不能为空");
            }
            if (version < 1) {
                throw new IllegalArgumentException("版本号必须 >= 1");
            }
            if (snapshotJson == null || snapshotJson.isBlank()) {
                throw new IllegalArgumentException("版本快照不能为空");
            }
        }
    }

    /**
     * 发布一个固定快照的新版本（任务约定签名）。
     *
     * <p>父版本传 null 时自动取当前最新版本；快照里的 version 字段由调用方自行保证与行号一致。
     * 需要严格一致时用 {@link #publish(Integer, String, IntFunction, String, String)}。</p>
     *
     * @param planId          training_plan.id，可为 null（外部写入/测试场景）
     * @param planUuid        计划稳定 uuid（必填）
     * @param snapshotJson    不可变快照 JSON（必填）
     * @param reason          发布原因（可空）
     * @param parentVersionId 父版本 id，null 表示自动取最新版本
     * @return 新发布的版本
     */
    public PlanVersion publish(Integer planId, String planUuid, String snapshotJson, String reason,
                               String parentVersionId) {
        if (snapshotJson == null || snapshotJson.isBlank()) {
            throw new StorageException("计划版本快照不能为空");
        }
        return publish(planId, planUuid, ignoredVersion -> snapshotJson, reason, parentVersionId);
    }

    /**
     * 发布新版本：在事务内计算下一个 version 并交给 {@code snapshotFactory} 生成快照。
     *
     * <p>工厂在事务内被调用，保证快照 JSON 里的 {@code version} 字段与 plan_version.version 一致。</p>
     */
    public PlanVersion publish(Integer planId, String planUuid, IntFunction<String> snapshotFactory,
                               String reason, String parentVersionId) {
        requirePlanUuid(planUuid);
        if (snapshotFactory == null) {
            throw new StorageException("计划版本快照生成器不能为空");
        }
        StorageException lastFailure = null;
        for (int attempt = 1; attempt <= MAX_PUBLISH_ATTEMPTS; attempt++) {
            try {
                return Database.inTransaction(connection -> insertNextVersion(connection, planId, planUuid,
                        snapshotFactory, reason, parentVersionId), "发布计划版本失败");
            } catch (StorageException e) {
                if (isVersionUniqueConflict(e) && attempt < MAX_PUBLISH_ATTEMPTS) {
                    lastFailure = e;
                    continue;
                }
                throw e;
            }
        }
        throw lastFailure != null ? lastFailure : new StorageException("发布计划版本失败");
    }

    /** 列出某计划的全部版本（按 version 升序，v1 在最前）。 */
    public List<PlanVersion> listVersions(String planUuid) {
        if (planUuid == null || planUuid.isBlank()) {
            return new ArrayList<>();
        }
        try (Connection connection = Database.getConnection()) {
            return listVersions(connection, planUuid);
        } catch (SQLException e) {
            throw new StorageException("读取计划版本列表失败", e);
        }
    }

    /** 列出某计划的全部版本（事务内版本，按 version 升序）。 */
    public List<PlanVersion> listVersions(Connection connection, String planUuid) throws SQLException {
        if (connection == null || planUuid == null || planUuid.isBlank()) {
            return new ArrayList<>();
        }
        List<PlanVersion> versions = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT " + SELECT_COLUMNS + " FROM plan_version WHERE plan_uuid = ? ORDER BY version")) {
            statement.setString(1, planUuid);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    versions.add(readVersion(rs));
                }
            }
        }
        return versions;
    }

    /** 按 id 读取版本；不存在返回 empty。 */
    public Optional<PlanVersion> getVersion(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        try (Connection connection = Database.getConnection()) {
            return getVersion(connection, id);
        } catch (SQLException e) {
            throw new StorageException("读取计划版本失败", e);
        }
    }

    /** 按 id 读取版本（事务内版本）。 */
    public Optional<PlanVersion> getVersion(Connection connection, String id) throws SQLException {
        if (connection == null || id == null || id.isBlank()) {
            return Optional.empty();
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT " + SELECT_COLUMNS + " FROM plan_version WHERE id = ?")) {
            statement.setString(1, id);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? Optional.of(readVersion(rs)) : Optional.empty();
            }
        }
    }

    /** 最新（version 最大）版本；没有版本返回 empty。 */
    public Optional<PlanVersion> latest(String planUuid) {
        if (planUuid == null || planUuid.isBlank()) {
            return Optional.empty();
        }
        try (Connection connection = Database.getConnection()) {
            return latest(connection, planUuid);
        } catch (SQLException e) {
            throw new StorageException("读取最新计划版本失败", e);
        }
    }

    /** 最新版本（事务内版本）。 */
    public Optional<PlanVersion> latest(Connection connection, String planUuid) throws SQLException {
        if (connection == null || planUuid == null || planUuid.isBlank()) {
            return Optional.empty();
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT " + SELECT_COLUMNS + " FROM plan_version WHERE plan_uuid = ? "
                        + "ORDER BY version DESC LIMIT 1")) {
            statement.setString(1, planUuid);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? Optional.of(readVersion(rs)) : Optional.empty();
            }
        }
    }

    /** 只取版本快照 JSON；版本不存在返回 empty。 */
    public Optional<String> getVersionSnapshot(String id) {
        return getVersion(id).map(PlanVersion::snapshotJson);
    }

    /** 下一个版本号（只读；真正发布时以事务内计算为准）。 */
    public int nextVersion(String planUuid) {
        requirePlanUuid(planUuid);
        try (Connection connection = Database.getConnection()) {
            return nextVersion(connection, planUuid);
        } catch (SQLException e) {
            throw new StorageException("计算计划版本号失败", e);
        }
    }

    /** 某计划已有版本数（测试/诊断用）。 */
    public int countVersions(String planUuid) {
        if (planUuid == null || planUuid.isBlank()) {
            return 0;
        }
        try (Connection connection = Database.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT COUNT(*) FROM plan_version WHERE plan_uuid = ?")) {
            statement.setString(1, planUuid);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        } catch (SQLException e) {
            throw new StorageException("统计计划版本失败", e);
        }
    }

    /** 按计划 uuid 查 training_plan.id；不存在返回 null。 */
    public Integer findPlanId(String planUuid) {
        try (Connection connection = Database.getConnection()) {
            return findPlanId(connection, planUuid);
        } catch (SQLException e) {
            throw new StorageException("读取计划 ID 失败", e);
        }
    }

    /** 按计划 uuid 查 training_plan.id（事务内版本）；不存在返回 null。 */
    public Integer findPlanId(Connection connection, String planUuid) throws SQLException {
        if (connection == null || planUuid == null || planUuid.isBlank()) {
            return null;
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT id FROM training_plan WHERE uuid = ?")) {
            statement.setString(1, planUuid);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? rs.getInt(1) : null;
            }
        }
    }

    /** 按计划 uuid 查计划名称；不存在返回 null（日程以 plan_name 关联计划）。 */
    public String findPlanName(String planUuid) {
        try (Connection connection = Database.getConnection()) {
            return findPlanName(connection, planUuid);
        } catch (SQLException e) {
            throw new StorageException("读取计划名称失败", e);
        }
    }

    /** 按计划 uuid 查计划名称（事务内版本）；不存在返回 null。 */
    public String findPlanName(Connection connection, String planUuid) throws SQLException {
        if (connection == null || planUuid == null || planUuid.isBlank()) {
            return null;
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT name FROM training_plan WHERE uuid = ?")) {
            statement.setString(1, planUuid);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private PlanVersion insertNextVersion(Connection connection, Integer planId, String planUuid,
                                          IntFunction<String> snapshotFactory, String reason,
                                          String parentVersionId) throws SQLException {
        int version = nextVersion(connection, planUuid);
        String snapshotJson = snapshotFactory.apply(version);
        if (snapshotJson == null || snapshotJson.isBlank()) {
            throw new StorageException("计划版本快照生成器返回空快照");
        }
        String resolvedParent = parentVersionId;
        if (resolvedParent == null || resolvedParent.isBlank()) {
            resolvedParent = latest(connection, planUuid).map(PlanVersion::id).orElse(null);
        }
        String id = UUID.randomUUID().toString();
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO plan_version (id, plan_id, plan_uuid, version, created_at, reason, "
                        + "parent_version_id, snapshot_json, published) "
                        + "VALUES (?, ?, ?, ?, CURRENT_TIMESTAMP, ?, ?, ?, 1)")) {
            insert.setString(1, id);
            if (planId == null) {
                insert.setNull(2, java.sql.Types.INTEGER);
            } else {
                insert.setInt(2, planId);
            }
            insert.setString(3, planUuid);
            insert.setInt(4, version);
            insert.setString(5, reason);
            insert.setString(6, resolvedParent);
            insert.setString(7, snapshotJson);
            insert.executeUpdate();
        }
        return getVersion(connection, id).orElseThrow(
                () -> new StorageException("发布计划版本后未能读回：" + id));
    }

    private static int nextVersion(Connection connection, String planUuid) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT COALESCE(MAX(version), 0) FROM plan_version WHERE plan_uuid = ?")) {
            statement.setString(1, planUuid);
            try (ResultSet rs = statement.executeQuery()) {
                return (rs.next() ? rs.getInt(1) : 0) + 1;
            }
        }
    }

    private static PlanVersion readVersion(ResultSet rs) throws SQLException {
        int planId = rs.getInt("plan_id");
        Integer nullablePlanId = rs.wasNull() ? null : planId;
        return new PlanVersion(rs.getString("id"), nullablePlanId, rs.getString("plan_uuid"),
                rs.getInt("version"), rs.getString("created_at"), rs.getString("reason"),
                rs.getString("parent_version_id"), rs.getString("snapshot_json"),
                rs.getInt("published") != 0);
    }

    private static boolean isVersionUniqueConflict(StorageException failure) {
        Throwable cause = failure;
        while (cause != null) {
            String message = cause.getMessage();
            if (message != null) {
                String lower = message.toLowerCase(java.util.Locale.ROOT);
                if (lower.contains("unique constraint failed") && lower.contains("plan_version")) {
                    return true;
                }
            }
            cause = cause.getCause();
        }
        return false;
    }

    private static void requirePlanUuid(String planUuid) {
        if (planUuid == null || planUuid.isBlank()) {
            throw new StorageException("计划 uuid 不能为空");
        }
    }
}
