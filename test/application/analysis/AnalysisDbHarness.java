package application.analysis;

import application.planning.PlanSnapshotCodec;
import intelligence.ExerciseMeta;
import intelligence.ExerciseMetaPort;
import intelligence.TrackingType;
import model.BodyMeasurement;
import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import storage.BodyDataStorage;
import storage.Database;
import storage.DietStorage;
import storage.TrainingSessionStorage;
import util.StoragePaths;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 分析测试夹具：共享临时 SQLite 数据目录（只初始化一次）、表清理、模型/日程/建议构造。
 *
 * <p>隔离要求：数据目录指向系统临时目录下的独立文件夹，绝不触碰真实 %APPDATA% 数据。</p>
 */
final class AnalysisDbHarness {

    /** 测试用固定时钟（Asia/Shanghai）：2026-11-30 12:00 本地时间。 */
    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    static final Instant NOW = Instant.parse("2026-11-30T04:00:00Z");

    private static Path dataDir;

    private AnalysisDbHarness() {
    }

    /** 初始化共享临时数据库（只执行一次）。 */
    static synchronized void ensure() {
        if (dataDir != null) {
            return;
        }
        try {
            dataDir = Files.createTempDirectory("fa-analysis-test-");
        } catch (IOException e) {
            throw new IllegalStateException("无法创建分析测试临时目录", e);
        }
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, dataDir.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
    }

    /** 清空业务数据（保留 schema v9 动作库种子）。 */
    static void clearAll() {
        ensure();
        try (Connection connection = Database.getConnection();
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("DELETE FROM training_set");
            statement.executeUpdate("DELETE FROM training_record");
            statement.executeUpdate("DELETE FROM training_session");
            statement.executeUpdate("DELETE FROM training_plan");
            statement.executeUpdate("DELETE FROM body_data");
            statement.executeUpdate("DELETE FROM diet_entry");
            statement.executeUpdate("DELETE FROM planned_workout_exercise");
            statement.executeUpdate("DELETE FROM planned_workout");
            statement.executeUpdate("DELETE FROM plan_version");
            statement.executeUpdate("DELETE FROM cycle");
            statement.executeUpdate("DELETE FROM recommendation");
            statement.executeUpdate("DELETE FROM action_proposal");
            statement.executeUpdate("DELETE FROM audit_event");
        } catch (SQLException e) {
            throw new IllegalStateException("清理分析测试数据失败", e);
        }
    }

    /** 固定时钟。 */
    static Clock clock() {
        return Clock.fixed(NOW, ZONE);
    }

    /** 测试服务：JDBC 数据源 + 指定动作元数据端口 + 默认选项 + 固定时钟。 */
    static AnalysisService service(ExerciseMetaPort metaPort) {
        return new AnalysisService(new JdbcAnalysisDataSource(), metaPort, AnalysisOptions.defaults(),
                clock(), ZONE);
    }

    /** 测试服务：默认动作元数据端口（数据库 v9 动作库）。 */
    static AnalysisService service() {
        return new AnalysisService(new JdbcAnalysisDataSource(), null, AnalysisOptions.defaults(),
                clock(), ZONE);
    }

    // ------------------------------------------------------------------
    // 计划 / 训练会话
    // ------------------------------------------------------------------

    /** 新计划（带稳定 uuid，供计划版本/周期关联）。 */
    static TrainingPlan plan(String name) {
        ensure();
        TrainingPlan plan = new TrainingPlan(name);
        plan.setUuid(UUID.randomUUID().toString());
        return plan;
    }

    /** 负重动作记录：weight×reps（可多组）。 */
    static TrainingRecord weightedRecord(String exerciseName, MuscleGroup group, double weight, int... reps) {
        Exercise exercise = new Exercise(exerciseName, group, ExerciseType.WEIGHTED);
        List<TrainingSet> sets = new ArrayList<>();
        for (int rep : reps) {
            sets.add(new TrainingSet(weight, rep));
        }
        return new TrainingRecord(exercise, sets, 0.0, 0.0);
    }

    /** 带记录级 RPE 的负重动作记录。 */
    static TrainingRecord weightedRecord(String exerciseName, MuscleGroup group, double weight, double rpe,
                                         int... reps) {
        Exercise exercise = new Exercise(exerciseName, group, ExerciseType.WEIGHTED);
        List<TrainingSet> sets = new ArrayList<>();
        for (int rep : reps) {
            sets.add(new TrainingSet(weight, rep));
        }
        return new TrainingRecord(exercise, sets, rpe, 0.0);
    }

    /** 保存一个完成会话（client_id 稳定；数据库按计划名+日期幂等 upsert）。 */
    static TrainingSession saveSession(TrainingPlan plan, LocalDate date, String clientId,
                                       TrainingRecord... records) {
        ensure();
        TrainingSession session = new TrainingSession(date);
        session.setClientId(clientId);
        for (TrainingRecord record : records) {
            session.addRecord(record);
        }
        new TrainingSessionStorage().saveSession(plan, session);
        return session;
    }

