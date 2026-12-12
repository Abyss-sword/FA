package storage.migration;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * v15：3.3 自适应智能硬化。
 *
 * <p>只新增列/表/索引与状态归一，不改旧列类型、不删除任何历史数据：</p>
 * <ul>
 *   <li>Goal State：单位/目标范围/最小有意义变化/达成状态/goal_version；</li>
 *   <li>Baseline：goal/revision/dataset_version；</li>
 *   <li>Decision History：指标/基线/证据/数据版本/置信/理由/策略参数/建议方向；</li>
 *   <li>Outcome：目标与窗口快照、执行状态、评估时间、证据；</li>
 *   <li>Policy：evaluation_window_days；</li>
 *   <li>Dataset Snapshot：受控 JSON 载荷与校验元数据（旧 dataset_blob 保留只读兼容）；</li>
 *   <li>Proposal：决策/目标/证据/策略版本/来源/父提案；</li>
 *   <li>生命周期任务运行表 adaptive_task_run。</li>
 * </ul>
 */
public final class V15AdaptiveHardeningMigration implements Migration, MigrationDetails {

    public static final int VERSION = 15;
    public static final String NAME = "v15-adaptive-hardening";

    public static final String TASK_RUN_TABLE = "adaptive_task_run";
    public static final String INDEX_PROPOSAL_DECISION = "idx_action_proposal_decision";
    public static final String INDEX_OUTCOME_PROFILE_STATUS = "idx_outcome_evaluation_profile_status";
    public static final String INDEX_DECISION_PROFILE_ACTION = "idx_decision_event_profile_action";
    public static final String INDEX_GOAL_PROFILE_STATE = "idx_adaptive_goal_profile_state_version";

    private static final List<String> TABLES = List.of(
            V13AdaptiveMigration.GOAL_TABLE, V13AdaptiveMigration.BASELINE_TABLE,
            V13AdaptiveMigration.DECISION_TABLE, V13AdaptiveMigration.OUTCOME_TABLE,
            V13AdaptiveMigration.POLICY_TABLE, V13AdaptiveMigration.SNAPSHOT_TABLE,
            TASK_RUN_TABLE);

