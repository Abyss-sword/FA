package storage.migration;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;

/** v19：训练会话稳定来源关联、提案应用时处方快照、执行宽限截止。 */
public final class V19StableExecutionLinkMigration implements Migration, MigrationDetails {

    public static final int VERSION = 19;
    public static final String NAME = "v19-stable-execution-link";
    public static final String SNAPSHOT_TABLE = "adaptive_prescription_snapshot";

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
        add(connection, "training_session", "source_workout_uuid", "TEXT");
        add(connection, "training_session", "source_prescription_revision",
                "INTEGER NOT NULL DEFAULT 0");
        add(connection, "outcome_evaluation", "execution_deadline", "TEXT NOT NULL DEFAULT ''");
        try (Statement statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS adaptive_prescription_snapshot (
                        id TEXT PRIMARY KEY,
                        decision_id TEXT NOT NULL UNIQUE,
                        proposal_id TEXT,
                        workout_uuid TEXT NOT NULL,
                        workout_date TEXT NOT NULL,
                        workout_revision INTEGER NOT NULL,
                        exercise_name TEXT NOT NULL,
                        exercise_id TEXT NOT NULL DEFAULT '',
                        target_weight_kg REAL NOT NULL,
                        planned_sets INTEGER NOT NULL,
                        target_reps_min INTEGER NOT NULL,
                        target_reps_max INTEGER NOT NULL,
                        created_at TEXT NOT NULL,
                        payload_json TEXT NOT NULL
                    )
                    """);
            statement.execute("CREATE INDEX IF NOT EXISTS ix_adaptive_prescription_snapshot_workout"
                    + " ON adaptive_prescription_snapshot(workout_uuid)");
        }
    }

    private static void add(Connection connection, String table, String column, String definition)
            throws SQLException {
        if (!MigrationVerifier.columnExists(connection, table, column)) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
            }
        }
    }

    @Override
    public Map<String, Long> reportCounts(Connection connection) throws SQLException {
        Map<String, Long> counts = new LinkedHashMap<>();
        counts.put("sessionsWithStableSource", MigrationVerifier.count(connection,
                "SELECT COUNT(*) FROM training_session WHERE source_workout_uuid IS NOT NULL"
                        + " AND source_workout_uuid <> ''"));
        counts.put("prescriptionSnapshots", MigrationVerifier.count(connection,
                "SELECT COUNT(*) FROM adaptive_prescription_snapshot"));
        return counts;
    }
}
