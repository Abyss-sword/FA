package storage.migration;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;

/** v18：干预执行时间分解与手动观测来源。 */
public final class V18OutcomeExecutionTimesMigration implements Migration, MigrationDetails {

    public static final int VERSION = 18;
    public static final String NAME = "v18-outcome-execution-times";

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
        add(connection, "outcome_evaluation", "decision_at", "TEXT NOT NULL DEFAULT ''");
        add(connection, "outcome_evaluation", "applied_at", "TEXT NOT NULL DEFAULT ''");
        add(connection, "outcome_evaluation", "executed_at", "TEXT NOT NULL DEFAULT ''");
        add(connection, "outcome_evaluation", "observation_source", "TEXT NOT NULL DEFAULT 'AUTOMATIC'");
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
        counts.put("outcomes", MigrationVerifier.count(connection,
                "SELECT COUNT(*) FROM outcome_evaluation"));
        counts.put("outcomesWithExecutedAt", MigrationVerifier.count(connection,
                "SELECT COUNT(*) FROM outcome_evaluation WHERE executed_at <> ''"));
        return counts;
    }
}
