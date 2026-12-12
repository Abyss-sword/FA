package storage;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * 回收站存储：删除的训练会话 / 身体数据 / 饮食记录以 Base64(Java 序列化) 暂存，
 * 可恢复或永久删除。
 */
public final class RecycleBinStorage {

    public static final String TYPE_TRAINING = "training_session";
    public static final String TYPE_BODY = "body_data";
    public static final String TYPE_DIET = "diet_entry";

    /** 回收站条目（payload 为 Base64 序列化数据，界面展示用 label/type）。 */
    public record RecycleItem(long id, String type, String label, String deletedAt, String payload) {
    }

    public void add(String type, String label, Serializable payload) {
        String encoded = encode(payload);
        Database.inTransaction(connection -> {
            try (PreparedStatement stmt = connection.prepareStatement(
                    "INSERT INTO deleted_item(item_type, label, payload) VALUES(?,?,?)")) {
                stmt.setString(1, type);
                stmt.setString(2, label);
                stmt.setString(3, encoded);
                stmt.executeUpdate();
            }
            return null;
        }, "写入回收站失败");
    }

    public List<RecycleItem> list() {
        List<RecycleItem> items = new ArrayList<>();
        try (Connection connection = Database.getConnection();
             PreparedStatement stmt = connection.prepareStatement(
                     "SELECT id, item_type, label, payload, deleted_at FROM deleted_item ORDER BY id DESC")) {
            try (ResultSet rs = stmt.executeQuery()) {
                while (rs.next()) {
                    items.add(new RecycleItem(rs.getLong("id"), rs.getString("item_type"),
                            rs.getString("label"), rs.getString("deleted_at"), rs.getString("payload")));
                }
            }
        } catch (SQLException e) {
            throw new StorageException("读取回收站失败", e);
        }
        return items;
    }

    public boolean delete(long id) {
        return Database.inTransaction(connection -> {
            try (PreparedStatement stmt = connection.prepareStatement("DELETE FROM deleted_item WHERE id = ?")) {
                stmt.setLong(1, id);
                return stmt.executeUpdate() > 0;
            }
        }, "删除回收站条目失败");
    }

    public void clear() {
        Database.inTransaction(connection -> {
            try (PreparedStatement stmt = connection.prepareStatement("DELETE FROM deleted_item")) {
                stmt.executeUpdate();
            }
            return null;
        }, "清空回收站失败");
    }

    /** 反序列化回收站条目；失败返回 null。 */
    public static <T> T decode(String payload, Class<T> type) {
        if (payload == null || payload.isBlank()) {
            return null;
        }
        try (ObjectInputStream in = new ObjectInputStream(
                new ByteArrayInputStream(Base64.getDecoder().decode(payload)))) {
            Object value = in.readObject();
            return type.isInstance(value) ? type.cast(value) : null;
        } catch (IOException | ClassNotFoundException | IllegalArgumentException e) {
            return null;
        }
    }

    private static String encode(Serializable payload) {
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream();
             ObjectOutputStream out = new ObjectOutputStream(bytes)) {
            out.writeObject(payload);
            return Base64.getEncoder().encodeToString(bytes.toByteArray());
        } catch (IOException e) {
            throw new StorageException("序列化回收站数据失败", e);
        }
    }
}
