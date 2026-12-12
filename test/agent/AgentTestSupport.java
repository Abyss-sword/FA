package agent;

import application.StoredRecommendationRepository;
import application.planning.PlanSnapshotCodec;
import intelligence.AlgorithmVersion;
import intelligence.ConfidenceClass;
import intelligence.Recommendation;
import intelligence.RecommendationStatus;
import intelligence.RecommendationType;
import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import storage.Database;
import storage.DatabaseTrainingPlanStorage;
import storage.TrainingSessionStorage;
import util.StoragePaths;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * M4 Agent 测试支持：隔离数据目录、合成数据、SQL 断言与脚本化运行时。
 *
 * <p>只用合成数据，绝不读取真实用户数据库；所有测试数据都写到 JUnit 临时目录。</p>
 */
final class AgentTestSupport {

    private AgentTestSupport() {
    }

    /** 指向临时数据目录并初始化数据库（真实 SQLite）。 */
    static void prepare(Path dataDir) throws Exception {
        Files.createDirectories(dataDir);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, dataDir.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
    }

    /** 清理系统属性与数据库初始化状态。 */
    static void cleanup() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    /** 创建带动作的训练计划并写入 SQLite。 */
    static TrainingPlan createPlan(String planName, String... exerciseNames) {
        TrainingPlan plan = new TrainingPlan(planName);
        for (String name : exerciseNames) {
            MuscleGroup group = name.contains("深蹲") || name.contains("硬拉") ? MuscleGroup.LEGS
                    : MuscleGroup.CHEST;
            plan.addExercise(new Exercise(name, group, ExerciseType.WEIGHTED));
        }
        new DatabaseTrainingPlanStorage().savePlanDefinition(plan);
        return plan;
    }

    /** 为「日程|动作」种一条 ACTIVE 专业建议，供提案工具校验专业依据。 */
    static String seedRecommendation(String workoutUuid, String exerciseName) {
        return seedRecommendation(workoutUuid, exerciseName, 60, 62.5);
    }

    static String seedRecommendation(String workoutUuid, String exerciseName,
                                     double fromWeight, double toWeight) {
        String subjectId = workoutUuid + "|" + exerciseName;
        Recommendation recommendation = new Recommendation(java.util.UUID.randomUUID().toString(),
                RecommendationType.PROGRESSION, "PROPOSE_INCREASE",
                java.util.List.of("ALL_SETS_AT_REP_MAX"),
                java.util.List.of("session:test", "planned:" + workoutUuid),
                ConfidenceClass.MODERATE, AlgorithmVersion.CURRENT, java.time.Instant.now(),
                java.time.Instant.now().plusSeconds(86400), RecommendationStatus.ACTIVE,
                subjectId, "测试建议：在同动作可比重量的前提下小幅加重")
                .withParameter(intelligence.RecommendationParameter.forLoad(
                        exerciseName, fromWeight, toWeight, 2.5));
        new StoredRecommendationRepository().save(recommendation, null);
        return recommendation.id();
    }

    /** 保存一次已完成训练（默认 COMPLETED 状态）。 */
    static void saveSession(TrainingPlan plan, LocalDate date, String exerciseName,
                            double weightKg, int reps, int sets) {
        TrainingSession session = new TrainingSession(date);
        session.addRecord(new TrainingRecord(plan.getExerciseByName(exerciseName), weightKg, reps,
                sets, 8.0, 0.0));
        new TrainingSessionStorage().saveSession(plan, session);
    }