    /** 保存带真实起止时间的会话（用于时长×RPE 负荷测试）。 */
    static TrainingSession saveSessionWithTimes(TrainingPlan plan, LocalDate date, String clientId,
                                                String startedAt, String endedAt,
                                                TrainingRecord... records) {
        TrainingSession session = saveSession(plan, date, clientId, records);
        session.setLocalStartedAt(startedAt);
        session.setEndedAt(endedAt);
        new TrainingSessionStorage().saveSession(plan, session);
        return session;
    }

    /** 删除会话（按计划名+日期）。 */
    static void deleteSession(TrainingPlan plan, LocalDate date) {
        ensure();
        TrainingSession session = new TrainingSession(date);
        new TrainingSessionStorage().deleteSession(plan, session);
    }

    /** 按 client_id 查会话 id；不存在返回 -1。 */
    static int sessionIdByClientId(String planName, String clientId) {
        return new TrainingSessionStorage().findSessionIdByClientId(planName, clientId);
    }

    // ------------------------------------------------------------------
    // 身体 / 饮食
    // ------------------------------------------------------------------

    /** 保存身体测量（同日期覆盖）。 */
    static BodyMeasurement saveBody(LocalDate date, Double weight, Double bodyFat, Double waist) {
        ensure();
        BodyMeasurement measurement = new BodyMeasurement(date);
        measurement.setWeight(weight);
        measurement.setBodyFatPercentage(bodyFat);
        measurement.setWaistCircumference(waist);
        new BodyDataStorage().saveBodyData(measurement);
        return measurement;
    }

    /** 按日期删除身体测量。 */
    static boolean deleteBody(LocalDate date) {
        ensure();
        return new BodyDataStorage().deleteBodyData(date);
    }

    /** 添加饮食记录（用于数据指纹/缓存失效测试）。 */
    static long saveDiet(LocalDate date, String name, double calories) {
        ensure();
        return new DietStorage().addEntry(model.DietEntry.newEntry(date, "breakfast", name,
                calories, 10, 20, 5));
    }

    // ------------------------------------------------------------------
    // 计划版本 / 周期 / 日程
    // ------------------------------------------------------------------

    /** 插入计划版本快照；返回版本 id。 */
    static String insertPlanVersion(String planUuid, int version, String snapshotJson) {
        ensure();
        String id = UUID.randomUUID().toString();
        executeUpdate("INSERT INTO plan_version(id, plan_id, plan_uuid, version, created_at, reason,"
                + " parent_version_id, snapshot_json, published) VALUES(?,?,?,?,?,?,?,?,?)",
                id, null, planUuid, version, "2026-11-01 08:00:00", "MANUAL", null, snapshotJson, 1);
        return id;
    }

    /** 插入训练周期；返回周期 id。 */
    static String insertCycle(String planUuid, String name, int weeks, LocalDate startDate, String status) {
        ensure();
        String id = UUID.randomUUID().toString();
        executeUpdate("INSERT INTO cycle(id, plan_uuid, plan_version_id, name, weeks, start_date, focus,"
                + " status, created_at) VALUES(?,?,?,?,?,?,?,?,?)",
                id, planUuid, null, name, weeks, startDate.toString(), "增肌", status,
                "2026-11-01 08:00:00");
        return id;
    }

    /** 插入计划日程（可带处方快照 JSON）；返回 planned_workout.uuid。 */
    static String insertPlanned(String planName, LocalDate date, String name, String planVersionId,
                                String state, String prescriptionJson) {
        ensure();
        String uuid = UUID.randomUUID().toString();
        executeUpdate("INSERT INTO planned_workout(plan_name, workout_date, name, focus, uuid, profile_id,"
                + " plan_version_id, prescription_json, state, revision) VALUES(?,?,?,?,?,?,?,?,?,1)",
                planName, date.toString(), name, "", uuid, Database.DEFAULT_PROFILE_ID,
                planVersionId, prescriptionJson, state);
        return uuid;
    }

    /** 插入旧式计划日程动作表（planned_workout_exercise）。 */
    static void insertPlannedLegacyExercise(String workoutUuid, int order, String exerciseName, int sets,
                                            int reps, double weight) {
        ensure();
        Long workoutId = queryLong("SELECT id FROM planned_workout WHERE uuid = ?", workoutUuid);
        if (workoutId == null) {
            throw new IllegalStateException("计划日程不存在：" + workoutUuid);
        }
        executeUpdate("INSERT INTO planned_workout_exercise(workout_id, sort_order, name, sets, reps, rpe,"
                + " weight) VALUES(?,?,?,?,?,?,?)",
                workoutId.intValue(), order, exerciseName, sets, reps, null, weight);
    }

    /** 构造训练日处方 JSON。 */
    static String workoutJson(String planName, String planVersionId, String workoutName,
                              PlanSnapshotCodec.ExercisePrescription... exercises) {
        return PlanSnapshotCodec.encodeWorkout(new PlanSnapshotCodec.WorkoutPrescription(
                planVersionId, planName, workoutName, "", null, List.of(exercises)));
    }

