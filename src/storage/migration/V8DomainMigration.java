package storage.migration;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * v8 领域迁移（M2 DB-01）：稳定 ID、档案、计划版本快照、周期/日程扩展、推荐/提案/审计表。
 *
 * <p>具体内容：</p>
 * <ul>
 *   <li>{@code profile} 表与默认档案（固定 UUID，幂等 seed）；</li>
 *   <li>training_plan / training_session / training_set / diet_entry / body_data / template
 *       增加 uuid 并回填随机 UUID，加部分唯一索引（NULL 不受限，兼容未接线的新行）；</li>
 *   <li>training_plan / training_session / diet_entry / body_data / planned_workout
 *       增加 profile_id 并回填默认档案；</li>
 *   <li>{@code plan_version}：为每个已有计划生成 v1 快照（不可变，版本号写在 JSON 内）；</li>
 *   <li>{@code cycle}；{@code planned_workout} 增加 uuid/profile_id/plan_version_id/
 *       prescription_json/state/revision（旧行保持 null 快照，读取按旧字段兜底）；</li>
 *   <li>{@code recommendation} / {@code action_proposal} / {@code audit_event} / {@code migration_log}；</li>
 *   <li>planned_workout 的 uuid 触发器：旧 service 直接 INSERT 时也不产生 NULL uuid。</li>
 * </ul>
 *
 * <p>迁移只使用 CREATE IF NOT EXISTS / 回填缺失值，可重复执行（MigrationRunner 会先在复制库演练）。
 * 未知值保持 NULL，不伪造 0 或空串。</p>
 */
public final class V8DomainMigration implements Migration {

    /** 迁移版本号。 */
    public static final int VERSION = 8;
    /** 迁移名称（写入 migration_log）。 */
    public static final String NAME = "v8-domain";

    /** 迁移生成的旧计划快照 reason，标明来源不是用户发布。 */
    static final String LEGACY_SNAPSHOT_REASON = "MIGRATION_V8_BACKFILL";

    private static final String DEFAULT_PROFILE_ID = storage.Database.DEFAULT_PROFILE_ID;

    /** SQL 单引号字符码；避免在源码里散落转义字面量。 */
    private static final char SINGLE_QUOTE = (char) 39;

    private static final String PROFILE_DEFAULT_SQL =
            "TEXT NOT NULL DEFAULT " + quoted(DEFAULT_PROFILE_ID);
    private static final String PLANNED_STATE_DEFAULT_SQL =
            "TEXT NOT NULL DEFAULT " + quoted("PLANNED");

    /** 需要回填稳定 UUID 的表。 */
    private static final List<String> UUID_TABLES = List.of(
            "training_plan", "training_session", "training_set", "diet_entry", "body_data",
            "template", "planned_workout");

    /** 需要回填默认档案的表。 */
    private static final List<String> PROFILE_ID_TABLES = List.of(
            "training_plan", "training_session", "diet_entry", "body_data", "planned_workout");

    /**
     * v8 索引（部分唯一索引 + 常用查询索引）。
     *
     * <p>公开给 {@code storage.Database} 复用，避免两份索引清单漂移。</p>
     */
    public static void createIndexes(Connection connection) throws SQLException {
        List<String> statements = List.of(
                "CREATE UNIQUE INDEX IF NOT EXISTS ux_training_plan_uuid"
                        + " ON training_plan(uuid) WHERE uuid IS NOT NULL",
                "CREATE UNIQUE INDEX IF NOT EXISTS ux_training_session_uuid"
                        + " ON training_session(uuid) WHERE uuid IS NOT NULL",
                "CREATE UNIQUE INDEX IF NOT EXISTS ux_training_set_uuid"
                        + " ON training_set(uuid) WHERE uuid IS NOT NULL",
                "CREATE UNIQUE INDEX IF NOT EXISTS ux_diet_entry_uuid"
                        + " ON diet_entry(uuid) WHERE uuid IS NOT NULL",
                "CREATE UNIQUE INDEX IF NOT EXISTS ux_body_data_uuid"
                        + " ON body_data(uuid) WHERE uuid IS NOT NULL",
                "CREATE UNIQUE INDEX IF NOT EXISTS ux_template_uuid"
                        + " ON template(uuid) WHERE uuid IS NOT NULL",
                "CREATE UNIQUE INDEX IF NOT EXISTS ux_planned_workout_uuid"
                        + " ON planned_workout(uuid) WHERE uuid IS NOT NULL",
                "CREATE INDEX IF NOT EXISTS idx_cycle_plan_uuid ON cycle(plan_uuid)",
                "CREATE INDEX IF NOT EXISTS idx_recommendation_profile_status"
                        + " ON recommendation(profile_id, status)",
                "CREATE INDEX IF NOT EXISTS idx_action_proposal_profile_state"
                        + " ON action_proposal(profile_id, state)",
                "CREATE INDEX IF NOT EXISTS idx_audit_event_at ON audit_event(at)",
                "CREATE INDEX IF NOT EXISTS idx_session_profile_date"
                        + " ON training_session(profile_id, training_date)",
                "CREATE INDEX IF NOT EXISTS idx_diet_profile_date"
                        + " ON diet_entry(profile_id, entry_date)",
                "CREATE INDEX IF NOT EXISTS idx_body_profile_date"
                        + " ON body_data(profile_id, date)",
                "CREATE INDEX IF NOT EXISTS idx_planned_workout_profile_date"
                        + " ON planned_workout(profile_id, workout_date)");
        try (Statement statement = connection.createStatement()) {
            for (String sql : statements) {
                statement.execute(sql);
            }
        }
    }

