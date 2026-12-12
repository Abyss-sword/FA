package storage;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import model.ProgressPhoto;

/**
 * 进度照片索引表 {@code progress_photo} 的持久化（M3 PH-01）。
 *
 * <p>职责边界：<b>只读写数据库索引，不碰任何加密/文件逻辑</b>。加密文件由
 * {@code service.PhotoVault} 管理，编排（复制→加密→缩略图→事务→删除清理）由
 * {@code service.PhotoTimelineService} 负责，本类只保存/读取加密文件路径与元数据。</p>
 *
 * <p>约定：</p>
 * <ul>
 *   <li>uuid 全局唯一：重复插入抛 {@link StorageException}，不静默覆盖；</li>
 *   <li>{@link #findByUuid(String)} 连软删除行一起返回（调用方据此区分“已删除”和“不存在”）；</li>
 *   <li>{@link #list(LocalDate, LocalDate, ProgressPhoto.View)} 默认只返回未删除行，按日期倒序；</li>
 *   <li>未知列值保持 null（不伪造宽度/高度/摘要），解析失败抛明确异常而不是返回空列表。</li>
 * </ul>
 */
public final class ProgressPhotoStorage {

    private static final String COLUMNS = "id, uuid, photo_date, \"view\", condition_json,"
            + " encrypted_path, thumb_path, width, height, sha256, note, created_at, deleted_at";

    private static final String INSERT_SQL = "INSERT INTO progress_photo"
            + " (uuid, photo_date, \"view\", condition_json, encrypted_path, thumb_path,"
            + " width, height, sha256, note, created_at, deleted_at)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";

    /** 插入一行照片索引；返回带自增主键的完整记录。 */
    public ProgressPhoto insert(ProgressPhoto photo) {
        if (photo == null) {
            throw new StorageException("照片记录不能为空");
        }
        try {
            return Database.inTransaction(connection -> {
                try (PreparedStatement statement = connection.prepareStatement(INSERT_SQL,
                        Statement.RETURN_GENERATED_KEYS)) {
                    bindInsert(statement, photo);
                    statement.executeUpdate();
                    long id;
                    try (ResultSet keys = statement.getGeneratedKeys()) {
                        if (!keys.next()) {
                            throw new SQLException("插入进度照片后未返回自增主键");
                        }
                        id = keys.getLong(1);
                    }
                    return photo.withId(id);
                }
            }, "写入进度照片失败");
        } catch (StorageException e) {
            if (isDuplicateUuid(e)) {
                throw new StorageException("照片 uuid 已存在，拒绝重复登记", e);
            }
            throw e;
        }
    }

    /** 按 uuid 查找（包含软删除行）；不存在返回空。 */
    public Optional<ProgressPhoto> findByUuid(String uuid) {
        if (uuid == null || uuid.isBlank()) {
            return Optional.empty();
        }
        String sql = "SELECT " + COLUMNS + " FROM progress_photo WHERE uuid = ?";
        try (Connection connection = Database.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, uuid.trim());
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? Optional.of(mapRow(rs)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new StorageException("读取进度照片失败", e);
        }
    }

