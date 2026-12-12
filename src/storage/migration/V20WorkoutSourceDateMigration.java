package storage.migration;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * v20：区分计划日期与实际训练日期。
 *
 * <p>training_session.training_date 始终是实际训练日期；来源日程的计划日期单独存
 * source_planned_date，供重载/同步/结果评价核对延迟执行，不用当前日程回填历史。</p>
 */
public final class V20WorkoutSourceDateMigration implements Migration, MigrationDetails {

    public static final int VERSION = 20;
    public static final String NAME = "v20-workout-source-date";
    public static final String COLUMN = "source_planned_date";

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
        if (!MigrationVerifier.columnExists(connection, "training_session", COLUMN)) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("ALTER TABLE training_session ADD COLUMN " + COLUMN + " TEXT");
            }
        }
        try (Statement statement = connection.createStatement()) {
            statement.execute("CREATE INDEX IF NOT EXISTS idx_training_session_source_uuid"
                    + " ON training_session(source_workout_uuid, source_prescription_revision)");
            statement.execute("CREATE INDEX IF NOT EXISTS idx_training_session_plan_date"
                    + " ON training_session(plan_id, training_date, id)");
        }
        rebuildPlannedWorkoutWithoutDateUnique(connection);
    }

    /**
     * v7 基线表上有 {@code UNIQUE(plan_name, workout_date)}，导致同一天第二条日程无法写入。
     * SQLite 不能直接删除表级 UNIQUE，只能重建父/子表；保留 id/全部列/自动 UUID 触发器。
     */
    private static void rebuildPlannedWorkoutWithoutDateUnique(Connection connection) throws SQLException {
        if (!MigrationVerifier.tableExists(connection, "planned_workout")) {
            return;
        }
        if (MigrationVerifier.columnExists(connection, "planned_workout", "uuid")
                && !hasPlanDateUnique(connection)) {
            return;
        }
        try (Statement statement = connection.createStatement()) {
            statement.execute("ALTER TABLE planned_workout RENAME TO planned_workout_v19bak");
            statement.execute("ALTER TABLE planned_workout_exercise RENAME TO planned_workout_exercise_v19bak");
            statement.execute("""
                    CREATE TABLE planned_workout (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        plan_name TEXT NOT NULL,
                        workout_date DATE NOT NULL,
                        name TEXT NOT NULL DEFAULT '',
                        focus TEXT,
                        uuid TEXT,
                        profile_id TEXT NOT NULL DEFAULT '00000000-0000-0000-0000-000000000001',
                        plan_version_id TEXT,
                        prescription_json TEXT,
                        state TEXT NOT NULL DEFAULT 'PLANNED',
                        revision INTEGER NOT NULL DEFAULT 1
                    )
                    """);
            statement.execute("""
                    CREATE TABLE planned_workout_exercise (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        workout_id INTEGER NOT NULL,
                        sort_order INTEGER NOT NULL,
                        name TEXT NOT NULL,
                        sets INTEGER NOT NULL,
                        reps INTEGER NOT NULL,
                        rpe REAL,
                        weight REAL,
                        FOREIGN KEY (workout_id) REFERENCES planned_workout(id) ON DELETE CASCADE
                    )
                    """);
            statement.execute("""
                    INSERT INTO planned_workout
                        (id, plan_name, workout_date, name, focus, uuid, profile_id,
                         plan_version_id, prescription_json, state, revision)
                    SELECT id, plan_name, workout_date, name, focus, uuid, profile_id,
                           plan_version_id, prescription_json, state, revision
                    FROM planned_workout_v19bak
                    """);
            statement.execute("""
                    INSERT INTO planned_workout_exercise
                        (id, workout_id, sort_order, name, sets, reps, rpe, weight)
                    SELECT id, workout_id, sort_order, name, sets, reps, rpe, weight
                    FROM planned_workout_exercise_v19bak
                    """);
            statement.execute("DROP TABLE planned_workout_exercise_v19bak");
            statement.execute("DROP TABLE planned_workout_v19bak");
            statement.execute("CREATE UNIQUE INDEX IF NOT EXISTS ux_planned_workout_uuid"
                    + " ON planned_workout(uuid) WHERE uuid IS NOT NULL");
            statement.execute("CREATE INDEX IF NOT EXISTS idx_planned_workout_profile_date"
                    + " ON planned_workout(profile_id, workout_date)");
            statement.execute("CREATE INDEX IF NOT EXISTS idx_planned_plan_date"
                    + " ON planned_workout(plan_name, workout_date)");
            statement.execute("CREATE INDEX IF NOT EXISTS idx_planned_ex_workout"
                    + " ON planned_workout_exercise(workout_id, sort_order)");
            statement.execute("""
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
                    """);
        }
    }

    /** 检查 v7 基线的表级 UNIQUE 是否仍存在（通过 SQL 文本判断，避免依赖 sqlite_master 格式）。 */
    private static boolean hasPlanDateUnique(Connection connection) throws SQLException {
        try (java.sql.PreparedStatement ps = connection.prepareStatement(
                "SELECT sql FROM sqlite_master WHERE type='table' AND name='planned_workout'")) {
            try (java.sql.ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return false;
                }
                String sql = rs.getString(1);
                return sql != null && sql.replaceAll("\\s+", "")
                        .toUpperCase(java.util.Locale.ROOT)
                        .contains("UNIQUE(PLAN_NAME,WORKOUT_DATE)");
            }
        }
    }

    @Override
    public Map<String, Long> reportCounts(Connection connection) throws SQLException {
        Map<String, Long> counts = new LinkedHashMap<>();
        counts.put("sessionsWithPlannedDate", MigrationVerifier.count(connection,
                "SELECT COUNT(*) FROM training_session WHERE source_planned_date IS NOT NULL"
                        + " AND source_planned_date <> ''"));
        counts.put("sessionsWithStableSource", MigrationVerifier.count(connection,
                "SELECT COUNT(*) FROM training_session WHERE source_workout_uuid IS NOT NULL"
                        + " AND source_workout_uuid <> ''"));
        return counts;
    }
}