    /** 写入一条带处方 JSON 的未来/当日日程，返回其稳定 uuid。 */
    static String seedScheduledWorkout(String planName, LocalDate date, String workoutName,
                                       String exerciseName, double weightKg, int sets, int reps)
            throws Exception {
        String prescription = PlanSnapshotCodec.encodeWorkout(
                new PlanSnapshotCodec.WorkoutPrescription(null, planName, workoutName, "push", null,
                        List.of(new PlanSnapshotCodec.ExercisePrescription(exerciseName, "CHEST",
                                "WEIGHTED", List.of(new PlanSnapshotCodec.SetPrescription(
                                weightKg, reps, 8.0, 2.0, 90, false, false))))));
        Database.inTransaction(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO planned_workout(plan_name, workout_date, name, focus,"
                            + " prescription_json, state, revision) VALUES (?,?,?,?,?,?,?)")) {
                ps.setString(1, planName);
                ps.setDate(2, java.sql.Date.valueOf(date));
                ps.setString(3, workoutName);
                ps.setString(4, "push");
                ps.setString(5, prescription);
                ps.setString(6, "PLANNED");
                ps.setLong(7, 3L);
                ps.executeUpdate();
            }
            return null;
        }, "写入测试日程失败");
        String uuid = queryString("SELECT uuid FROM planned_workout WHERE plan_name = ?"
                + " ORDER BY id DESC LIMIT 1", planName);
        if (uuid == null || uuid.isBlank()) {
            throw new IllegalStateException("测试日程缺少 uuid");
        }
        return uuid;
    }

    /** 读取日程处方 JSON 中指定动作的首组重量。 */
    static double plannedWeight(String workoutUuid, String exerciseName) {
        String prescription = queryString(
                "SELECT prescription_json FROM planned_workout WHERE uuid = ?", workoutUuid);
        PlanSnapshotCodec.WorkoutPrescription decoded = PlanSnapshotCodec.decodeWorkout(prescription);
        for (PlanSnapshotCodec.ExercisePrescription exercise : decoded.exercises()) {
            if (exercise.name().equals(exerciseName) && !exercise.plannedSets().isEmpty()) {
                Double weight = exercise.plannedSets().get(0).weightKg();
                return weight == null ? Double.NaN : weight;
            }
        }
        return Double.NaN;
    }

    /** 日程 revision（不存在返回 -1）。 */
    static long workoutRevision(String workoutUuid) {
        return queryLong("SELECT revision FROM planned_workout WHERE uuid = ?", workoutUuid);
    }

    /** 插入一条加密照片索引（用于证明上下文不含照片路径）。 */
    static void seedProgressPhoto(String encryptedPath) throws Exception {
        insert("INSERT INTO progress_photo(uuid, photo_date, \"view\", encrypted_path, created_at)"
                + " VALUES (?,?,?,?,?)", java.util.UUID.randomUUID().toString(),
                LocalDate.now().toString(), "FRONT", encryptedPath, java.time.Instant.now().toString());
    }

    /** 通用行数查询。 */
    static long count(String sql, Object... values) {
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(sql)) {
            bind(ps, values);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : -1L;
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 字符串查询；无行返回 null。 */
    static String queryString(String sql, Object... values) {
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(sql)) {
            bind(ps, values);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 长整型查询；无行返回 -1。 */
    static long queryLong(String sql, Object... values) {
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(sql)) {
            bind(ps, values);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : -1L;
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 执行一条写 SQL（测试数据注入）。 */
    static void insert(String sql, Object... values) throws Exception {
        Database.inTransaction(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(sql)) {
                bind(ps, values);
                ps.executeUpdate();
            }
            return null;
        }, "测试数据写入失败");
    }

    /** 审计事件条数（按 action）。 */
    static long auditCount(String action) {
        return count("SELECT COUNT(*) FROM audit_event WHERE action = ?", action);
    }

    /** 业务表行数快照（用于“只读工具不写业务表”断言；不含 audit_event）。 */
    static java.util.Map<String, Long> businessTableCounts() {
        String[] tables = {"training_plan", "training_session", "training_record",
                "training_set", "diet_entry", "diet_favorite", "body_data", "planned_workout",
                "planned_workout_exercise", "recommendation", "action_proposal", "profile",
                "plan_version", "progress_photo", "exercise", "agent_memory"};
        java.util.LinkedHashMap<String, Long> counts = new java.util.LinkedHashMap<>();
        for (String table : tables) {
            counts.put(table, count("SELECT COUNT(*) FROM " + table));
        }
        return counts;
    }

    /** 解析工具结果负载中的 data 对象。 */
    static java.util.Map<String, Object> payloadData(ToolResult result) {
        try {
            java.util.Map<String, Object> payload = util.SimpleJson.asObject(
                    util.SimpleJson.parse(result.payloadJson()));
            return util.SimpleJson.asObject(payload.get("data"));
        } catch (RuntimeException e) {
            throw new IllegalStateException("工具负载不是合法 JSON：" + result.payloadJson(), e);
        }
    }

    /** 解析工具结果负载顶层字段（evidenceRefs/algorithmVersion/dataCompleteness 等）。 */
    static java.util.Map<String, Object> payload(ToolResult result) {
        return util.SimpleJson.asObject(util.SimpleJson.parse(result.payloadJson()));
    }

    private static void bind(PreparedStatement ps, Object... values) throws SQLException {
        for (int i = 0; i < values.length; i++) {
            ps.setObject(i + 1, values[i]);
        }
    }

    /** 可脚本化运行时：用于取消/预算/提案事件的确定性测试。 */
    static final class ScriptedRuntime implements AgentRuntime, ToolBindable {

        /** 脚本：START 已发出后执行，可调用 executor 并发任意事件。 */
        @FunctionalInterface
        interface Script {
            void run(String sessionId, Consumer<AgentEvent> sink, ToolExecutor executor);
        }

        private final Script script;
        private final List<String> cancelledSessions = new ArrayList<>();
        private ToolExecutor executor;
        private boolean available = true;

        ScriptedRuntime(Script script) {
            this.script = script;
        }

        @Override
        public void bindToolExecutor(ToolExecutor toolExecutor) {
            this.executor = toolExecutor;
        }

        @Override
        public void start(AgentRequest request, Consumer<AgentEvent> sink) {
            sink.accept(AgentEvent.of(request.sessionId(), AgentEvent.Type.START, "scripted-start"));
            if (script != null) {
                script.run(request.sessionId(), sink, executor);
            } else {
                sink.accept(AgentEvent.of(request.sessionId(), AgentEvent.Type.DONE, "scripted-done"));
            }
        }

        @Override
        public void cancel(String sessionId) {
            cancelledSessions.add(sessionId);
        }

        @Override
        public boolean available() {
            return available;
        }

        @Override
        public String name() {
            return "SCRIPTED";
        }

        List<String> cancelledSessions() {
            return List.copyOf(cancelledSessions);
        }

        void setAvailable(boolean available) {
            this.available = available;
        }
    }
}
