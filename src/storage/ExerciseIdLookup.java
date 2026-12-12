package storage;

import domain.exercise.ExerciseIds;
import domain.exercise.TrackingInference;
import intelligence.TrackingType;
import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import util.AppLog;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * M2 新写入路径的 exercise_id 解析：已知名称/别名命中内置或用户动作；未知名称注册确定性 USER 动作。
 *
 * <p>在调用方事务内用同一 Connection 执行，避免嵌套连接与 SQLite 锁冲突；任何映射失败只记日志并返回 null，
 * 不阻塞训练记录保存（旧名称列仍在，历史引用不被破坏）。
 */
public final class ExerciseIdLookup {

    private static final String SOURCE_USER = "USER";
    private static final String PRIMARY = "PRIMARY";

    private ExerciseIdLookup() {
    }

    /** 解析动作（含未知时注册自定义动作）；失败返回 null（不抛异常给写入方）。 */
    public static String resolveOrCreate(Connection connection, Exercise exercise) {
        if (connection == null || exercise == null || exercise.getName() == null
                || exercise.getName().isBlank()) {
            return null;
        }
        try {
            String existing = findExisting(connection, exercise.getName().trim());
            if (existing != null) {
                return existing;
            }
            return registerCustom(connection, exercise.getName().trim(),
                    exercise.getExerciseType(), exercise.getMuscleGroup());
        } catch (SQLException | RuntimeException e) {
            AppLog.warn("解析动作 exercise_id 失败（保留名称，exercise_id=NULL）："
                    + exercise.getName() + " - " + e.getMessage());
            return null;
        }
    }

    private static String findExisting(Connection connection, String rawName) throws SQLException {
        String normalized = ExerciseIds.matchKey(rawName);
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT exercise_id FROM exercise WHERE name_zh = ? OR lower(name_en) = lower(?)" +
                        " OR exercise_id IN (SELECT exercise_id FROM exercise_alias WHERE normalized = ?)" +
                        " LIMIT 1")) {
            ps.setString(1, rawName);
            ps.setString(2, rawName);
            ps.setString(3, normalized);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return rs.getString(1);
                }
            }
        }
        String variant = ExerciseIds.matchKey(ExerciseIds.variantBaseName(rawName));
        if (!variant.isBlank() && !variant.equals(normalized)) {
            try (PreparedStatement ps = connection.prepareStatement(
                    "SELECT exercise_id FROM exercise_alias WHERE normalized = ? LIMIT 1")) {
                ps.setString(1, variant);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        return rs.getString(1);
                    }
                }
            }
        }
        return null;
    }

    private static String registerCustom(Connection connection, String name, ExerciseType type,
                                         MuscleGroup group) throws SQLException {
        String exerciseId = ExerciseIds.customId(name);
        TrackingType trackingType = inferTracking(type, group, name);
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT OR IGNORE INTO exercise(exercise_id, name_zh, tracking_type, source," +
                        " custom_flag, active) VALUES (?, ?, ?, ?, 1, 1)")) {
            ps.setString(1, exerciseId);
            ps.setString(2, name);
            ps.setString(3, trackingType.name());
            ps.setString(4, SOURCE_USER);
            ps.executeUpdate();
        }
        String normalized = ExerciseIds.matchKey(name);
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT OR IGNORE INTO exercise_alias(exercise_id, alias, normalized, source, confidence)" +
                        " VALUES (?, ?, ?, ?, 1.0)")) {
            ps.setString(1, exerciseId);
            ps.setString(2, name);
            ps.setString(3, normalized);
            ps.setString(4, SOURCE_USER);
            ps.executeUpdate();
        }
        if (group != null) {
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT OR IGNORE INTO exercise_muscle(exercise_id, muscle_group, role," +
                            " attribution, version) VALUES (?, ?, ?, ?, 1)")) {
                ps.setString(1, exerciseId);
                ps.setString(2, group.name());
                ps.setString(3, PRIMARY);
                ps.setString(4, "APP_INFERRED");
                ps.executeUpdate();
            }
        }
        return exerciseId;
    }

    private static TrackingType inferTracking(ExerciseType type, MuscleGroup group, String name) {
        try {
            TrackingInference inference = ExerciseIds.inferTracking(type, group, null, name);
            return inference == null ? TrackingType.CUSTOM : inference.trackingType();
        } catch (RuntimeException ignored) {
            return TrackingType.CUSTOM;
        }
    }
}