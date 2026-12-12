package storage;

import model.DietEntry;
import model.FavoriteFood;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 饮食记录与常吃食物存储（本地 SQLite）。
 *
 * <p>M1-10（NU-01）起 diet_entry 增加 basis / portion_grams / completeness / provenance 四列
 * （schema v7）：新列可空，旧行读回 null（不伪造 0 或空串），{@code addEntry}
 * 同时兼容只带 7/8 个参数的旧 {@link DietEntry} 构造器。</p>
 */
public final class DietStorage {

    /** diet_entry 的所有列，读写共用，避免两处列清单漂移。 */
    private static final String ENTRY_COLUMNS = "id, entry_date, meal, name, calories, protein, carbs, fat, "
            + "basis, portion_grams, completeness, provenance";

    public int addEntry(DietEntry entry) {
        if (entry == null || entry.date() == null) {
            throw new StorageException("饮食记录不能为空");
        }
        return Database.inTransaction(connection -> {
            // v8：持久稳定 uuid 与默认档案；模型暂不暴露 uuid，先保证库里每行都有身份。
            String sql = "INSERT INTO diet_entry(entry_date, meal, name, calories, protein, carbs, fat, "
                    + "basis, portion_grams, completeness, provenance, uuid, profile_id)"
                    + " VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)";
            try (PreparedStatement stmt = connection.prepareStatement(sql, java.sql.Statement.RETURN_GENERATED_KEYS)) {
                stmt.setString(1, entry.date().toString());
                stmt.setString(2, entry.meal() == null ? "" : entry.meal());
                stmt.setString(3, entry.name());
                stmt.setDouble(4, entry.calories());
                stmt.setDouble(5, entry.protein());
                stmt.setDouble(6, entry.carbs());
                stmt.setDouble(7, entry.fat());
                setNullableString(stmt, 8, entry.basis());
                setNullableDouble(stmt, 9, entry.portionGrams());
                setNullableString(stmt, 10, entry.completeness());
                setNullableString(stmt, 11, entry.provenance());
                stmt.setString(12, java.util.UUID.randomUUID().toString());
                stmt.setString(13, Database.DEFAULT_PROFILE_ID);
                stmt.executeUpdate();
                try (ResultSet keys = stmt.getGeneratedKeys()) {
                    return keys.next() ? keys.getInt(1) : 0;
                }
            }
        }, "保存饮食记录失败");
    }

    public boolean deleteEntry(long id) {
        return Database.inTransaction(connection -> {
            try (PreparedStatement stmt = connection.prepareStatement("DELETE FROM diet_entry WHERE id = ?")) {
                stmt.setLong(1, id);
                return stmt.executeUpdate() > 0;
            }
        }, "删除饮食记录失败");
    }

    public List<DietEntry> entriesOn(LocalDate date) {
        return entriesBetween(date, date);
    }

