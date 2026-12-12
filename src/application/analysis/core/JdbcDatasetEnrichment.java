package application.analysis.core;

import domain.exercise.ExerciseIds;
import model.Exercise;
import model.TrainingPlan;
import storage.Database;
import storage.StorageException;
import util.AppLog;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 只读装载数据集补充数据（3.3 硬化 A：数据集覆盖计划版本/动作稳定 ID/身体测量/饮食）。
 *
 * <p>边界：</p>
 * <ul>
 *   <li>只读 SQL，不注册动作、不写任何业务表；</li>
 *   <li>plan_version 取该 plan_uuid 的最新版本（version 最大）；</li>
 *   <li>动作库 ID 用 exercise.name_zh/name_en 与 exercise_alias.normalized 只读匹配，
 *       未知动作返回空串（不伪造、不注册）；</li>
 *   <li>body_data → {@link AnalysisDataset.MeasurementInfo}（kind 用稳定英文名），
 *       diet_entry → {@link AnalysisDataset.DietInfo}；</li>
 *   <li>表缺失（如旧库/测试库未建表）返回空并 {@link AppLog#warn(String)}，
 *       其他 SQL/schema 错误抛 {@link StorageException}，不静默吞掉。</li>
 * </ul>
 */
public final class JdbcDatasetEnrichment {

    public static final String KIND_HEIGHT = "height_cm";
    public static final String KIND_WEIGHT = "body_weight_kg";
    public static final String KIND_BODY_FAT = "body_fat_percent";
    public static final String KIND_BICEP = "bicep_cm";
    public static final String KIND_FOREARM = "forearm_cm";
    public static final String KIND_CHEST = "chest_cm";
    public static final String KIND_WAIST = "waist_cm";
    public static final String KIND_HIP = "hip_cm";
    public static final String KIND_THIGH = "thigh_cm";
    public static final String KIND_CALF = "calf_cm";
    public static final String KIND_NECK = "neck_cm";

    private static final int DEFAULT_USER_ID = 1;

    private JdbcDatasetEnrichment() {
    }

    /** 装载一份补充数据；计划为 null 时返回 empty。 */
    public static AnalysisDatasetEnrichment load(TrainingPlan plan) {
        if (plan == null) {
            return AnalysisDatasetEnrichment.empty();
        }
        List<AnalysisDataset.MeasurementInfo> measurements = new ArrayList<>();
        List<AnalysisDataset.DietInfo> diets = new ArrayList<>();
        Map<String, String> catalogIds = new HashMap<>();
        AnalysisDataset.PlanInfo planInfo = planIdentity(plan);
        try (Connection connection = Database.getConnection()) {
            planInfo = loadPlanInfo(connection, plan);
            catalogIds.putAll(loadCatalogIds(connection));
            measurements.addAll(loadMeasurements(connection));
            diets.addAll(loadDiets(connection));
        } catch (SQLException e) {
            throw new StorageException("读取数据集补充数据失败", e);
        }
        return new AnalysisDatasetEnrichment(planInfo,
                exercise -> resolveCatalogId(catalogIds, exercise),
                measurements, diets);
    }

    private static AnalysisDataset.PlanInfo planIdentity(TrainingPlan plan) {
        return new AnalysisDataset.PlanInfo(plan.getUuid() == null ? "" : plan.getUuid().trim(),
                plan.getName(), "", null, "");
    }

    private static AnalysisDataset.PlanInfo loadPlanInfo(Connection connection, TrainingPlan plan)
            throws SQLException {
        AnalysisDataset.PlanInfo identity = planIdentity(plan);
        if (identity.planUuid().isBlank()) {
            return identity;
        }
        String sql = "SELECT id, version, created_at FROM plan_version WHERE plan_uuid = ? "
                + "ORDER BY version DESC LIMIT 1";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, identity.planUuid());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return identity;
                }
                Integer version = rs.getObject("version") == null ? null : rs.getInt("version");
                return new AnalysisDataset.PlanInfo(identity.planUuid(), identity.planName(),
                        rs.getString("id"), version, rs.getString("created_at"));
            }
        } catch (SQLException e) {
            if (isMissingTable(e)) {
                AppLog.warn("数据集补充数据缺少 plan_version 表，计划版本按未知处理：" + e.getMessage());
                return identity;
            }
            throw e;
        }
    }

    /** 只读动作库映射：key 前缀区分中文名/英文名/别名归一化键。 */
    private static Map<String, String> loadCatalogIds(Connection connection) throws SQLException {
        Map<String, String> ids = new HashMap<>();
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT exercise_id, name_zh, name_en FROM exercise WHERE active = 1 "
                        + "ORDER BY exercise_id");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                String id = rs.getString("exercise_id");
                putIfAbsent(ids, "zh:" + trim(rs.getString("name_zh")), id);
                String english = trim(rs.getString("name_en"));
                if (!english.isBlank()) {
                    putIfAbsent(ids, "en:" + english.toLowerCase(Locale.ROOT), id);
                }
            }
        } catch (SQLException e) {
            if (isMissingTable(e)) {
                AppLog.warn("数据集补充数据缺少 exercise 表，动作库 ID 按未知处理：" + e.getMessage());
            } else {
                throw e;
            }
        }
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT exercise_id, normalized FROM exercise_alias");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                putIfAbsent(ids, "alias:" + trim(rs.getString("normalized")),
                        rs.getString("exercise_id"));
            }
        } catch (SQLException e) {
            if (isMissingTable(e)) {
                AppLog.warn("数据集补充数据缺少 exercise_alias 表，别名匹配按未知处理：" + e.getMessage());
            } else {
                throw e;
            }
        }
        return ids;
    }

    private static String resolveCatalogId(Map<String, String> ids, Exercise exercise) {
        if (exercise == null || exercise.getName() == null || exercise.getName().isBlank()) {
            return "";
        }
        String name = exercise.getName().trim();
        String hit = ids.get("zh:" + name);
        if (hit != null) {
            return hit;
        }
        hit = ids.get("en:" + name.toLowerCase(Locale.ROOT));
        if (hit != null) {
            return hit;
        }
        hit = ids.get("alias:" + ExerciseIds.matchKey(name));
        if (hit != null) {
            return hit;
        }
        String variant = ExerciseIds.matchKey(ExerciseIds.variantBaseName(name));
        if (!variant.isBlank()) {
            hit = ids.get("alias:" + variant);
        }
        return hit == null ? "" : hit;
    }

    /** body_data → 每行拆成多条 MeasurementInfo；空值不补 0。 */
    private static List<AnalysisDataset.MeasurementInfo> loadMeasurements(Connection connection)
            throws SQLException {
        List<AnalysisDataset.MeasurementInfo> values = new ArrayList<>();
        String sql = "SELECT uuid, date, height, weight, body_fat, bicep, forearm, chest, waist,"
                + " hip, thigh, calf, neck FROM body_data WHERE user_id = ? ORDER BY date";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setInt(1, DEFAULT_USER_ID);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    LocalDate date = localDate(rs.getString("date"));
                    if (date == null) {
                        continue;
                    }
                    String uuid = trim(rs.getString("uuid"));
                    addMeasurement(values, uuid, date, KIND_HEIGHT, "cm", doubleOrNull(rs, "height"));
                    addMeasurement(values, uuid, date, KIND_WEIGHT, "kg", doubleOrNull(rs, "weight"));
                    addMeasurement(values, uuid, date, KIND_BODY_FAT, "%", doubleOrNull(rs, "body_fat"));
                    addMeasurement(values, uuid, date, KIND_BICEP, "cm", doubleOrNull(rs, "bicep"));
                    addMeasurement(values, uuid, date, KIND_FOREARM, "cm", doubleOrNull(rs, "forearm"));
                    addMeasurement(values, uuid, date, KIND_CHEST, "cm", doubleOrNull(rs, "chest"));
                    addMeasurement(values, uuid, date, KIND_WAIST, "cm", doubleOrNull(rs, "waist"));
                    addMeasurement(values, uuid, date, KIND_HIP, "cm", doubleOrNull(rs, "hip"));
                    addMeasurement(values, uuid, date, KIND_THIGH, "cm", doubleOrNull(rs, "thigh"));
                    addMeasurement(values, uuid, date, KIND_CALF, "cm", doubleOrNull(rs, "calf"));
                    addMeasurement(values, uuid, date, KIND_NECK, "cm", doubleOrNull(rs, "neck"));
                }
            }
        } catch (SQLException e) {
            if (isMissingTable(e)) {
                AppLog.warn("数据集补充数据缺少 body_data 表，身体测量按空处理：" + e.getMessage());
                return List.of();
            }
            throw e;
        }
        return values;
    }

    private static void addMeasurement(List<AnalysisDataset.MeasurementInfo> values, String uuid,
                                       LocalDate date, String kind, String unit, Double value) {
        if (value == null) {
            return;
        }
        String id = uuid.isBlank() ? "body:" + date + ":" + kind : uuid + ":" + kind;
        values.add(new AnalysisDataset.MeasurementInfo(id, kind, date, value, unit));
    }

    /** diet_entry → DietInfo；provenance 原样保留，缺失为空串。 */
    private static List<AnalysisDataset.DietInfo> loadDiets(Connection connection) throws SQLException {
        List<AnalysisDataset.DietInfo> values = new ArrayList<>();
        String sql = "SELECT id, uuid, entry_date, meal, name, provenance, calories, protein, carbs, fat"
                + " FROM diet_entry ORDER BY entry_date, id";
        try (PreparedStatement ps = connection.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                LocalDate date = localDate(rs.getString("entry_date"));
                if (date == null) {
                    continue;
                }
                String uuid = trim(rs.getString("uuid"));
                String id = uuid.isBlank() ? "diet:" + rs.getLong("id") : uuid;
                values.add(new AnalysisDataset.DietInfo(id, date, rs.getString("meal"),
                        rs.getString("name"), rs.getString("provenance"),
                        rs.getDouble("calories"), rs.getDouble("protein"),
                        rs.getDouble("carbs"), rs.getDouble("fat")));
            }
        } catch (SQLException e) {
            if (isMissingTable(e)) {
                AppLog.warn("数据集补充数据缺少 diet_entry 表，饮食按空处理：" + e.getMessage());
                return List.of();
            }
            throw e;
        }
        return values;
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    private static void putIfAbsent(Map<String, String> ids, String key, String value) {
        if (value != null && !value.isBlank()) {
            ids.putIfAbsent(key, value);
        }
    }

    private static boolean isMissingTable(SQLException e) {
        String message = e.getMessage();
        return message != null && message.toLowerCase(Locale.ROOT).contains("no such table");
    }

    private static LocalDate localDate(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value.trim());
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static Double doubleOrNull(ResultSet rs, String column) throws SQLException {
        double value = rs.getDouble(column);
        return rs.wasNull() ? null : value;
    }
}