    @Override
    public int version() {
        return VERSION;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public void apply(Connection connection) throws SQLException {
        ensureBaseTables(connection);
        ensureColumns(connection);
        seedDefaultProfile(connection);
        backfillUuids(connection);
        backfillProfileIds(connection);
        createPlanVersionSnapshots(connection);
        createIndexes(connection);
        createPlannedWorkoutUuidTrigger(connection);
    }

    private static void ensureBaseTables(Connection connection) throws SQLException {
        List<String> statements = List.of(
                """
                CREATE TABLE IF NOT EXISTS profile (
                    id TEXT PRIMARY KEY,
                    created_at TIMESTAMP,
                    timezone TEXT,
                    locale TEXT,
                    units TEXT,
                    experience TEXT,
                    equipment_json TEXT,
                    preferences_json TEXT
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS plan_version (
                    id TEXT PRIMARY KEY,
                    plan_id INTEGER,
                    plan_uuid TEXT,
                    version INTEGER NOT NULL,
                    created_at TIMESTAMP,
                    reason TEXT,
                    parent_version_id TEXT,
                    snapshot_json TEXT NOT NULL,
                    published INTEGER NOT NULL DEFAULT 1,
                    UNIQUE(plan_uuid, version)
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS cycle (
                    id TEXT PRIMARY KEY,
                    plan_uuid TEXT,
                    plan_version_id TEXT,
                    name TEXT,
                    weeks INTEGER,
                    start_date DATE,
                    focus TEXT,
                    status TEXT,
                    created_at TIMESTAMP
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS recommendation (
                    id TEXT PRIMARY KEY,
                    profile_id TEXT,
                    type TEXT,
                    decision TEXT,
                    payload_json TEXT NOT NULL,
                    evidence_json TEXT,
                    algorithm_version TEXT,
                    confidence TEXT,
                    status TEXT NOT NULL,
                    created_at TIMESTAMP,
                    expires_at TIMESTAMP,
                    proposal_id TEXT
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS action_proposal (
                    id TEXT PRIMARY KEY,
                    profile_id TEXT,
                    kind TEXT,
                    payload_json TEXT NOT NULL,
                    payload_hash TEXT NOT NULL,
                    expected_revision INTEGER,
                    state TEXT NOT NULL,
                    created_at TIMESTAMP,
                    resolved_at TIMESTAMP,
                    applied_entity TEXT,
                    applied_entity_id TEXT,
                    undo_ref TEXT
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS audit_event (
                    id TEXT PRIMARY KEY,
                    at TEXT NOT NULL,
                    actor TEXT,
                    action TEXT NOT NULL,
                    entity TEXT,
                    entity_id TEXT,
                    before_json TEXT,
                    after_json TEXT,
                    proposal_id TEXT,
                    request_id TEXT
                )
                """,
                MigrationRunner.CREATE_MIGRATION_LOG_SQL);
        try (Statement statement = connection.createStatement()) {
            for (String sql : statements) {
                statement.execute(sql);
            }
        }
    }

    private static void ensureColumns(Connection connection) throws SQLException {
        addColumnIfMissing(connection, "training_plan", "uuid", "TEXT");
        addColumnIfMissing(connection, "training_plan", "profile_id", PROFILE_DEFAULT_SQL);
        addColumnIfMissing(connection, "training_session", "uuid", "TEXT");
        addColumnIfMissing(connection, "training_session", "profile_id", PROFILE_DEFAULT_SQL);
        addColumnIfMissing(connection, "training_set", "uuid", "TEXT");
        addColumnIfMissing(connection, "diet_entry", "uuid", "TEXT");
        addColumnIfMissing(connection, "diet_entry", "profile_id", PROFILE_DEFAULT_SQL);
        addColumnIfMissing(connection, "body_data", "uuid", "TEXT");
        addColumnIfMissing(connection, "body_data", "profile_id", PROFILE_DEFAULT_SQL);
        addColumnIfMissing(connection, "template", "uuid", "TEXT");
        addColumnIfMissing(connection, "planned_workout", "uuid", "TEXT");
        addColumnIfMissing(connection, "planned_workout", "profile_id", PROFILE_DEFAULT_SQL);
        addColumnIfMissing(connection, "planned_workout", "plan_version_id", "TEXT");
        addColumnIfMissing(connection, "planned_workout", "prescription_json", "TEXT");
        addColumnIfMissing(connection, "planned_workout", "state", PLANNED_STATE_DEFAULT_SQL);
        addColumnIfMissing(connection, "planned_workout", "revision", "INTEGER NOT NULL DEFAULT 1");
    }

    /** 幂等加列：列已存在时跳过（createSchema 与迁移交叉执行的安全网）。 */
    private static void addColumnIfMissing(Connection connection, String table, String column,
                                           String definition) throws SQLException {
        if (MigrationVerifier.columnExists(connection, table, column)) {
            return;
        }
        try (Statement statement = connection.createStatement()) {
            statement.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
        }
    }

    /** 默认档案：固定 UUID，幂等插入；未知字段保持 NULL，不伪造时区/单位。 */
    private static void seedDefaultProfile(Connection connection) throws SQLException {
        try (PreparedStatement insert = connection.prepareStatement(
                "INSERT OR IGNORE INTO profile (id, created_at) VALUES (?, CURRENT_TIMESTAMP)")) {
            insert.setString(1, DEFAULT_PROFILE_ID);
            insert.executeUpdate();
        }
    }

    private static void backfillUuids(Connection connection) throws SQLException {
        for (String table : UUID_TABLES) {
            backfillUuid(connection, table);
        }
    }

    private static void backfillUuid(Connection connection, String table) throws SQLException {
        List<Long> ids = new ArrayList<>();
        String selectSql = "SELECT id FROM " + table + " WHERE uuid IS NULL OR trim(uuid) = " + quoted("");
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(selectSql)) {
            while (rs.next()) {
                ids.add(rs.getLong(1));
            }
        }
        if (ids.isEmpty()) {
            return;
        }
        try (PreparedStatement update = connection.prepareStatement(
                "UPDATE " + table + " SET uuid = ? WHERE id = ?")) {
            for (Long id : ids) {
                update.setString(1, UUID.randomUUID().toString());
                update.setLong(2, id);
                update.addBatch();
            }
            update.executeBatch();
        }
    }