    /** 时间轴查询：日期区间两端可空（不限），视角可空（不限），只返回未删除行，按日期倒序。 */
    public List<ProgressPhoto> list(LocalDate from, LocalDate to, ProgressPhoto.View view) {
        StringBuilder sql = new StringBuilder("SELECT " + COLUMNS + " FROM progress_photo"
                + " WHERE deleted_at IS NULL");
        List<String> parameters = new ArrayList<>();
        if (from != null) {
            sql.append(" AND photo_date >= ?");
            parameters.add(from.toString());
        }
        if (to != null) {
            sql.append(" AND photo_date <= ?");
            parameters.add(to.toString());
        }
        if (view != null) {
            sql.append(" AND \"view\" = ?");
            parameters.add(view.name());
        }
        sql.append(" ORDER BY photo_date DESC, created_at DESC, id DESC");
        List<ProgressPhoto> photos = new ArrayList<>();
        try (Connection connection = Database.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql.toString())) {
            for (int i = 0; i < parameters.size(); i++) {
                statement.setString(i + 1, parameters.get(i));
            }
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    photos.add(mapRow(rs));
                }
            }
        } catch (SQLException e) {
            throw new StorageException("读取进度照片列表失败", e);
        }
        return photos;
    }

    /** 全部未删除照片（时间轴默认视图）。 */
    public List<ProgressPhoto> listAll() {
        return list(null, null, null);
    }

    /**
     * 软删除：只写 {@code deleted_at}，文件与行保留，供后续清理/回收流程处理。
     *
     * @return 实际更新行数（已删除/不存在返回 0）
     */
    public int softDelete(String uuid, Instant deletedAt) {
        if (uuid == null || uuid.isBlank() || deletedAt == null) {
            throw new StorageException("软删除照片需要 uuid 与删除时间");
        }
        return Database.inTransaction(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "UPDATE progress_photo SET deleted_at = ?"
                            + " WHERE uuid = ? AND deleted_at IS NULL")) {
                statement.setString(1, deletedAt.toString());
                statement.setString(2, uuid.trim());
                return statement.executeUpdate();
            }
        }, "标记照片删除失败");
    }

    /**
     * 物理移除索引行（在加密文件与缩略图都已删除之后调用）；不负责删文件。
     *
     * @return 实际删除行数
     */
    public int markPurged(String uuid) {
        if (uuid == null || uuid.isBlank()) {
            throw new StorageException("清理照片需要 uuid");
        }
        return Database.inTransaction(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "DELETE FROM progress_photo WHERE uuid = ?")) {
                statement.setString(1, uuid.trim());
                return statement.executeUpdate();
            }
        }, "清理照片索引失败");
    }

    /** 删除早于指定时刻的软删除行；返回行数（供过期清理流程使用）。 */
    public int purgeSoftDeletedBefore(Instant cutoff) {
        if (cutoff == null) {
            throw new StorageException("清理软删除照片需要截止时间");
        }
        return Database.inTransaction(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "DELETE FROM progress_photo WHERE deleted_at IS NOT NULL AND deleted_at < ?")) {
                statement.setString(1, cutoff.toString());
                return statement.executeUpdate();
            }
        }, "清理过期照片索引失败");
    }

    private static void bindInsert(PreparedStatement statement, ProgressPhoto photo)
            throws SQLException {
        statement.setString(1, photo.uuid());
        statement.setString(2, photo.date().toString());
        statement.setString(3, photo.view().name());
        statement.setString(4, ProgressPhoto.conditionJson(photo.condition()));
        statement.setString(5, photo.encryptedPath());
        statement.setString(6, photo.thumbPath());
        setNullableInteger(statement, 7, photo.width());
        setNullableInteger(statement, 8, photo.height());
        statement.setString(9, photo.sha256());
        statement.setString(10, photo.note());
        statement.setString(11, photo.createdAt().toString());
        statement.setString(12, photo.deletedAt() == null ? null : photo.deletedAt().toString());
    }

    private static void setNullableInteger(PreparedStatement statement, int index, Integer value)
            throws SQLException {
        if (value == null) {
            statement.setNull(index, Types.INTEGER);
        } else {
            statement.setInt(index, value);
        }
    }

    private static ProgressPhoto mapRow(ResultSet rs) throws SQLException {
        try {
            Integer width = nullableInteger(rs, "width");
            Integer height = nullableInteger(rs, "height");
            String conditionJson = rs.getString("condition_json");
            String thumbPath = rs.getString("thumb_path");
            String sha256 = rs.getString("sha256");
            String note = rs.getString("note");
            String deletedAtText = rs.getString("deleted_at");
            return new ProgressPhoto(
                    rs.getLong("id"),
                    rs.getString("uuid"),
                    LocalDate.parse(rs.getString("photo_date")),
                    ProgressPhoto.View.fromDb(rs.getString("view")),
                    conditionJson == null ? null : ProgressPhoto.Condition.fromJson(conditionJson),
                    rs.getString("encrypted_path"),
                    thumbPath,
                    width,
                    height,
                    sha256,
                    note,
                    Instant.parse(rs.getString("created_at")),
                    deletedAtText == null ? null : Instant.parse(deletedAtText));
        } catch (IllegalArgumentException | java.time.format.DateTimeParseException e) {
            throw new StorageException("照片索引数据损坏，无法解析该行", e);
        }
    }

    private static Integer nullableInteger(ResultSet rs, String column) throws SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }

    private static boolean isDuplicateUuid(Throwable error) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (current instanceof SQLException sql && sql.getMessage() != null
                    && sql.getMessage().contains("UNIQUE constraint failed: progress_photo.uuid")) {
                return true;
            }
        }
        return false;
    }
}
