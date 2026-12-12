package application.analysis;

import intelligence.CatalogExerciseMetaPort;
import intelligence.ExerciseMetaPort;
import model.BodyMeasurement;
import model.TrainingPlan;
import storage.BodyDataStorage;
import storage.Database;
import storage.ExerciseStorage;
import storage.TrainingSessionStorage;
import util.AppLog;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 基于现有 SQLite 存储的只读实现：身体/训练数据复用 M1/M2 storage，其余表用轻量只读 SQL。
 *
 * <p>只读约定：本类不执行任何 INSERT/UPDATE/DELETE；{@link #fingerprint(String, String)} 只做
 * COUNT/MAX/SUM 聚合。数据目录与连接由 {@link Database}/{@link storage.StoragePaths} 统一管理，
 * 测试必须先把数据目录指到临时目录（{@code fitnessanalyzer.dataDir}）再构造本类。</p>
 */
public final class JdbcAnalysisDataSource implements AnalysisDataSource {

    private final BodyDataStorage bodyDataStorage = new BodyDataStorage();
    private final TrainingSessionStorage sessionStorage = new TrainingSessionStorage();

    @Override
    public ExerciseMetaPort exerciseMetaPort() {
        try {
            return new ExerciseStorage().metaPort();
        } catch (RuntimeException e) {
            // 极旧/结构异常的库：退回内置动作库兜底，保证分析视图仍可打开（质量标记会显示未知器械/肌群）。
            AppLog.warn("动作库元数据端口不可用，退回内置动作目录：" + e.getMessage());
            return CatalogExerciseMetaPort.builtIn();
        }
    }

    @Override
    public TrainingPlan loadTrainingPlan(String planName) {
        if (planName == null || planName.isBlank()) {
            throw new IllegalArgumentException("加载训练计划需要计划名称");
        }
        TrainingPlan plan = new TrainingPlan(planName.trim());
        try (Connection connection = Database.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT uuid FROM training_plan WHERE name = ?")) {
            statement.setString(1, planName.trim());
            try (ResultSet rs = statement.executeQuery()) {
                if (rs.next()) {
                    plan.setUuid(rs.getString("uuid"));
                }
            }
        } catch (SQLException e) {
            throw new storage.StorageException("读取训练计划失败：" + planName, e);
        }
        try {
            sessionStorage.loadAllSessions(plan);
        } catch (RuntimeException e) {
            // 会话明细损坏时仍返回计划壳，视图会按“无训练记录”处理并给出数据不足告警。
            AppLog.warn("加载训练会话失败（分析将按无记录处理）：" + e.getMessage());
        }
        return plan;
    }

    @Override
    public List<BodyMeasurement> loadBodyMeasurements() {
        return bodyDataStorage.loadAllBodyData();
    }

    @Override
    public List<PlannedWorkoutRecord> loadPlannedWorkouts(String planName) {
        boolean filterPlan = planName != null && !planName.isBlank();
        Map<Long, List<PlannedExerciseRecord>> exercisesByWorkout = new LinkedHashMap<>();
        try (Connection connection = Database.getConnection()) {
            String exerciseSql = """
                    SELECT e.workout_id, e.name, e.sets, e.reps, e.weight
                      FROM planned_workout_exercise e
                      JOIN planned_workout w ON w.id = e.workout_id
                    """ + (filterPlan ? " WHERE w.plan_name = ?" : "")
                    + " ORDER BY e.workout_id, e.sort_order";
            try (PreparedStatement statement = connection.prepareStatement(exerciseSql)) {
                if (filterPlan) {
                    statement.setString(1, planName.trim());
                }
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        long workoutId = rs.getLong("workout_id");
                        double weight = rs.getDouble("weight");
                        Double weightValue = rs.wasNull() ? null : weight;
                        exercisesByWorkout.computeIfAbsent(workoutId, key -> new ArrayList<>())
                                .add(new PlannedExerciseRecord(rs2(rs, "name"), rs.getInt("sets"),
                                        rs.getInt("reps"), weightValue));
                    }
                }
            }
            String sql = """
                    SELECT id, uuid, plan_name, workout_date, name, focus, plan_version_id,
                           prescription_json, state, revision
                      FROM planned_workout
                    """ + (filterPlan ? " WHERE plan_name = ?" : "")
                    + " ORDER BY workout_date, id";
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                if (filterPlan) {
                    statement.setString(1, planName.trim());
                }
                try (ResultSet rs = statement.executeQuery()) {
                    List<PlannedWorkoutRecord> result = new ArrayList<>();
                    while (rs.next()) {
                        long id = rs.getLong("id");
                        LocalDate date = readDate(rs, "workout_date");
                        if (date == null) {
                            continue;
                        }
                        List<PlannedExerciseRecord> exercises = exercisesByWorkout.getOrDefault(id, List.of());
                        result.add(new PlannedWorkoutRecord(rs.getString("uuid"), rs.getString("plan_name"),
                                date, rs.getString("name"), rs.getString("focus"),
                                rs.getString("plan_version_id"), rs.getString("prescription_json"),
                                rs.getString("state"), rs.getInt("revision"), exercises));
                    }
                    return result;
                }
            }
        } catch (SQLException e) {
            throw new storage.StorageException("读取计划日程失败", e);
        }
    }

    @Override
    public List<PlanVersionRecord> loadPlanVersions(String planUuid) {
        if (planUuid == null || planUuid.isBlank()) {
            return List.of();
        }
        try (Connection connection = Database.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT id, version, created_at, reason, published FROM plan_version"
                             + " WHERE plan_uuid = ? ORDER BY version")) {
            statement.setString(1, planUuid.trim());
            try (ResultSet rs = statement.executeQuery()) {
                List<PlanVersionRecord> result = new ArrayList<>();
                while (rs.next()) {
                    result.add(new PlanVersionRecord(rs.getString("id"), rs.getInt("version"),
                            rs.getString("created_at"), rs.getString("reason"), rs.getInt("published") != 0));
                }
                return result;
            }
        } catch (SQLException e) {
            throw new storage.StorageException("读取计划版本失败", e);
        }
    }

    @Override
    public List<CycleRecord> loadCycles(String planUuid) {
        if (planUuid == null || planUuid.isBlank()) {
            return List.of();
        }
        try (Connection connection = Database.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT id, name, weeks, start_date, status FROM cycle"
                             + " WHERE plan_uuid = ? ORDER BY start_date, rowid")) {
            statement.setString(1, planUuid.trim());
            try (ResultSet rs = statement.executeQuery()) {
                List<CycleRecord> result = new ArrayList<>();
                while (rs.next()) {
                    result.add(new CycleRecord(rs.getString("id"), rs.getString("name"),
                            rs.getInt("weeks"), readDate(rs, "start_date"), rs.getString("status")));
                }
                return result;
            }
        } catch (SQLException e) {
            throw new storage.StorageException("读取训练周期失败", e);
        }
    }

    @Override
    public List<RecommendationRecord> loadRecommendations() {
        try (Connection connection = Database.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT id, type, decision, status, confidence, algorithm_version, created_at,"
                             + " proposal_id FROM recommendation ORDER BY created_at, id");
             ResultSet rs = statement.executeQuery()) {
            List<RecommendationRecord> result = new ArrayList<>();
            while (rs.next()) {
                result.add(new RecommendationRecord(rs.getString("id"), rs.getString("type"),
                        rs.getString("decision"), rs.getString("status"), rs.getString("confidence"),
                        rs.getString("algorithm_version"), rs.getString("created_at"),
                        rs.getString("proposal_id")));
            }
            return result;
        } catch (SQLException e) {
            throw new storage.StorageException("读取建议记录失败", e);
        }
    }

    @Override
    public List<ProposalRecord> loadProposals() {
        try (Connection connection = Database.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT id, kind, state, created_at, applied_entity, applied_entity_id"
                             + " FROM action_proposal ORDER BY created_at, id");
             ResultSet rs = statement.executeQuery()) {
            List<ProposalRecord> result = new ArrayList<>();
            while (rs.next()) {
                result.add(new ProposalRecord(rs.getString("id"), rs.getString("kind"),
                        rs.getString("state"), rs.getString("created_at"),
                        rs.getString("applied_entity"), rs.getString("applied_entity_id")));
            }
            return result;
        } catch (SQLException e) {
            throw new storage.StorageException("读取动作提案失败", e);
        }
    }

    // ------------------------------------------------------------------
    // 数据指纹
    // ------------------------------------------------------------------

    /**
     * 只读聚合指纹：每表 1 条 SELECT，覆盖 count/max(rowid)/关键数值与状态聚合。
     * 表结构缺失时返回 UNAVAILABLE 占位而不是抛异常（旧库仍可打开分析页）。
     */
    @Override
    public AnalysisFingerprint fingerprint(String planName, String planUuid) {
        List<AnalysisFingerprint.TableFingerprint> tables = new ArrayList<>();
        try (Connection connection = Database.getConnection()) {
            tables.add(tableFingerprint(connection, "training_plan",
                    "COALESCE(SUM(LENGTH(COALESCE(name, ''))), 0)"));
            tables.add(tableFingerprint(connection, "training_session",
                    "COALESCE(SUM(COALESCE(revision, 0)), 0)",
                    "COALESCE(MAX(COALESCE(training_date, '')), '')",
                    "COALESCE(SUM(CASE WHEN status = 'COMPLETED' THEN 1 ELSE 0 END), 0)",
                    "COALESCE(SUM(LENGTH(COALESCE(title, ''))), 0)"));
            tables.add(tableFingerprint(connection, "training_record",
                    "COALESCE(SUM(COALESCE(rest_seconds, 0)), 0)",
                    "COALESCE(SUM(COALESCE(ROUND(rpe * 100), 0)), 0)",
                    "COALESCE(SUM(LENGTH(COALESCE(exercise_name, ''))), 0)"));
            tables.add(tableFingerprint(connection, "training_set",
                    "COALESCE(SUM(COALESCE(revision, 0)), 0)",
                    "COALESCE(SUM(COALESCE(ROUND(weight * 100), 0)), 0)",
                    "COALESCE(SUM(COALESCE(reps, 0)), 0)",
                    "COALESCE(SUM(CASE WHEN warmup <> 0 THEN 1 ELSE 0 END), 0)",
                    "COALESCE(SUM(CASE WHEN state = 'COMPLETED' THEN 1 ELSE 0 END), 0)",
                    "COALESCE(SUM(COALESCE(ROUND(rir * 100), 0)), 0)",
                    "COALESCE(SUM(COALESCE(ROUND(rpe * 100), 0)), 0)"));
            tables.add(tableFingerprint(connection, "body_data",
                    "COALESCE(SUM(ROUND(COALESCE(weight, 0) * 100)), 0)",
                    "COALESCE(SUM(ROUND(COALESCE(body_fat, 0) * 100)), 0)",
                    "COALESCE(SUM(ROUND(COALESCE(chest, 0) * 100)), 0)",
                    "COALESCE(SUM(ROUND(COALESCE(waist, 0) * 100)), 0)",
                    "COALESCE(SUM(ROUND(COALESCE(hip, 0) * 100)), 0)",
                    "COALESCE(SUM(ROUND(COALESCE(bicep, 0) * 100)), 0)",
                    "COALESCE(SUM(ROUND(COALESCE(thigh, 0) * 100)), 0)",
                    "COALESCE(SUM(ROUND(COALESCE(calf, 0) * 100)), 0)",
                    "COALESCE(SUM(ROUND(COALESCE(forearm, 0) * 100)), 0)",
                    "COALESCE(SUM(ROUND(COALESCE(neck, 0) * 100)), 0)",
                    "COALESCE(MAX(COALESCE(date, '')), '')"));
            tables.add(tableFingerprint(connection, "diet_entry",
                    "COALESCE(SUM(ROUND(COALESCE(calories, 0) * 100)), 0)",
                    "COALESCE(SUM(ROUND(COALESCE(protein, 0) * 100)), 0)",
                    "COALESCE(SUM(ROUND(COALESCE(carbs, 0) * 100)), 0)",
                    "COALESCE(SUM(ROUND(COALESCE(fat, 0) * 100)), 0)",
                    "COALESCE(SUM(LENGTH(COALESCE(name, ''))), 0)"));
            tables.add(tableFingerprint(connection, "planned_workout",
                    "COALESCE(SUM(COALESCE(revision, 0)), 0)",
                    "COALESCE(SUM(CASE WHEN state = 'COMPLETED' THEN 1 ELSE 0 END), 0)",
                    "COALESCE(SUM(CASE WHEN state = 'SKIPPED' THEN 1 ELSE 0 END), 0)",
                    "COALESCE(SUM(CASE WHEN state = 'CANCELED' THEN 1 ELSE 0 END), 0)",
                    "COALESCE(SUM(LENGTH(COALESCE(prescription_json, ''))), 0)",
                    "COALESCE(MAX(COALESCE(plan_version_id, '')), '')",
                    "COALESCE(MAX(COALESCE(workout_date, '')), '')"));
            tables.add(tableFingerprint(connection, "planned_workout_exercise",
                    "COALESCE(SUM(COALESCE(sets, 0)), 0)",
                    "COALESCE(SUM(COALESCE(reps, 0)), 0)"));
            tables.add(tableFingerprint(connection, "plan_version",
                    "COALESCE(MAX(COALESCE(version, 0)), 0)",
                    "COALESCE(SUM(LENGTH(COALESCE(snapshot_json, ''))), 0)",
                    "COALESCE(SUM(CASE WHEN published <> 0 THEN 1 ELSE 0 END), 0)",
                    "COALESCE(MAX(COALESCE(created_at, '')), '')"));
            tables.add(tableFingerprint(connection, "cycle",
                    "COALESCE(SUM(COALESCE(weeks, 0)), 0)",
                    "COALESCE(MAX(COALESCE(start_date, '')), '')",
                    "COALESCE(SUM(LENGTH(COALESCE(status, ''))), 0)",
                    "COALESCE(SUM(LENGTH(COALESCE(name, ''))), 0)"));
            tables.add(tableFingerprint(connection, "recommendation",
                    "COALESCE(SUM(CASE WHEN status = 'ACTIVE' THEN 1 ELSE 0 END), 0)",
                    "COALESCE(SUM(CASE WHEN status = 'DISMISSED' THEN 1 ELSE 0 END), 0)",
                    "COALESCE(SUM(CASE WHEN status = 'ACCEPTED' THEN 1 ELSE 0 END), 0)",
                    "COALESCE(SUM(LENGTH(COALESCE(payload_json, ''))), 0)",
                    "COALESCE(MAX(COALESCE(created_at, '')), '')",
                    "COALESCE(SUM(CASE WHEN proposal_id IS NULL OR TRIM(proposal_id) = '' THEN 0 ELSE 1 END), 0)"));
            tables.add(tableFingerprint(connection, "action_proposal",
                    "COALESCE(SUM(CASE WHEN state = 'APPLIED' THEN 1 ELSE 0 END), 0)",
                    "COALESCE(SUM(CASE WHEN state = 'REJECTED' THEN 1 ELSE 0 END), 0)",
                    "COALESCE(SUM(LENGTH(COALESCE(payload_json, ''))), 0)",
                    "COALESCE(MAX(COALESCE(created_at, '')), '')",
                    "COALESCE(SUM(LENGTH(COALESCE(applied_entity_id, ''))), 0)"));
            tables.add(tableFingerprint(connection, "exercise",
                    "COALESCE(SUM(LENGTH(COALESCE(name_zh, ''))), 0)",
                    "COALESCE(SUM(LENGTH(COALESCE(tracking_type, ''))), 0)"));
            tables.add(tableFingerprint(connection, "exercise_muscle",
                    "COALESCE(SUM(LENGTH(COALESCE(muscle_group, ''))), 0)"));
        } catch (SQLException e) {
            throw new storage.StorageException("读取数据指纹失败", e);
        }
        return AnalysisFingerprint.of(tables);
    }

    /** 单表指纹：SELECT COUNT(*), MAX(rowid), <aggregates>；失败返回 UNAVAILABLE。 */
    private static AnalysisFingerprint.TableFingerprint tableFingerprint(Connection connection,
                                                                         String table,
                                                                         String... aggregates) {
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) AS row_count, MAX(rowid) AS max_row_id");
        for (int i = 0; i < aggregates.length; i++) {
            sql.append(", ").append(aggregates[i]).append(" AS a").append(i);
        }
        sql.append(" FROM ").append(table);
        try (PreparedStatement statement = connection.prepareStatement(sql.toString());
             ResultSet rs = statement.executeQuery()) {
            if (!rs.next()) {
                return AnalysisFingerprint.TableFingerprint.unavailable(table);
            }
            long rowCount = rs.getLong("row_count");
            long maxId = rs.getLong("max_row_id");
            Long maxRowId = rs.wasNull() ? null : maxId;
            StringBuilder aggregate = new StringBuilder();
            ResultSetMetaData meta = rs.getMetaData();
            for (int column = 1; column <= meta.getColumnCount(); column++) {
                String label = meta.getColumnLabel(column);
                if (!label.startsWith("a")) {
                    continue;
                }
                if (aggregate.length() > 0) {
                    aggregate.append('/');
                }
                aggregate.append(String.valueOf(rs.getObject(column)));
            }
            return new AnalysisFingerprint.TableFingerprint(table, rowCount, maxRowId, aggregate.toString());
        } catch (SQLException e) {
            AppLog.warn("数据指纹表不可用（按 UNAVAILABLE 记录）：" + table + " - " + e.getMessage());
            return AnalysisFingerprint.TableFingerprint.unavailable(table);
        }
    }

    private static LocalDate readDate(ResultSet rs, String column) throws SQLException {
        String text = rs.getString(column);
        LocalDate parsed = AnalysisSupport.parseDateOrNull(text);
        if (parsed != null) {
            return parsed;
        }
        // SQLite JDBC 在某些写入路径下把 DATE 存成 epoch 毫秒（UTC 零点）；两种格式都要能读。
        if (text != null && text.trim().matches("-?\\d+")) {
            try {
                return java.time.Instant.ofEpochMilli(Long.parseLong(text.trim()))
                        .atZone(java.time.ZoneOffset.UTC).toLocalDate();
            } catch (RuntimeException ignored) {
                // 继续尝试 JDBC getDate
            }
        }
        try {
            java.sql.Date date = rs.getDate(column);
            if (date != null) {
                return date.toLocalDate();
            }
        } catch (SQLException ignored) {
            // 未知格式：返回 null，由调用方按缺失处理（不猜日期）
        }
        return null;
    }

    private static String rs2(ResultSet rs, String column) throws SQLException {
        return rs.getString(column);
    }
}