    public List<DietEntry> entriesBetween(LocalDate start, LocalDate end) {
        List<DietEntry> result = new ArrayList<>();
        try (Connection connection = Database.getConnection();
             PreparedStatement stmt = connection.prepareStatement(
                     "SELECT " + ENTRY_COLUMNS + " FROM diet_entry "
                             + "WHERE entry_date >= ? AND entry_date <= ? ORDER BY entry_date, id")) {
            stmt.setString(1, start.toString());
            stmt.setString(2, end.toString());
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    result.add(readEntry(rs));
                }
            }
        } catch (SQLException e) {
            throw new StorageException("读取饮食记录失败", e);
        }
        return result;
    }

    /**
     * 最近 {@code days} 天内出现过的食物，按名称去重后每个名称只保留最近一条，
     * 供「最近 / 常吃」chips 使用。
     *
     * <p>排序：按使用时间倒序（最新在前）；同一天按 id 倒序。名称比较去首尾空白并忽略大小写。</p>
     *
     * @param days  回看天数（含今天），例如 14；小于等于 0 时返回空列表
     * @param limit 最多返回条数；小于等于 0 时返回空列表
     * @return 去重后的最近记录，可能为空
     */
    public List<DietEntry> recentEntries(int days, int limit) {
        if (days <= 0 || limit <= 0) {
            return List.of();
        }
        LocalDate end = LocalDate.now();
        LocalDate start = end.minusDays(days - 1L);
        Map<String, DietEntry> byName = new LinkedHashMap<>();
        try (Connection connection = Database.getConnection();
             PreparedStatement stmt = connection.prepareStatement(
                     "SELECT " + ENTRY_COLUMNS + " FROM diet_entry "
                             + "WHERE entry_date >= ? AND entry_date <= ? "
                             + "ORDER BY entry_date DESC, id DESC")) {
            stmt.setString(1, start.toString());
            stmt.setString(2, end.toString());
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next() && byName.size() < limit) {
                    DietEntry entry = readEntry(rs);
                    String key = entry.name() == null ? "" : entry.name().trim().toLowerCase(Locale.ROOT);
                    if (key.isEmpty() || byName.containsKey(key)) {
                        continue;
                    }
                    byName.put(key, entry);
                }
            }
        } catch (SQLException e) {
            throw new StorageException("读取最近饮食记录失败", e);
        }
        return new ArrayList<>(byName.values());
    }

    public List<FavoriteFood> favorites() {
        List<FavoriteFood> result = new ArrayList<>();
        try (Connection connection = Database.getConnection();
             PreparedStatement stmt = connection.prepareStatement(
                     "SELECT id, name, calories, protein, carbs, fat FROM diet_favorite ORDER BY name")) {
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    result.add(new FavoriteFood(rs.getLong("id"), rs.getString("name"),
                            rs.getDouble("calories"), rs.getDouble("protein"),
                            rs.getDouble("carbs"), rs.getDouble("fat")));
                }
            }
        } catch (SQLException e) {
            throw new StorageException("读取常吃食物失败", e);
        }
        return result;
    }

    /** 按名称覆盖保存常吃食物（不存在则插入）。 */
    public void saveFavorite(FavoriteFood food) {
        if (food == null || food.name() == null || food.name().isBlank()) {
            throw new StorageException("常吃食物名称不能为空");
        }
        Database.inTransaction(connection -> {
            String sql = "INSERT INTO diet_favorite(name, calories, protein, carbs, fat) VALUES(?,?,?,?,?) "
                    + "ON CONFLICT(name) DO UPDATE SET calories = excluded.calories, "
                    + "protein = excluded.protein, carbs = excluded.carbs, fat = excluded.fat";
            try (PreparedStatement stmt = connection.prepareStatement(sql)) {
                stmt.setString(1, food.name().trim());
                stmt.setDouble(2, food.calories());
                stmt.setDouble(3, food.protein());
                stmt.setDouble(4, food.carbs());
                stmt.setDouble(5, food.fat());
                stmt.executeUpdate();
            }
            return null;
        }, "保存常吃食物失败");
    }

    public boolean deleteFavorite(long id) {
        return Database.inTransaction(connection -> {
            try (PreparedStatement stmt = connection.prepareStatement("DELETE FROM diet_favorite WHERE id = ?")) {
                stmt.setLong(1, id);
                return stmt.executeUpdate() > 0;
            }
        }, "删除常吃食物失败");
    }

    private DietEntry readEntry(ResultSet rs) throws SQLException {
        double portion = rs.getDouble("portion_grams");
        Double portionGrams = rs.wasNull() ? null : portion;
        return new DietEntry(rs.getLong("id"), LocalDate.parse(rs.getString("entry_date")),
                rs.getString("meal"), rs.getString("name"), rs.getDouble("calories"),
                rs.getDouble("protein"), rs.getDouble("carbs"), rs.getDouble("fat"),
                rs.getString("basis"), portionGrams, rs.getString("completeness"),
                rs.getString("provenance"));
    }

    private static void setNullableString(PreparedStatement stmt, int index, String value)
            throws SQLException {
        if (value == null) {
            stmt.setNull(index, Types.VARCHAR);
        } else {
            stmt.setString(index, value);
        }
    }

    private static void setNullableDouble(PreparedStatement stmt, int index, Double value)
            throws SQLException {
        if (value == null) {
            stmt.setNull(index, Types.REAL);
        } else {
            stmt.setDouble(index, value);
        }
    }

    /** 保留：供未来 SQL 参数为空的场景使用。 */
    private static void setNullableDate(PreparedStatement stmt, int index, LocalDate date) throws SQLException {
        if (date == null) {
            stmt.setNull(index, Types.VARCHAR);
        } else {
            stmt.setString(index, date.toString());
        }
    }
}
