package storage;

import model.BodyMeasurement;
import util.AppLog;

import java.sql.*;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * 身体数据数据库存储类
 * 管理身体数据的自动保存、加载和删除
 */
public class BodyDataStorage {
    private static final int DEFAULT_USER_ID = 1; // 默认用户ID，因为目前没有用户管理系统
    
    // 静态初始化块：加载 SQLite JDBC 驱动
    static {
        try {
            Class.forName("org.sqlite.JDBC");
        } catch (ClassNotFoundException e) {
            AppLog.warn("错误：无法加载 SQLite JDBC 驱动！");
            AppLog.error(e.getMessage(), e);
        }
    }
    
    /**
     * 获取数据库连接
     */
    private Connection getConnection() throws SQLException {
        return Database.getConnection();
    }
    
    /**
     * 保存身体数据到数据库
     * 
     * @param measurement 身体数据记录
     * @return 保存的记录ID，如果失败返回-1
     */
    public int saveBodyData(BodyMeasurement measurement) {
        if (measurement == null || !measurement.hasAnyData()) {
            return -1;
        }
        return Database.inTransaction(conn -> {
            int existingId = findBodyDataId(conn, measurement.getDate());
            return existingId != -1
                    ? updateBodyData(conn, existingId, measurement)
                    : insertBodyData(conn, measurement);
        }, "保存身体数据失败");
    }

