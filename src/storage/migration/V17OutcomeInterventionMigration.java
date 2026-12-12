package storage.migration;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * v17：结果评价区分“本次干预改善”与“目标达成”。
 *
 * <p>intervention_delta 是相对基线的干预方向变化，goal_achievement 是独立的目标状态；
 * 旧行没有分解，默认 NULL/UNKNOWN，读取层不能把目标达成当作干预有效。</p>
 */
public final class V17OutcomeInterventionMigration implements Migration, MigrationDetails {

    public static final int VERSION = 17;
    public static final String NAME = "v17-outcome-intervention-split";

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
        if (!MigrationVerifier.columnExists(connection, "outcome_evaluation", "intervention_delta")) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("ALTER TABLE outcome_evaluation ADD COLUMN intervention_delta REAL");
            }
        }
        if (!MigrationVerifier.columnExists(connection, "outcome_evaluation", "goal_achievement")) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("ALTER TABLE outcome_evaluation ADD COLUMN goal_achievement TEXT NOT NULL DEFAULT 'UNKNOWN'");
            }
        }
    }

    @Override
    public Map<String, Long> reportCounts(Connection connection) throws SQLException {
        Map<String, Long> counts = new LinkedHashMap<>();
        counts.put("outcomes", MigrationVerifier.count(connection,
                "SELECT COUNT(*) FROM outcome_evaluation"));
        counts.put("outcomesWithInterventionDelta", MigrationVerifier.count(connection,
                "SELECT COUNT(*) FROM outcome_evaluation WHERE intervention_delta IS NOT NULL"));
        return counts;
    }
}
