package storage.migration;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * v13：3.3-B 自适应闭环最小持久化 + 训练记录稳定 UUID + 数据集快照缓存元数据。
 *
 * <p>只新增表/列/索引，不改旧业务字段；自适应表只存状态与审计，不自动执行训练计划。</p>
 */
public final class V13AdaptiveMigration implements Migration, MigrationDetails {

    public static final int VERSION = 13;
    public static final String NAME = "v13-adaptive-loop-and-record-uuid";

    public static final String GOAL_TABLE = "adaptive_goal";
    public static final String BASELINE_TABLE = "personal_baseline";
    public static final String DECISION_TABLE = "decision_event";
    public static final String OUTCOME_TABLE = "outcome_evaluation";
    public static final String POLICY_TABLE = "adaptive_policy";
    public static final String SNAPSHOT_TABLE = "analysis_dataset_snapshot";

    public static final String INDEX_RECORD_UUID = "idx_training_record_uuid";
    public static final String INDEX_GOAL_PROFILE = "idx_adaptive_goal_profile_state";
    public static final String INDEX_BASELINE_LOOKUP = "idx_personal_baseline_lookup";
    public static final String INDEX_DECISION_GOAL = "idx_decision_event_goal_created";
    public static final String INDEX_OUTCOME_DECISION = "idx_outcome_evaluation_decision";
    public static final String INDEX_POLICY_GOAL = "idx_adaptive_policy_goal_type";

    private static final List<String> TABLES = List.of(
            GOAL_TABLE, BASELINE_TABLE, DECISION_TABLE, OUTCOME_TABLE, POLICY_TABLE, SNAPSHOT_TABLE);

    private static final String CREATE_GOAL_SQL = """
            CREATE TABLE IF NOT EXISTS adaptive_goal (
                id TEXT PRIMARY KEY,
                profile_id TEXT NOT NULL,
                goal_type TEXT NOT NULL,
                target_metric_id TEXT NOT NULL,
                target_direction TEXT NOT NULL,
                target_scope TEXT NOT NULL DEFAULT '',
                target_value REAL,
                horizon_weeks INTEGER NOT NULL DEFAULT 8,
                constraints_json TEXT NOT NULL DEFAULT '{}',
                priority INTEGER NOT NULL DEFAULT 1,
                confidence TEXT,
                state TEXT NOT NULL DEFAULT 'ACTIVE',
                revision INTEGER NOT NULL DEFAULT 1,
                created_at TEXT NOT NULL,
                updated_at TEXT NOT NULL
            )
            """;

    private static final String CREATE_BASELINE_SQL = """
            CREATE TABLE IF NOT EXISTS personal_baseline (
                id TEXT PRIMARY KEY,
                profile_id TEXT NOT NULL,
                exercise_id TEXT,
                metric_id TEXT NOT NULL,
                value REAL,
                unit TEXT NOT NULL DEFAULT '',
                window_start TEXT,
                window_end TEXT,
                sample_count INTEGER NOT NULL DEFAULT 0,
                effective_set_count INTEGER NOT NULL DEFAULT 0,
                method TEXT NOT NULL DEFAULT '',
                algorithm_version TEXT NOT NULL DEFAULT '',
                completeness TEXT NOT NULL DEFAULT 'INSUFFICIENT',
                limitations_json TEXT NOT NULL DEFAULT '[]',
                valid_until TEXT,
                source_evidence_json TEXT NOT NULL DEFAULT '[]',
                created_at TEXT NOT NULL
            )
            """;

    private static final String CREATE_DECISION_SQL = """
            CREATE TABLE IF NOT EXISTS decision_event (
                id TEXT PRIMARY KEY,
                profile_id TEXT NOT NULL,
                goal_id TEXT,
                baseline_id TEXT,
                finding_ids_json TEXT NOT NULL DEFAULT '[]',
                action TEXT NOT NULL,
                proposed_change_json TEXT NOT NULL DEFAULT '{}',
                reason_codes_json TEXT NOT NULL DEFAULT '[]',
                policy_version TEXT NOT NULL DEFAULT '',
                algorithm_version TEXT NOT NULL DEFAULT '',
                actor TEXT NOT NULL DEFAULT 'SYSTEM',
                before_revision INTEGER,
                after_revision INTEGER,
                created_at TEXT NOT NULL
            )
            """;

