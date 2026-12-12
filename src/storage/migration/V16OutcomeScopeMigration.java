package storage.migration;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * v16：结果评价的指标范围快照。
 *
 * <p>决策事件记录当时的 metric_scope，结果评价记录 expected_scope；到期评估只读快照，
 * 不再使用“当前目标”的动作范围。旧 v15 行 scope 为空，读取层回退到目标范围并标注 legacy。</p>
 */
public final class V16OutcomeScopeMigration implements Migration, MigrationDetails {

    public static final int VERSION = 16;
    public static final String NAME = "v16-adaptive-outcome-scope";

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
        if (!MigrationVerifier.columnExists(connection, "decision_event", "metric_scope")) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("ALTER TABLE decision_event ADD COLUMN metric_scope TEXT NOT NULL DEFAULT ''");
            }
        }
        if (!MigrationVerifier.columnExists(connection, "outcome_evaluation", "expected_scope")) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("ALTER TABLE outcome_evaluation ADD COLUMN expected_scope TEXT NOT NULL DEFAULT ''");
            }
        }
    }

    @Override
    public Map<String, Long> reportCounts(Connection connection) throws SQLException {
        Map<String, Long> counts = new LinkedHashMap<>();
        counts.put("decisionEvents", MigrationVerifier.count(connection,
                "SELECT COUNT(*) FROM decision_event"));
        counts.put("outcomes", MigrationVerifier.count(connection,
                "SELECT COUNT(*) FROM outcome_evaluation"));
        return counts;
    }
}
