package storage;

import application.adaptive.AdaptiveTaskRun;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.migration.MigrationVerifier;
import storage.migration.V15AdaptiveHardeningMigration;
import util.StoragePaths;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * F 验收 · v15 自适应硬化迁移：结构契约、旧状态归一、任务运行表、迁移备份与数据集旧列兼容。
 *
 * <p>全部使用真实临时 SQLite；断言直接查 PRAGMA/sqlite_master，避免只信 MigrationVerifier 自证。</p>
 */
class AdaptiveHardeningMigrationV15Test {

    @TempDir
    Path tempDir;

    private Path dataDir;

    @BeforeEach
    void setUp() throws Exception {
        dataDir = tempDir.resolve("data");
        Files.createDirectories(dataDir);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, dataDir.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    // ------------------------------------------------------------------
    // 1 + 5. schema 契约
    // ------------------------------------------------------------------

    @Test
    @DisplayName("v15–v19 结构契约：SCHEMA_VERSION=19，全部新增列/表/索引存在，verify 通过，旧 dataset_blob 仍保留")
    void v15SchemaContractIsComplete() throws Exception {
        Database.initialize();
        try (Connection connection = Database.getConnection()) {
            List<String> problems = MigrationVerifier.verify(connection);

            assertAll(
                    () -> assertTrue(Database.SCHEMA_VERSION >= 20),
                    () -> assertEquals(Database.SCHEMA_VERSION, Database.getSchemaVersion()),
                    () -> assertEquals(Database.SCHEMA_VERSION, userVersion(connection)),
                    () -> assertTrue(problems.isEmpty(), "v15–v20 迁移后 verify 应通过：" + problems),
                    () -> assertTrue(tableExists(connection, "adaptive_task_run"),
                            "缺少 v15 任务运行表"),
                    () -> assertTrue(columns(connection, "decision_event").contains("metric_scope"),
                            "缺少 v16 决策指标范围列"),
                    () -> assertTrue(columns(connection, "outcome_evaluation").contains("expected_scope"),
                            "缺少 v16 结果期望范围列"),
                    () -> assertTrue(columns(connection, "outcome_evaluation").contains("intervention_delta"),
                            "缺少 v17 干预变化列"),
                    () -> assertTrue(columns(connection, "outcome_evaluation").contains("goal_achievement"),
                            "缺少 v17 目标状态列"),
                    () -> assertTrue(columns(connection, "outcome_evaluation").contains("executed_at"),
                            "缺少 v18 实际执行时间列"),
                    () -> assertTrue(columns(connection, "outcome_evaluation").contains("observation_source"),
                            "缺少 v18 观测来源列"),
                    () -> assertTrue(columns(connection, "outcome_evaluation").contains("execution_deadline"),
                            "缺少 v19 执行宽限列"),
                    () -> assertTrue(columns(connection, "training_session").contains("source_workout_uuid"),
                            "缺少 v19 会话稳定日程列"),
                    () -> assertTrue(tableExists(connection, "adaptive_prescription_snapshot"),
                            "缺少 v19 处方快照表"));
        }
        try (Connection connection = Database.getConnection()) {
            List<String> missing = new ArrayList<>();
            for (String[] column : V15_COLUMNS) {
                if (!columns(connection, column[0]).contains(column[1])) {
                    missing.add(column[0] + "." + column[1]);
                }
            }
            List<String> missingIndexes = new ArrayList<>();
            for (String index : V15_INDEXES) {
                if (!indexExists(connection, index)) {
                    missingIndexes.add(index);
                }
            }
            assertAll(
                    () -> assertTrue(missing.isEmpty(), "缺少 v15 列：" + missing),
                    () -> assertTrue(missingIndexes.isEmpty(), "缺少 v15 索引：" + missingIndexes),
                    // 旧 dataset_blob 只读兼容：v15 只新增 dataset_json 等列，不能删除旧列。
                    () -> assertTrue(columns(connection, "analysis_dataset_snapshot")
                            .contains("dataset_blob"), "旧 dataset_blob 列必须保留（只读兼容）"),
                    () -> assertTrue(columns(connection, "analysis_dataset_snapshot")
                            .contains("dataset_json"), "缺少受控 JSON 载荷列 dataset_json"),
                    () -> assertTrue(columns(connection, "analysis_dataset_snapshot")
                            .contains("payload_sha256"), "缺少载荷校验列 payload_sha256"));
        }
    }

    // ------------------------------------------------------------------
    // 2. 旧状态归一
    // ------------------------------------------------------------------

    @Test
    @DisplayName("旧状态归一：PENDING→WAITING、COMPLETE→INSUFFICIENT 并追加 LEGACY_COMPLETE_WITHOUT_TARGET_SNAPSHOT；重复迁移幂等")
    void legacyOutcomeStatusesAreNormalizedIdempotently() throws Exception {
        Database.initialize();
        try (Connection connection = Database.getConnection()) {
            insertOutcome(connection, "legacy-pending", "PENDING", "[]");
            insertOutcome(connection, "legacy-complete", "COMPLETE", "[]");
            insertOutcome(connection, "legacy-complete-with-note", "COMPLETE", "[\"OLD_NOTE\"]");
            assertEquals(2, count(connection,
                    "SELECT COUNT(*) FROM outcome_evaluation WHERE status='COMPLETE'"),
                    "前置数据应包含两条旧 COMPLETE");

            new V15AdaptiveHardeningMigration().apply(connection);
            new V15AdaptiveHardeningMigration().apply(connection);

            assertEquals(0, count(connection,
                    "SELECT COUNT(*) FROM outcome_evaluation WHERE status IN ('PENDING','COMPLETE')"),
                    "再次迁移后不得残留 PENDING/COMPLETE");
            assertEquals("WAITING", text(connection,
                    "SELECT status FROM outcome_evaluation WHERE id='legacy-pending'"));
            String completeLimitations = text(connection,
                    "SELECT limitations_json FROM outcome_evaluation WHERE id='legacy-complete'");
            String existingLimitations = text(connection,
                    "SELECT limitations_json FROM outcome_evaluation WHERE id='legacy-complete-with-note'");
            List<String> problems = MigrationVerifier.verify(connection);

            assertAll(
                    () -> assertEquals("INSUFFICIENT", text(connection,
                            "SELECT status FROM outcome_evaluation WHERE id='legacy-complete'"),
                            "旧 COMPLETE 没有目标快照，不能继续声称完成"),
                    () -> assertTrue(completeLimitations.contains(
                                    "LEGACY_COMPLETE_WITHOUT_TARGET_SNAPSHOT"),
                            "归一后的限制必须说明旧数据不可声称达成：" + completeLimitations),
                    () -> assertTrue(existingLimitations.contains(
                                    "LEGACY_COMPLETE_WITHOUT_TARGET_SNAPSHOT"),
                            "已有 limitations 应追加而不是覆盖：" + existingLimitations),
                    () -> assertTrue(existingLimitations.contains("OLD_NOTE"),
                            "既有限制不得丢失：" + existingLimitations),
                    () -> assertEquals(1, count(connection,
                            "SELECT COUNT(*) FROM outcome_evaluation WHERE id='legacy-complete'"),
                            "重复迁移不得复制行或删除行"),
                    () -> assertTrue(problems.isEmpty(),
                            "verify 不应再报告旧状态：" + problems));
        }
    }

    // ------------------------------------------------------------------
    // 3. 任务运行表
    // ------------------------------------------------------------------

    @Test
    @DisplayName("adaptive_task_run 可写入/读取；非法状态被 verifier 报告")
    void taskRunTablePersistsAndInvalidStatusIsDetected() throws Exception {
        Database.initialize();
        AdaptiveDecisionStorage storage = new AdaptiveDecisionStorage();
        storage.saveTaskRun(AdaptiveTaskRun.started("baseline_refresh",
                Database.DEFAULT_PROFILE_ID, 1));
        storage.saveTaskRun(new AdaptiveTaskRun("baseline_refresh", Database.DEFAULT_PROFILE_ID,
                AdaptiveTaskRun.SUCCESS, 2, java.time.Instant.now().toString(),
                java.time.Instant.now().toString(), java.time.Instant.now().toString(), null,
                "{\"detail\":\"ok\"}"));

        AdaptiveTaskRun read = storage.taskRun("baseline_refresh").orElseThrow();
        try (Connection connection = Database.getConnection()) {
            List<String> clean = MigrationVerifier.verify(connection);
            insertRawTaskRun(connection, "bad_task_run", "BROKEN");
            List<String> problems = MigrationVerifier.verify(connection);

            assertAll(
                    () -> assertEquals(AdaptiveTaskRun.SUCCESS, read.status()),
                    () -> assertEquals(2, read.attempts()),
                    () -> assertNotNull(read.lastSuccessAt()),
                    () -> assertEquals("{\"detail\":\"ok\"}", read.detailJson()),
                    () -> assertTrue(clean.isEmpty(), "合法任务记录不应触发校验问题：" + clean),
                    () -> assertTrue(problems.stream().anyMatch(problem ->
                                    problem.contains("adaptive_task_run")
                                            && problem.contains("状态非法")),
                            "非法状态必须被 verifier 报告：" + problems),
                    () -> assertEquals(1, count(connection,
                            "SELECT COUNT(*) FROM adaptive_task_run WHERE task_key='bad_task_run'")));
        }
    }

    // ------------------------------------------------------------------
    // 4. 迁移备份
    // ------------------------------------------------------------------

    @Test
    @DisplayName("迁移备份：空库升级 v15 生成 pre-v15 备份，其 user_version=14 且不含 v15 新增结构")
    void preV15BackupCapturesVersion14State() throws Exception {
        Database.initialize();
        Path backupDir = StoragePaths.migrationBackupDir();
        Path backup;
        try (Stream<Path> stream = Files.list(backupDir)) {
            backup = stream
                    .filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().startsWith("pre-v15-"))
                    .filter(path -> path.getFileName().toString().endsWith(".db"))
                    .filter(path -> !path.getFileName().toString().contains("-rehearsal"))
                    .findFirst()
                    .orElse(null);
        }
        assertNotNull(backup, "空库升级到 v15 应生成 pre-v15 迁移前备份：" + backupDir);

        try (Connection connection = DriverManager.getConnection(
                "jdbc:sqlite:" + backup.toAbsolutePath().toString().replace('\\', '/'))) {
            assertAll(
                    () -> assertEquals(14, userVersion(connection),
                            "pre-v15 备份必须停在 v14 结构"),
                    () -> assertFalse(tableExists(connection, "adaptive_task_run"),
                            "pre-v15 备份不应包含 v15 新表"),
                    () -> assertFalse(columns(connection, "analysis_dataset_snapshot")
                            .contains("dataset_json"), "pre-v15 备份不应包含 v15 新列"),
                    () -> assertTrue(columns(connection, "analysis_dataset_snapshot")
                            .contains("dataset_blob"), "v14 的 dataset_blob 列应存在"),
                    () -> assertEquals(1, count(connection,
                            "SELECT COUNT(*) FROM migration_log WHERE version=14 AND status='SUCCESS'"),
                            "备份应是 v14 迁移完成后的状态"));
        }
        try (Connection connection = Database.getConnection()) {
            assertTrue(tableExists(connection, "adaptive_task_run"),
                    "真实库应已升级到 v15–v20");
            assertEquals(Database.SCHEMA_VERSION, userVersion(connection));

            Path preV16;
            try (Stream<Path> stream = Files.list(backupDir)) {
                preV16 = stream.filter(Files::isRegularFile)
                        .filter(path -> path.getFileName().toString().startsWith("pre-v16-"))
                        .filter(path -> path.getFileName().toString().endsWith(".db"))
                        .findFirst().orElse(null);
            }
            assertNotNull(preV16, "升级到 v16 应生成 pre-v16 迁移前备份：" + backupDir);
            try (Connection backupConnection = DriverManager.getConnection(
                    "jdbc:sqlite:" + preV16.toAbsolutePath().toString().replace('\\', '/'))) {
                assertEquals(15, userVersion(backupConnection),
                        "pre-v16 备份必须停在 v15 结构");
                assertFalse(columns(backupConnection, "outcome_evaluation")
                        .contains("expected_scope"), "pre-v16 备份不应包含 v16 新列");
            }
            Path preV17;
            try (Stream<Path> stream = Files.list(backupDir)) {
                preV17 = stream.filter(Files::isRegularFile)
                        .filter(path -> path.getFileName().toString().startsWith("pre-v17-"))
                        .filter(path -> path.getFileName().toString().endsWith(".db"))
                        .findFirst().orElse(null);
            }
            assertNotNull(preV17, "升级到 v17 应生成 pre-v17 迁移前备份：" + backupDir);
            try (Connection backupConnection = DriverManager.getConnection(
                    "jdbc:sqlite:" + preV17.toAbsolutePath().toString().replace('\\', '/'))) {
                assertEquals(16, userVersion(backupConnection),
                        "pre-v17 备份必须停在 v16 结构");
                assertFalse(columns(backupConnection, "outcome_evaluation")
                        .contains("intervention_delta"), "pre-v17 备份不应包含 v17 新列");
            }
            Path preV18;
            try (Stream<Path> stream = Files.list(backupDir)) {
                preV18 = stream.filter(Files::isRegularFile)
                        .filter(path -> path.getFileName().toString().startsWith("pre-v19-"))
                        .filter(path -> path.getFileName().toString().endsWith(".db"))
                        .findFirst().orElse(null);
            }
            assertNotNull(preV18, "升级到 v19 应生成 pre-v19 迁移前备份：" + backupDir);
            try (Connection backupConnection = DriverManager.getConnection(
                    "jdbc:sqlite:" + preV18.toAbsolutePath().toString().replace('\\', '/'))) {
                assertEquals(18, userVersion(backupConnection), "pre-v19 备份必须停在 v18 结构");
                assertFalse(columns(backupConnection, "outcome_evaluation")
                        .contains("execution_deadline"), "pre-v19 备份不应包含 v19 新列");
            }
        }
    }