    private int insertBodyData(Connection conn, BodyMeasurement measurement) throws SQLException {
        // v8：持久稳定 uuid 与默认档案（模型暂不暴露 uuid，但保证每行都有身份）。
        String insertSQL = """
            INSERT INTO body_data (user_id, date, height, weight, body_fat,
                bicep, forearm, chest, waist, hip, thigh, calf, neck, uuid, profile_id)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;
        try (PreparedStatement pstmt = conn.prepareStatement(insertSQL, Statement.RETURN_GENERATED_KEYS)) {
            pstmt.setInt(1, DEFAULT_USER_ID);
            pstmt.setDate(2, Date.valueOf(measurement.getDate()));
            setMeasurementFields(pstmt, measurement, 3);
            pstmt.setString(14, java.util.UUID.randomUUID().toString());
            pstmt.setString(15, Database.DEFAULT_PROFILE_ID);
            pstmt.executeUpdate();
            try (ResultSet generatedKeys = pstmt.getGeneratedKeys()) {
                if (generatedKeys.next()) {
                    return generatedKeys.getInt(1);
                }
            }
        }
        throw new SQLException("插入身体数据后未获得ID");
    }

    private void setMeasurementFields(PreparedStatement pstmt, BodyMeasurement measurement, int startIndex)
            throws SQLException {
        pstmt.setObject(startIndex, measurement.getHeight());
        pstmt.setObject(startIndex + 1, measurement.getWeight());
        pstmt.setObject(startIndex + 2, measurement.getBodyFatPercentage());
        pstmt.setObject(startIndex + 3, measurement.getArmCircumference());
        pstmt.setObject(startIndex + 4, measurement.getForearmCircumference());
        pstmt.setObject(startIndex + 5, measurement.getChestCircumference());
        pstmt.setObject(startIndex + 6, measurement.getWaistCircumference());
        pstmt.setObject(startIndex + 7, measurement.getHipCircumference());
        pstmt.setObject(startIndex + 8, measurement.getThighCircumference());
        pstmt.setObject(startIndex + 9, measurement.getCalfCircumference());
        pstmt.setObject(startIndex + 10, measurement.getNeckCircumference());
    }

    /**
     * 更新身体数据
     */
    private int updateBodyData(Connection conn, int dataId, BodyMeasurement measurement) throws SQLException {
        String updateSQL = """
            UPDATE body_data
            SET height = ?, weight = ?, body_fat = ?,
                bicep = ?, forearm = ?, chest = ?, waist = ?,
                hip = ?, thigh = ?, calf = ?, neck = ?
            WHERE id = ?
            """;
        try (PreparedStatement pstmt = conn.prepareStatement(updateSQL)) {
            setMeasurementFields(pstmt, measurement, 1);
            pstmt.setInt(12, dataId);
            pstmt.executeUpdate();
            return dataId;
        }
    }

    /**
     * 获取身体数据ID
     */
    private int findBodyDataId(Connection conn, LocalDate date) throws SQLException {
        String selectSQL = "SELECT id FROM body_data WHERE user_id = ? AND date = ?";
        try (PreparedStatement pstmt = conn.prepareStatement(selectSQL)) {
            pstmt.setInt(1, DEFAULT_USER_ID);
            pstmt.setDate(2, Date.valueOf(date));
            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    return rs.getInt("id");
                }
            }
        }
        return -1;
    }

    /**
     * 从数据库加载所有身体数据记录
     * 
     * @return 身体数据记录列表，按日期排序
     */
    public List<BodyMeasurement> loadAllBodyData() {
        List<BodyMeasurement> measurements = new ArrayList<>();
        
        String selectSQL = "SELECT date, height, weight, body_fat, bicep, forearm, chest, waist, hip, thigh, calf, neck " +
                          "FROM body_data WHERE user_id = ? ORDER BY date DESC";
        
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(selectSQL)) {
            
            pstmt.setInt(1, DEFAULT_USER_ID);
            
            try (ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    Date date = rs.getDate("date");
                    if (date != null) {
                        BodyMeasurement measurement = new BodyMeasurement(date.toLocalDate());
                        
                        measurement.setHeight(getDoubleOrNull(rs, "height"));
                        measurement.setWeight(getDoubleOrNull(rs, "weight"));
                        measurement.setBodyFatPercentage(getDoubleOrNull(rs, "body_fat"));
                        measurement.setArmCircumference(getDoubleOrNull(rs, "bicep"));
                        measurement.setForearmCircumference(getDoubleOrNull(rs, "forearm"));
                        measurement.setChestCircumference(getDoubleOrNull(rs, "chest"));
                        measurement.setWaistCircumference(getDoubleOrNull(rs, "waist"));
                        measurement.setHipCircumference(getDoubleOrNull(rs, "hip"));
                        measurement.setThighCircumference(getDoubleOrNull(rs, "thigh"));
                        measurement.setCalfCircumference(getDoubleOrNull(rs, "calf"));
                        measurement.setNeckCircumference(getDoubleOrNull(rs, "neck"));
                        
                        measurements.add(measurement);
                    }
                }
            }
        } catch (SQLException e) {
            AppLog.warn("加载身体数据失败: " + e.getMessage());
            AppLog.error(e.getMessage(), e);
        }
        
        return measurements;
    }
    
    /**
     * 根据日期获取身体数据
     */
    public BodyMeasurement getBodyDataByDate(LocalDate date) {
        if (date == null) {
            return null;
        }
        
        String selectSQL = "SELECT date, height, weight, body_fat, bicep, forearm, chest, waist, hip, thigh, calf, neck " +
                          "FROM body_data WHERE user_id = ? AND date = ?";
        
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(selectSQL)) {
            
            pstmt.setInt(1, DEFAULT_USER_ID);
            pstmt.setDate(2, Date.valueOf(date));
            
            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    BodyMeasurement measurement = new BodyMeasurement(date);
                    
                    measurement.setHeight(getDoubleOrNull(rs, "height"));
                    measurement.setWeight(getDoubleOrNull(rs, "weight"));
                    measurement.setBodyFatPercentage(getDoubleOrNull(rs, "body_fat"));
                    measurement.setArmCircumference(getDoubleOrNull(rs, "bicep"));
                    measurement.setForearmCircumference(getDoubleOrNull(rs, "forearm"));
                    measurement.setChestCircumference(getDoubleOrNull(rs, "chest"));
                    measurement.setWaistCircumference(getDoubleOrNull(rs, "waist"));
                    measurement.setHipCircumference(getDoubleOrNull(rs, "hip"));
                    measurement.setThighCircumference(getDoubleOrNull(rs, "thigh"));
                    measurement.setCalfCircumference(getDoubleOrNull(rs, "calf"));
                    measurement.setNeckCircumference(getDoubleOrNull(rs, "neck"));
                    
                    return measurement;
                }
            }
        } catch (SQLException e) {
            AppLog.warn("获取身体数据失败: " + e.getMessage());
            AppLog.error(e.getMessage(), e);
        }
        
        return null;
    }
    
    /**
     * 获取最新的身体数据记录
     */
    public BodyMeasurement getLatestBodyData() {
        String selectSQL = "SELECT date, height, weight, body_fat, bicep, forearm, chest, waist, hip, thigh, calf, neck " +
                          "FROM body_data WHERE user_id = ? ORDER BY date DESC LIMIT 1";
        
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(selectSQL)) {
            
            pstmt.setInt(1, DEFAULT_USER_ID);
            
            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    Date date = rs.getDate("date");
                    if (date != null) {
                        BodyMeasurement measurement = new BodyMeasurement(date.toLocalDate());
                        
                        measurement.setHeight(getDoubleOrNull(rs, "height"));
                        measurement.setWeight(getDoubleOrNull(rs, "weight"));
                        measurement.setBodyFatPercentage(getDoubleOrNull(rs, "body_fat"));
                        measurement.setArmCircumference(getDoubleOrNull(rs, "bicep"));
                        measurement.setForearmCircumference(getDoubleOrNull(rs, "forearm"));
                        measurement.setChestCircumference(getDoubleOrNull(rs, "chest"));
                        measurement.setWaistCircumference(getDoubleOrNull(rs, "waist"));
                        measurement.setHipCircumference(getDoubleOrNull(rs, "hip"));
                        measurement.setThighCircumference(getDoubleOrNull(rs, "thigh"));
                        measurement.setCalfCircumference(getDoubleOrNull(rs, "calf"));
                        measurement.setNeckCircumference(getDoubleOrNull(rs, "neck"));
                        
                        return measurement;
                    }
                }
            }
        } catch (SQLException e) {
            AppLog.warn("获取最新身体数据失败: " + e.getMessage());
            AppLog.error(e.getMessage(), e);
        }
        
        return null;
    }
    
    /**
     * 删除身体数据记录
     * 
     * @param date 要删除的记录日期
     * @return 如果删除成功返回true
     */
    public boolean deleteBodyData(LocalDate date) {
        if (date == null) {
            return false;
        }
        
        String deleteSQL = "DELETE FROM body_data WHERE user_id = ? AND date = ?";
        
        try (Connection conn = getConnection();
             PreparedStatement pstmt = conn.prepareStatement(deleteSQL)) {
            
            pstmt.setInt(1, DEFAULT_USER_ID);
            pstmt.setDate(2, Date.valueOf(date));
            
            int affectedRows = pstmt.executeUpdate();
            return affectedRows > 0;
        } catch (SQLException e) {
            AppLog.error("删除身体数据失败", e);
            throw new StorageException("删除身体数据失败", e);
        }
    }
    
    /**
     * 辅助方法：从 ResultSet 获取 Double 值，如果为 null 则返回 null
     */
    private Double getDoubleOrNull(ResultSet rs, String columnName) throws SQLException {
        double value = rs.getDouble(columnName);
        if (rs.wasNull()) {
            return null;
        }
        return value;
    }
}