    private static void backfillProfileIds(Connection connection) throws SQLException {
        for (String table : PROFILE_ID_TABLES) {
            try (PreparedStatement update = connection.prepareStatement("UPDATE " + table
                    + " SET profile_id = ? WHERE profile_id IS NULL OR profile_id = ?")) {
                update.setString(1, DEFAULT_PROFILE_ID);
                update.setString(2, "");
                update.executeUpdate();
            }
        }
    }

    /** 为每个已有计划生成 v1 快照；已有 v1 的计划跳过（幂等）。 */
    private static void createPlanVersionSnapshots(Connection connection) throws SQLException {
        List<PlanRow> plans = new ArrayList<>();
        String selectSql = "SELECT p.id, p.uuid, p.name FROM training_plan p"
                + " WHERE p.uuid IS NOT NULL AND NOT EXISTS"
                + " (SELECT 1 FROM plan_version v WHERE v.plan_uuid = p.uuid AND v.version = 1)"
                + " ORDER BY p.id";
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(selectSql)) {
            while (rs.next()) {
                plans.add(new PlanRow(rs.getLong(1), rs.getString(2), rs.getString(3)));
            }
        }
        if (plans.isEmpty()) {
            return;
        }
        String insertSql = "INSERT INTO plan_version (id, plan_id, plan_uuid, version, created_at,"
                + " reason, parent_version_id, snapshot_json, published)"
                + " VALUES (?, ?, ?, 1, CURRENT_TIMESTAMP, ?, NULL, ?, 1)";
        try (PreparedStatement insert = connection.prepareStatement(insertSql)) {
            for (PlanRow plan : plans) {
                insert.setString(1, UUID.randomUUID().toString());
                insert.setLong(2, plan.id());
                insert.setString(3, plan.uuid());
                insert.setString(4, LEGACY_SNAPSHOT_REASON);
                insert.setString(5, buildSnapshot(connection, plan.id(), plan.name()));
                insert.addBatch();
            }
            insert.executeBatch();
        }
    }

    /**
     * 拼装旧计划的 v1 快照 JSON。
     *
     * <p>结构（{@link util.SimpleJson} 可解析）：
     * {@code {version, name, exercises:[{name, muscleGroup, exerciseType,
     * plannedSets:[{weight, reps, rpe, rir, restSeconds, warmup, failed}]}]}}。</p>
     */
    private static String buildSnapshot(Connection connection, long planId, String planName)
            throws SQLException {
        Map<String, List<SetSnapshot>> plannedSets = new LinkedHashMap<>();
        String setSql = "SELECT exercise_name, weight, reps, warmup, rpe, rir, rest_seconds, failed"
                + " FROM plan_set WHERE plan_id = ? ORDER BY exercise_name, set_order";
        try (PreparedStatement statement = connection.prepareStatement(setSql)) {
            statement.setLong(1, planId);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    double rpe = rs.getDouble("rpe");
                    Double rpeValue = rs.wasNull() ? null : rpe;
                    double rir = rs.getDouble("rir");
                    Double rirValue = rs.wasNull() ? null : rir;
                    SetSnapshot snapshot = new SetSnapshot(rs.getDouble("weight"), rs.getInt("reps"),
                            rpeValue, rirValue, rs.getInt("rest_seconds"),
                            rs.getInt("warmup") != 0, rs.getInt("failed") != 0);
                    plannedSets.computeIfAbsent(rs.getString("exercise_name"), key -> new ArrayList<>())
                            .add(snapshot);
                }
            }
        }
        JsonWriter json = new JsonWriter();
        json.beginObject();
        json.name("version").value(1);
        json.name("name").value(planName);
        json.name("exercises").beginArray();
        String exerciseSql = "SELECT name, muscle_group, exercise_type FROM plan_exercise"
                + " WHERE plan_id = ? ORDER BY sort_order";
        try (PreparedStatement statement = connection.prepareStatement(exerciseSql)) {
            statement.setLong(1, planId);
            try (ResultSet rs = statement.executeQuery()) {
                while (rs.next()) {
                    String exerciseName = rs.getString("name");
                    json.beginObject();
                    json.name("name").value(exerciseName);
                    json.name("muscleGroup").value(rs.getString("muscle_group"));
                    json.name("exerciseType").value(rs.getString("exercise_type"));
                    json.name("plannedSets").beginArray();
                    for (SetSnapshot set : plannedSets.getOrDefault(exerciseName, List.of())) {
                        json.beginObject();
                        json.name("weight").value(set.weight());
                        json.name("reps").value(set.reps());
                        json.name("rpe").value(set.rpe());
                        json.name("rir").value(set.rir());
                        json.name("restSeconds").value(set.restSeconds());
                        json.name("warmup").value(set.warmup());
                        json.name("failed").value(set.failed());
                        json.endObject();
                    }
                    json.endArray();
                    json.endObject();
                }
            }
        }
        json.endArray();
        json.endObject();
        return json.finish();
    }

    /**
     * planned_workout.uuid 触发器：旧 service 直接 INSERT（不带 uuid 列）时自动补 UUID。
     *
     * <p>SQLite 不允许给 ADD COLUMN 写非常量默认值，因此用 AFTER INSERT 触发器补齐；
     * uid 采用 v4 形状（版本位 4、变体位 8/9/a/b）。</p>
     */
    private static void createPlannedWorkoutUuidTrigger(Connection connection) throws SQLException {
        String sql = """
                CREATE TRIGGER IF NOT EXISTS trg_planned_workout_uuid
                AFTER INSERT ON planned_workout
                FOR EACH ROW
                WHEN NEW.uuid IS NULL
                BEGIN
                    UPDATE planned_workout
                       SET uuid = lower(hex(randomblob(4))) || '-' || lower(hex(randomblob(2))) || '-4'
                               || substr(lower(hex(randomblob(2))), 2) || '-'
                               || substr('89ab', 1 + (random() & 3), 1)
                               || substr(lower(hex(randomblob(2))), 2) || '-'
                               || lower(hex(randomblob(6)))
                     WHERE id = NEW.id;
                END
                """;
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    /** 返回 SQL 字符串字面量（单引号包裹）；仅用于固定常量，不拼接用户输入。 */
    private static String quoted(String value) {
        return SINGLE_QUOTE + value + SINGLE_QUOTE;
    }

    /** 计划行（迁移内部使用）。 */
    private record PlanRow(long id, String uuid, String name) {
    }

    /** 计划组快照（迁移内部使用，可为空的 RPE/RIR 保持 null）。 */
    private record SetSnapshot(double weight, int reps, Double rpe, Double rir,
                               int restSeconds, boolean warmup, boolean failed) {
    }
}
