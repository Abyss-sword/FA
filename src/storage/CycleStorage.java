package storage;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 训练周期（cycle）持久化（M2 TR-01）。
 *
 * <p>表结构由 v8 迁移创建：{@code cycle(id TEXT PK, plan_uuid, plan_version_id, name, weeks,
 * start_date, focus, status, created_at)}。周期只记录「哪份计划、哪个版本、几周、从哪天开始、
 * 什么状态」；具体的每日日程在 planned_workout（plan_name + workout_date 唯一）。</p>
 *
 * <p>状态只做非空校验，已知取值见 {@link #STATUS_PLANNED} 等常量，便于未来同步/UI 扩展。</p>
 */
public final class CycleStorage {

    /** 周期已排期、尚未开始。 */
    public static final String STATUS_PLANNED = "PLANNED";
    /** 周期进行中。 */
    public static final String STATUS_ACTIVE = "ACTIVE";
    /** 周期已完成。 */
    public static final String STATUS_COMPLETED = "COMPLETED";
    /** 周期被放弃（不再排新日程，历史保留）。 */
    public static final String STATUS_ABANDONED = "ABANDONED";

    private static final String SELECT_COLUMNS = "id, plan_uuid, plan_version_id, name, weeks, "
            + "start_date, focus, status, created_at";

    /** 一条周期记录。planVersionId 指向创建周期时使用的不可变计划版本。 */
    public record Cycle(String id, String planUuid, String planVersionId, String name, int weeks,
                        LocalDate startDate, String focus, String status, String createdAt) {
        public Cycle {
            if (planUuid == null || planUuid.isBlank()) {
                throw new IllegalArgumentException("周期必须关联计划 uuid");
            }
            if (weeks < 1) {
                throw new IllegalArgumentException("周期周数必须 >= 1");
            }
            if (startDate == null) {
                throw new IllegalArgumentException("周期开始日期不能为空");
            }
            status = status == null || status.isBlank() ? STATUS_PLANNED : status.trim();
        }

        /** 第 weekIndex 周（1 起）的周一日期；weekIndex 越界返回 null。 */
        public LocalDate weekStart(int weekIndex) {
            if (weekIndex < 1 || weekIndex > weeks) {
                return null;
            }
            return startDate.plusDays((long) (weekIndex - 1) * 7);
        }

        /** 第 weekIndex 周（1 起）的结束日期（含）；weekIndex 越界返回 null。 */
        public LocalDate weekEnd(int weekIndex) {
            LocalDate weekStart = weekStart(weekIndex);
            return weekStart == null ? null : weekStart.plusDays(6);
        }
    }

    /** 新建周期并返回周期 id（单行事务）。id 为空时自动生成。 */
    public String create(Cycle cycle) {
        if (cycle == null) {
            throw new StorageException("周期不能为空");
        }
        return Database.inTransaction(connection -> insert(connection, cycle), "保存训练周期失败");
    }

    /** 在已有事务里插入周期并返回周期 id（供 CycleService 把周期 + 日程放进同一事务）。 */
    public String insert(Connection connection, Cycle cycle) throws SQLException {
        if (connection == null || cycle == null) {
            throw new SQLException("连接与周期不能为空");
        }
        String id = cycle.id() == null || cycle.id().isBlank()
                ? UUID.randomUUID().toString() : cycle.id().trim();
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT INTO cycle (id, plan_uuid, plan_version_id, name, weeks, start_date, focus, "
                        + "status, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP)")) {
            insert.setString(1, id);
            insert.setString(2, cycle.planUuid());
            if (cycle.planVersionId() == null || cycle.planVersionId().isBlank()) {
                insert.setNull(3, Types.VARCHAR);
            } else {
                insert.setString(3, cycle.planVersionId());
            }
            insert.setString(4, cycle.name());
            insert.setInt(5, cycle.weeks());
            insert.setDate(6, java.sql.Date.valueOf(cycle.startDate()));
            insert.setString(7, cycle.focus());
            insert.setString(8, cycle.status());
            insert.executeUpdate();
        }
        return id;
    }

    /** 列出周期：planUuid 为 null/空时返回全部；按插入顺序（rowid）升序。 */
    public List<Cycle> list(String planUuid) {
        try (Connection connection = Database.getConnection()) {
            return list(connection, planUuid);
        } catch (SQLException e) {
            throw new StorageException("读取训练周期失败", e);
        }
    }

    /** 列出周期（事务内版本）。 */
    public List<Cycle> list(Connection connection, String planUuid) throws SQLException {
        if (connection == null) {
            return new ArrayList<>();
        }
        List<Cycle> cycles = new ArrayList<>();
        String sql = "SELECT " + SELECT_COLUMNS + " FROM cycle"
                + " WHERE (? IS NULL OR plan_uuid = ?) ORDER BY rowid";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            boolean filtered = planUuid != null && !planUuid.isBlank();
            if (filtered) {
                statement.setString(1, planUuid);
                statement.setString(2, planUuid);
            } else {
                statement.setNull(1, Types.VARCHAR);
                statement.setNull(2, Types.VARCHAR);
            }
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    cycles.add(readCycle(rs));
                }
            }
        }
        return cycles;
    }

    /** 按 id 读取周期；不存在返回 empty。 */
    public Optional<Cycle> get(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        try (Connection connection = Database.getConnection()) {
            return get(connection, id);
        } catch (SQLException e) {
            throw new StorageException("读取训练周期失败", e);
        }
    }

    /** 按 id 读取周期（事务内版本）。 */
    public Optional<Cycle> get(Connection connection, String id) throws SQLException {
        if (connection == null || id == null || id.isBlank()) {
            return Optional.empty();
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT " + SELECT_COLUMNS + " FROM cycle WHERE id = ?")) {
            statement.setString(1, id);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? Optional.of(readCycle(rs)) : Optional.empty();
            }
        }
    }

    /** 最近创建的周期（按 rowid 倒序）；没有返回 empty。 */
    public Optional<Cycle> latest(String planUuid) {
        String sql = "SELECT " + SELECT_COLUMNS + " FROM cycle"
                + " WHERE (? IS NULL OR plan_uuid = ?) ORDER BY rowid DESC LIMIT 1";
        try (Connection connection = Database.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            boolean filtered = planUuid != null && !planUuid.isBlank();
            if (filtered) {
                statement.setString(1, planUuid);
                statement.setString(2, planUuid);
            } else {
                statement.setNull(1, Types.VARCHAR);
                statement.setNull(2, Types.VARCHAR);
            }
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? Optional.of(readCycle(rs)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new StorageException("读取最新训练周期失败", e);
        }
    }

    /** 更新周期状态；周期不存在返回 false。 */
    public boolean updateStatus(String cycleId, String status) {
        if (cycleId == null || cycleId.isBlank()) {
            return false;
        }
        if (status == null || status.isBlank()) {
            throw new StorageException("周期状态不能为空");
        }
        return Database.inTransaction(connection -> updateStatus(connection, cycleId, status),
                "更新训练周期状态失败");
    }

    /** 更新周期状态（事务内版本）；周期不存在返回 false。 */
    public boolean updateStatus(Connection connection, String cycleId, String status) throws SQLException {
        if (connection == null || cycleId == null || cycleId.isBlank()) {
            return false;
        }
        if (status == null || status.isBlank()) {
            throw new SQLException("周期状态不能为空");
        }
        try (PreparedStatement update = connection.prepareStatement(
                "UPDATE cycle SET status = ? WHERE id = ?")) {
            update.setString(1, status.trim());
            update.setString(2, cycleId);
            return update.executeUpdate() > 0;
        }
    }

    private static Cycle readCycle(ResultSet rs) throws SQLException {
        java.sql.Date startDate = rs.getDate("start_date");
        return new Cycle(rs.getString("id"), rs.getString("plan_uuid"), rs.getString("plan_version_id"),
                rs.getString("name"), rs.getInt("weeks"),
                startDate == null ? null : startDate.toLocalDate(), rs.getString("focus"),
                rs.getString("status"), rs.getString("created_at"));
    }
}