    private static final String CREATE_OUTCOME_SQL = """
            CREATE TABLE IF NOT EXISTS outcome_evaluation (
                id TEXT PRIMARY KEY,
                profile_id TEXT NOT NULL,
                decision_id TEXT NOT NULL,
                goal_id TEXT,
                expected_metric TEXT NOT NULL,
                expected_direction TEXT NOT NULL,
                expected_magnitude REAL,
                follow_up_start TEXT,
                follow_up_end TEXT,
                observed_value REAL,
                observed_at TEXT,
                status TEXT NOT NULL DEFAULT 'PENDING',
                confounders_json TEXT NOT NULL DEFAULT '[]',
                completeness TEXT NOT NULL DEFAULT 'INSUFFICIENT',
                conclusion TEXT NOT NULL DEFAULT '',
                limitations_json TEXT NOT NULL DEFAULT '[]',
                created_at TEXT NOT NULL
            )
            """;

    private static final String CREATE_POLICY_SQL = """
            CREATE TABLE IF NOT EXISTS adaptive_policy (
                id TEXT PRIMARY KEY,
                profile_id TEXT NOT NULL,
                version TEXT NOT NULL,
                goal_type TEXT NOT NULL,
                allowed_actions_json TEXT NOT NULL DEFAULT '[]',
                guardrails_json TEXT NOT NULL DEFAULT '{}',
                max_change_per_cycle REAL NOT NULL DEFAULT 0,
                min_cooldown_days INTEGER NOT NULL DEFAULT 7,
                required_confidence TEXT NOT NULL DEFAULT 'STEADY',
                enabled INTEGER NOT NULL DEFAULT 1,
                created_at TEXT NOT NULL
            )
            """;

    private static final String CREATE_SNAPSHOT_SQL = """
            CREATE TABLE IF NOT EXISTS analysis_dataset_snapshot (
                plan_name TEXT NOT NULL,
                plan_uuid TEXT NOT NULL DEFAULT '',
                dataset_version TEXT NOT NULL,
                signature TEXT NOT NULL,
                counts_json TEXT NOT NULL DEFAULT '{}',
                metrics_json TEXT NOT NULL DEFAULT '[]',
                updated_at TEXT NOT NULL,
                PRIMARY KEY (plan_name, plan_uuid)
            )
            """;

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
        if (!MigrationVerifier.columnExists(connection, "training_record", "uuid")) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("ALTER TABLE training_record ADD COLUMN uuid TEXT");
            }
        }
        try (Statement statement = connection.createStatement()) {
            statement.execute("CREATE UNIQUE INDEX IF NOT EXISTS " + INDEX_RECORD_UUID
                    + " ON training_record(uuid) WHERE uuid IS NOT NULL");
            statement.execute(CREATE_GOAL_SQL);
            statement.execute(CREATE_BASELINE_SQL);
            statement.execute(CREATE_DECISION_SQL);
            statement.execute(CREATE_OUTCOME_SQL);
            statement.execute(CREATE_POLICY_SQL);
            statement.execute(CREATE_SNAPSHOT_SQL);
            statement.execute("CREATE INDEX IF NOT EXISTS " + INDEX_GOAL_PROFILE
                    + " ON adaptive_goal(profile_id, state)");
            statement.execute("CREATE INDEX IF NOT EXISTS " + INDEX_BASELINE_LOOKUP
                    + " ON personal_baseline(profile_id, metric_id, exercise_id)");
            statement.execute("CREATE INDEX IF NOT EXISTS " + INDEX_DECISION_GOAL
                    + " ON decision_event(goal_id, created_at)");
            statement.execute("CREATE INDEX IF NOT EXISTS " + INDEX_OUTCOME_DECISION
                    + " ON outcome_evaluation(decision_id)");
            statement.execute("CREATE INDEX IF NOT EXISTS " + INDEX_POLICY_GOAL
                    + " ON adaptive_policy(goal_type, enabled)");
        }
    }

    @Override
    public Map<String, Long> reportCounts(Connection connection) throws SQLException {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (String table : TABLES) {
            counts.put(table, MigrationVerifier.count(connection,
                    "SELECT COUNT(*) FROM " + table));
        }
        return counts;
    }
}