    private static final List<String[]> COLUMNS = List.of(
            new String[] {"adaptive_goal", "target_unit", "TEXT NOT NULL DEFAULT ''"},
            new String[] {"adaptive_goal", "target_range_low", "REAL"},
            new String[] {"adaptive_goal", "target_range_high", "REAL"},
            new String[] {"adaptive_goal", "min_meaningful_change", "REAL"},
            new String[] {"adaptive_goal", "achievement_state", "TEXT NOT NULL DEFAULT 'NOT_STARTED'"},
            new String[] {"adaptive_goal", "achieved_at", "TEXT"},
            new String[] {"adaptive_goal", "goal_version", "INTEGER NOT NULL DEFAULT 1"},
            new String[] {"personal_baseline", "goal_id", "TEXT"},
            new String[] {"personal_baseline", "goal_revision", "INTEGER"},
            new String[] {"personal_baseline", "dataset_version", "TEXT NOT NULL DEFAULT ''"},
            new String[] {"decision_event", "metric_id", "TEXT NOT NULL DEFAULT ''"},
            new String[] {"decision_event", "metric_value", "REAL"},
            new String[] {"decision_event", "metric_unit", "TEXT NOT NULL DEFAULT ''"},
            new String[] {"decision_event", "metric_window", "TEXT NOT NULL DEFAULT ''"},
            new String[] {"decision_event", "baseline_value", "REAL"},
            new String[] {"decision_event", "dataset_version", "TEXT NOT NULL DEFAULT ''"},
            new String[] {"decision_event", "confidence", "TEXT NOT NULL DEFAULT 'UNKNOWN'"},
            new String[] {"decision_event", "rationale", "TEXT NOT NULL DEFAULT ''"},
            new String[] {"decision_event", "evidence_json", "TEXT NOT NULL DEFAULT '[]'"},
            new String[] {"decision_event", "goal_revision", "INTEGER"},
            new String[] {"decision_event", "policy_params_json", "TEXT NOT NULL DEFAULT '{}'"},
            new String[] {"decision_event", "suggested_direction", "TEXT NOT NULL DEFAULT ''"},
            new String[] {"outcome_evaluation", "goal_revision", "INTEGER"},
            new String[] {"outcome_evaluation", "expected_target_value", "REAL"},
            new String[] {"outcome_evaluation", "expected_range_low", "REAL"},
            new String[] {"outcome_evaluation", "expected_range_high", "REAL"},
            new String[] {"outcome_evaluation", "min_meaningful_change", "REAL"},
            new String[] {"outcome_evaluation", "baseline_value", "REAL"},
            new String[] {"outcome_evaluation", "dataset_version", "TEXT NOT NULL DEFAULT ''"},
            new String[] {"outcome_evaluation", "execution_state", "TEXT NOT NULL DEFAULT 'UNKNOWN'"},
            new String[] {"outcome_evaluation", "observed_window_start", "TEXT"},
            new String[] {"outcome_evaluation", "observed_window_end", "TEXT"},
            new String[] {"outcome_evaluation", "evaluated_at", "TEXT"},
            new String[] {"outcome_evaluation", "evidence_json", "TEXT NOT NULL DEFAULT '[]'"},
            new String[] {"outcome_evaluation", "policy_version", "TEXT NOT NULL DEFAULT ''"},
            new String[] {"adaptive_policy", "evaluation_window_days", "INTEGER NOT NULL DEFAULT 28"},
            new String[] {"analysis_dataset_snapshot", "dataset_json", "TEXT"},
            new String[] {"analysis_dataset_snapshot", "payload_format", "TEXT NOT NULL DEFAULT ''"},
            new String[] {"analysis_dataset_snapshot", "schema_version", "INTEGER NOT NULL DEFAULT 0"},
            new String[] {"analysis_dataset_snapshot", "payload_sha256", "TEXT NOT NULL DEFAULT ''"},
            new String[] {"analysis_dataset_snapshot", "payload_bytes", "INTEGER NOT NULL DEFAULT 0"},
            new String[] {"analysis_dataset_snapshot", "record_count", "INTEGER NOT NULL DEFAULT 0"},
            new String[] {"analysis_dataset_snapshot", "source", "TEXT NOT NULL DEFAULT 'LOCAL_SQLITE'"},
            new String[] {"analysis_dataset_snapshot", "generated_at", "TEXT NOT NULL DEFAULT ''"},
            new String[] {"action_proposal", "decision_id", "TEXT"},
            new String[] {"action_proposal", "goal_id", "TEXT"},
            new String[] {"action_proposal", "goal_revision", "INTEGER"},
            new String[] {"action_proposal", "evidence_json", "TEXT NOT NULL DEFAULT '[]'"},
            new String[] {"action_proposal", "policy_version", "TEXT NOT NULL DEFAULT ''"},
            new String[] {"action_proposal", "origin", "TEXT NOT NULL DEFAULT 'LEGACY'"},
            new String[] {"action_proposal", "parent_proposal_id", "TEXT"});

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
        for (String[] column : COLUMNS) {
            if (!MigrationVerifier.columnExists(connection, column[0], column[1])) {
                try (Statement statement = connection.createStatement()) {
                    statement.execute("ALTER TABLE " + column[0] + " ADD COLUMN " + column[1] + " " + column[2]);
                }
            }
        }
        try (Statement statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS adaptive_task_run (
                        task_key TEXT PRIMARY KEY,
                        profile_id TEXT NOT NULL,
                        status TEXT NOT NULL,
                        attempts INTEGER NOT NULL DEFAULT 0,
                        last_started_at TEXT,
                        last_finished_at TEXT,
                        last_success_at TEXT,
                        last_error TEXT,
                        detail_json TEXT NOT NULL DEFAULT '{}'
                    )
                    """);
            statement.execute("CREATE INDEX IF NOT EXISTS " + INDEX_PROPOSAL_DECISION
                    + " ON action_proposal(decision_id)");
            statement.execute("CREATE INDEX IF NOT EXISTS " + INDEX_OUTCOME_PROFILE_STATUS
                    + " ON outcome_evaluation(profile_id, status)");
            statement.execute("CREATE INDEX IF NOT EXISTS " + INDEX_DECISION_PROFILE_ACTION
                    + " ON decision_event(profile_id, action, created_at)");
            statement.execute("CREATE INDEX IF NOT EXISTS " + INDEX_GOAL_PROFILE_STATE
                    + " ON adaptive_goal(profile_id, state, goal_version)");
            // 旧状态归一：PENDING → WAITING；没有目标快照的 COMPLETE 不能继续声称达成。
            statement.executeUpdate("UPDATE outcome_evaluation SET status='WAITING' WHERE status='PENDING'");
            statement.executeUpdate("UPDATE outcome_evaluation SET limitations_json = "
                    + "CASE WHEN limitations_json IS NULL OR limitations_json='' OR limitations_json='[]' "
                    + "THEN '[\"LEGACY_COMPLETE_WITHOUT_TARGET_SNAPSHOT\"]' "
                    + "ELSE substr(limitations_json, 1, length(limitations_json) - 1) "
                    + "|| ',\"LEGACY_COMPLETE_WITHOUT_TARGET_SNAPSHOT\"]' END "
                    + "WHERE status='COMPLETE'");
            statement.executeUpdate("UPDATE outcome_evaluation SET status='INSUFFICIENT' WHERE status='COMPLETE'");
            statement.executeUpdate("UPDATE adaptive_goal SET goal_version = revision "
                    + "WHERE goal_version IS NULL OR goal_version < 1");
        }
    }

    @Override
    public Map<String, Long> reportCounts(Connection connection) throws SQLException {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (String table : TABLES) {
            counts.put(table, MigrationVerifier.count(connection, "SELECT COUNT(*) FROM " + table));
        }
        return counts;
    }
}