    /** 构造动作处方（weight×reps×sets，均为工作组）。 */
    static PlanSnapshotCodec.ExercisePrescription plannedExercise(String exerciseName, MuscleGroup group,
                                                                    int sets, double weight, int reps) {
        List<PlanSnapshotCodec.SetPrescription> prescriptions = new ArrayList<>();
        for (int i = 0; i < sets; i++) {
            prescriptions.add(new PlanSnapshotCodec.SetPrescription(weight, reps, null, null, null,
                    false, false));
        }
        return new PlanSnapshotCodec.ExercisePrescription(exerciseName, group.name(),
                ExerciseType.WEIGHTED.name(), prescriptions);
    }

    /** 构造计划快照 JSON（plan_version.snapshot_json）。 */
    static String planSnapshotJson(TrainingPlan plan, int version) {
        return PlanSnapshotCodec.encodePlan(plan, version);
    }

    // ------------------------------------------------------------------
    // 建议 / 提案
    // ------------------------------------------------------------------

    /** 插入建议记录。 */
    static void insertRecommendation(String id, String type, String decision, String status,
                                     String confidence, String algorithmVersion, Instant createdAt,
                                     String proposalId) {
        ensure();
        executeUpdate("INSERT INTO recommendation(id, profile_id, type, decision, payload_json, evidence_json,"
                + " algorithm_version, confidence, status, created_at, expires_at, proposal_id)"
                + " VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
                id, Database.DEFAULT_PROFILE_ID, type, decision, "{}", "[]",
                algorithmVersion, confidence, status, createdAt.toString(), null, proposalId);
    }

    /** 插入动作提案记录。 */
    static void insertProposal(String id, String kind, String state, Instant createdAt,
                               String appliedEntity, String appliedEntityId) {
        ensure();
        executeUpdate("INSERT INTO action_proposal(id, profile_id, kind, payload_json, payload_hash,"
                + " expected_revision, state, created_at, resolved_at, applied_entity, applied_entity_id,"
                + " undo_ref) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)",
                id, Database.DEFAULT_PROFILE_ID, kind, "{}", "hash", null, state,
                createdAt.toString(), null, appliedEntity, appliedEntityId, null);
    }

    // ------------------------------------------------------------------
    // 动作元数据
    // ------------------------------------------------------------------

    /** 固定动作元数据端口：只认识给定名称，其余返回空（走兜底并标未知）。 */
    static ExerciseMetaPort metaPort(Map<String, ExerciseMeta> metas) {
        return name -> Optional.ofNullable(metas.get(name));
    }

    /** 负重动作元数据（主肌群 + 可选次肌群）。 */
    static ExerciseMeta weightedMeta(String equipment, MuscleGroup primary, MuscleGroup... secondary) {
        return new ExerciseMeta(TrackingType.WEIGHT_REPS, equipment, List.of(primary), List.of(secondary));
    }

    /** 简单元数据映射构造。 */
    static Map<String, ExerciseMeta> metaMap() {
        return new LinkedHashMap<>();
    }

    // ------------------------------------------------------------------
    // SQL 工具 / 查询断言
    // ------------------------------------------------------------------

    static void executeUpdate(String sql, Object... parameters) {
        ensure();
        try (Connection connection = Database.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) {
                statement.setObject(i + 1, parameters[i]);
            }
            statement.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("执行测试 SQL 失败：" + sql, e);
        }
    }

    static Long queryLong(String sql, Object... parameters) {
        Object value = querySingle(sql, parameters);
        return value == null ? null : ((Number) value).longValue();
    }

    static String queryString(String sql, Object... parameters) {
        Object value = querySingle(sql, parameters);
        return value == null ? null : String.valueOf(value);
    }

    static Object querySingle(String sql, Object... parameters) {
        ensure();
        try (Connection connection = Database.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) {
                statement.setObject(i + 1, parameters[i]);
            }
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? rs.getObject(1) : null;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("执行测试查询失败：" + sql, e);
        }
    }

    /** 断言来源 id 指向的会话记录存在。 */
    static boolean sessionExistsBySource(String sourceId) {
        if (sourceId == null || !sourceId.startsWith(AnalysisSourceIds.SESSION)) {
            return false;
        }
        String key = sourceId.substring(AnalysisSourceIds.SESSION.length());
        Long byClient = queryLong("SELECT COUNT(*) FROM training_session WHERE client_id = ?", key);
        if (byClient != null && byClient > 0) {
            return true;
        }
        Long byDate = queryLong("SELECT COUNT(*) FROM training_session WHERE training_date = ?", key);
        return byDate != null && byDate > 0;
    }

    /** 断言来源 id 指向的身体记录存在。 */
    static boolean bodyExistsBySource(String sourceId) {
        if (sourceId == null || !sourceId.startsWith(AnalysisSourceIds.BODY)) {
            return false;
        }
        String date = sourceId.substring(AnalysisSourceIds.BODY.length());
        LocalDate parsed = AnalysisSupport.parseDateOrNull(date);
        if (parsed == null) {
            return false;
        }
        // body_data.date 的 SQLite 存储格式由写入路径决定（TEXT 或 epoch 毫秒），用存储层读取避免格式假设。
        return new BodyDataStorage().getBodyDataByDate(parsed) != null;
    }
}