    // ------------------------------------------------------------------
    // 数据与工具
    // ------------------------------------------------------------------

    private static final List<String[]> V15_COLUMNS = List.of(
            new String[] {"adaptive_goal", "target_unit"},
            new String[] {"adaptive_goal", "target_range_low"},
            new String[] {"adaptive_goal", "target_range_high"},
            new String[] {"adaptive_goal", "min_meaningful_change"},
            new String[] {"adaptive_goal", "achievement_state"},
            new String[] {"adaptive_goal", "achieved_at"},
            new String[] {"adaptive_goal", "goal_version"},
            new String[] {"personal_baseline", "goal_id"},
            new String[] {"personal_baseline", "goal_revision"},
            new String[] {"personal_baseline", "dataset_version"},
            new String[] {"decision_event", "metric_id"},
            new String[] {"decision_event", "metric_value"},
            new String[] {"decision_event", "metric_unit"},
            new String[] {"decision_event", "metric_window"},
            new String[] {"decision_event", "baseline_value"},
            new String[] {"decision_event", "dataset_version"},
            new String[] {"decision_event", "confidence"},
            new String[] {"decision_event", "rationale"},
            new String[] {"decision_event", "evidence_json"},
            new String[] {"decision_event", "goal_revision"},
            new String[] {"decision_event", "policy_params_json"},
            new String[] {"decision_event", "suggested_direction"},
            new String[] {"outcome_evaluation", "goal_revision"},
            new String[] {"outcome_evaluation", "expected_target_value"},
            new String[] {"outcome_evaluation", "expected_range_low"},
            new String[] {"outcome_evaluation", "expected_range_high"},
            new String[] {"outcome_evaluation", "min_meaningful_change"},
            new String[] {"outcome_evaluation", "baseline_value"},
            new String[] {"outcome_evaluation", "dataset_version"},
            new String[] {"outcome_evaluation", "execution_state"},
            new String[] {"outcome_evaluation", "observed_window_start"},
            new String[] {"outcome_evaluation", "observed_window_end"},
            new String[] {"outcome_evaluation", "evaluated_at"},
            new String[] {"outcome_evaluation", "evidence_json"},
            new String[] {"outcome_evaluation", "policy_version"},
            new String[] {"adaptive_policy", "evaluation_window_days"},
            new String[] {"analysis_dataset_snapshot", "dataset_json"},
            new String[] {"analysis_dataset_snapshot", "payload_format"},
            new String[] {"analysis_dataset_snapshot", "schema_version"},
            new String[] {"analysis_dataset_snapshot", "payload_sha256"},
            new String[] {"analysis_dataset_snapshot", "payload_bytes"},
            new String[] {"analysis_dataset_snapshot", "record_count"},
            new String[] {"analysis_dataset_snapshot", "source"},
            new String[] {"analysis_dataset_snapshot", "generated_at"},
            new String[] {"action_proposal", "decision_id"},
            new String[] {"action_proposal", "goal_id"},
            new String[] {"action_proposal", "goal_revision"},
            new String[] {"action_proposal", "evidence_json"},
            new String[] {"action_proposal", "policy_version"},
            new String[] {"action_proposal", "origin"},
            new String[] {"action_proposal", "parent_proposal_id"},
            new String[] {"adaptive_task_run", "task_key"},
            new String[] {"adaptive_task_run", "profile_id"},
            new String[] {"adaptive_task_run", "status"},
            new String[] {"adaptive_task_run", "attempts"},
            new String[] {"adaptive_task_run", "last_started_at"},
            new String[] {"adaptive_task_run", "last_finished_at"},
            new String[] {"adaptive_task_run", "last_success_at"},
            new String[] {"adaptive_task_run", "last_error"},
            new String[] {"adaptive_task_run", "detail_json"});

    private static final List<String> V15_INDEXES = List.of(
            "idx_action_proposal_decision",
            "idx_outcome_evaluation_profile_status",
            "idx_decision_event_profile_action",
            "idx_adaptive_goal_profile_state_version");

    private static void insertOutcome(Connection connection, String id, String status,
                                      String limitationsJson) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO outcome_evaluation(id, profile_id, decision_id, goal_id, expected_metric,"
                        + " expected_direction, expected_magnitude, follow_up_start, follow_up_end,"
                        + " observed_value, observed_at, status, confounders_json, completeness,"
                        + " conclusion, limitations_json, created_at, goal_revision,"
                        + " expected_target_value, expected_range_low, expected_range_high,"
                        + " min_meaningful_change, baseline_value, dataset_version, execution_state,"
                        + " observed_window_start, observed_window_end, evaluated_at, evidence_json,"
                        + " policy_version) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
            ps.setString(1, id);
            ps.setString(2, Database.DEFAULT_PROFILE_ID);
            ps.setString(3, "decision-" + id);
            ps.setString(4, "goal-v15");
            ps.setString(5, "strength_e1rm_kg");
            ps.setString(6, "UP");
            ps.setDouble(7, 5.0);
            ps.setString(8, "2026-11-01");
            ps.setString(9, "2026-11-29");
            ps.setDouble(10, 80.0);
            ps.setString(11, "2026-11-29");
            ps.setString(12, status);
            ps.setString(13, "[]");
            ps.setString(14, "FULL");
            ps.setString(15, "legacy row");
            ps.setString(16, limitationsJson);
            ps.setString(17, "2026-11-01T00:00:00Z");
            ps.setInt(18, 1);
            ps.setDouble(19, 80.0);
            ps.setDouble(20, 78.0);
            ps.setDouble(21, 82.0);
            ps.setDouble(22, 1.0);
            ps.setDouble(23, 75.0);
            ps.setString(24, "legacy-dataset");
            ps.setString(25, "APPLIED");
            ps.setString(26, "2026-11-01");
            ps.setString(27, "2026-11-29");
            ps.setString(28, "2026-11-30T00:00:00Z");
            ps.setString(29, "[\"set:legacy\"]");
            ps.setString(30, "3.3");
            ps.executeUpdate();
        }
    }

    private static void insertRawTaskRun(Connection connection, String key, String status)
            throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO adaptive_task_run(task_key, profile_id, status, attempts, detail_json)"
                        + " VALUES (?,?,?,?,?)")) {
            ps.setString(1, key);
            ps.setString(2, Database.DEFAULT_PROFILE_ID);
            ps.setString(3, status);
            ps.setInt(4, 0);
            ps.setString(5, "{}");
            ps.executeUpdate();
        }
    }

    private static int userVersion(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("PRAGMA user_version")) {
            return rs.next() ? rs.getInt(1) : -1;
        }
    }

    private static boolean tableExists(Connection connection, String table) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT name FROM sqlite_master WHERE type='table' AND name=?")) {
            ps.setString(1, table);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static boolean indexExists(Connection connection, String index) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT name FROM sqlite_master WHERE type='index' AND name=?")) {
            ps.setString(1, index);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static Set<String> columns(Connection connection, String table) throws SQLException {
        Set<String> names = new LinkedHashSet<>();
        if (!tableExists(connection, table)) {
            return names;
        }
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (rs.next()) {
                names.add(rs.getString("name"));
            }
        }
        return names;
    }

    private static int count(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(sql)) {
            return rs.next() ? rs.getInt(1) : -1;
        }
    }

    private static String text(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : null;
        }
    }
}
