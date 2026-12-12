package storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import storage.migration.MigrationVerifier;
import storage.migration.V9ExerciseMigration;
import util.SimpleJson;
import util.StoragePaths;

/** EX-01 v9 迁移：真实临时 SQLite（v7 样本 → v8 → v9），内置 1154 动作与历史映射。 */
class ExerciseMigrationV9Test {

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

    @Test
    @DisplayName("空库迁移 v9：1154 内置动作、追踪/肌群/别名/替代/教学、报告计数与自检")
    void freshDatabaseSeedsBuiltinLibrary() throws Exception {
        Database.initialize();
        assertTrue(Database.SCHEMA_VERSION >= 11);
        assertEquals(Database.SCHEMA_VERSION, Database.getSchemaVersion());

        try (Connection connection = Database.getConnection()) {
            for (String table : List.of("exercise", "exercise_alias", "exercise_muscle",
                    "exercise_alternative", "exercise_guide")) {
                assertTrue(tableExists(connection, table), "缺少 v9 表：" + table);
            }
            assertEquals(1154, count(connection,
                    "SELECT COUNT(*) FROM exercise WHERE source = 'BUILTIN'"));
            assertEquals(0, count(connection, "SELECT COUNT(*) FROM exercise WHERE custom_flag = 1"));
            assertEquals(1154, count(connection,
                    "SELECT COUNT(*) FROM exercise_muscle WHERE role = 'PRIMARY'"));
            assertTrue(count(connection, "SELECT COUNT(*) FROM exercise_muscle"
                    + " WHERE role = 'SECONDARY'") > 0, "动作模式启发式应产生协同肌群");
            assertEquals(100, count(connection,
                    "SELECT COUNT(*) FROM exercise WHERE name_en IS NOT NULL"),
                    "常见 100 应补英文名，其余保持 NULL");

            Map<String, Object> bench = row(connection,
                    "SELECT exercise_id, tracking_type, equipment, movement_pattern, name_en"
                            + " FROM exercise WHERE name_zh = ?", "杠铃卧推");
            assertNotNull(bench);
            assertEquals("WEIGHT_REPS", stringValue(bench, "tracking_type"));
            assertEquals("杠铃", stringValue(bench, "equipment"));
            assertEquals("HORIZONTAL_PUSH", stringValue(bench, "movement_pattern"));
            assertEquals("Barbell Bench Press", stringValue(bench, "name_en"));
            String benchId = stringValue(bench, "exercise_id");
            assertEquals(1, count(connection,
                    "SELECT COUNT(*) FROM exercise_muscle WHERE exercise_id = ? AND role = 'PRIMARY'"
                            + " AND muscle_group = 'CHEST'", benchId));
            assertEquals(2, count(connection,
                    "SELECT COUNT(*) FROM exercise_muscle WHERE exercise_id = ? AND role = 'SECONDARY'",
                    benchId), "卧推应有启发式协同肌群（肩/臂）");
            assertTrue(count(connection, "SELECT COUNT(*) FROM exercise_guide"
                    + " WHERE exercise_id = ? AND match_type = 'REUSED' AND guide_key = '卧推'",
                    benchId) == 1, "杠铃卧推应复用「卧推」教学");
            assertTrue(count(connection, "SELECT COUNT(*) FROM exercise_alternative"
                    + " WHERE exercise_id = ?", benchId) > 0, "内置动作应生成替代候选");
            assertEquals(0, count(connection, "SELECT COUNT(*) FROM exercise e"
                    + " WHERE e.source = 'BUILTIN' AND NOT EXISTS (SELECT 1 FROM exercise_alternative a"
                    + " WHERE a.exercise_id = e.exercise_id)"),
                    "每个内置动作都应有替代候选（同主肌群规则生成）");
            assertEquals(100, count(connection, "SELECT COUNT(*) FROM exercise_guide"),
                    "教学映射只覆盖常用 100（含显式 TODO），其余动作不伪造教学行");

            assertEquals("DURATION", text(connection,
                    "SELECT tracking_type FROM exercise WHERE name_zh = ?", "平板支撑"));
            assertEquals("ASSISTED_REPS", text(connection,
                    "SELECT tracking_type FROM exercise WHERE name_zh = ?", "引体向上 (辅助)"));
            assertTrue(indexExists(connection, "idx_exercise_alias_normalized"));
            assertTrue(indexExists(connection, "idx_exercise_tracking_type"));
            assertTrue(indexExists(connection, "idx_exercise_equipment"));
            assertTrue(indexExists(connection, "idx_plan_exercise_exercise_id"));
            assertTrue(indexExists(connection, "idx_training_record_exercise_id"));
            assertTrue(MigrationVerifier.verify(connection).isEmpty(),
                    () -> "v9 迁移后 verify 应通过：" + MigrationVerifier.verify(connection));

            String reportJson = text(connection,
                    "SELECT report_json FROM migration_log WHERE version = ?", 9);
            assertNotNull(reportJson, "v9 应有迁移报告");
            Map<String, Object> report = SimpleJson.asObject(SimpleJson.parse(reportJson));
            Map<String, Object> details = SimpleJson.asObject(report.get("details"));
            assertEquals(1154.0, SimpleJson.number(details, "builtinExerciseCount", -1), 1e-9);
            assertEquals(17.0, SimpleJson.number(details, "guideExactRows", -1), 1e-9);
            assertEquals(61.0, SimpleJson.number(details, "guideReusedRows", -1), 1e-9);
            assertEquals(22.0, SimpleJson.number(details, "guideTodoRows", -1), 1e-9);
            assertEquals(100.0, SimpleJson.number(details, "englishNameRows", -1), 1e-9);
            assertEquals(0.0, SimpleJson.number(details, "unknownRows", -1), 1e-9);
            assertEquals(0.0, SimpleJson.number(details, "mappedRows", -1), 1e-9);
        }
    }

    @Test
    @DisplayName("v7 历史数据回填：旧名称保留、exercise_id 映射、未知保留 USER 自定义、报告 H/M/L/未知计数")
    void backfillsHistoricalNames() throws Exception {
        createV7SampleDatabase(dataDir.resolve("fitness_analyzer.db"));
        Database.initialize();
        assertEquals(Database.SCHEMA_VERSION, Database.getSchemaVersion());

        try (Connection connection = Database.getConnection()) {
            assertEquals(4, count(connection, "SELECT COUNT(*) FROM plan_exercise"));
            assertEquals(3, count(connection, "SELECT COUNT(*) FROM training_record"));
            assertEquals(0, count(connection, "SELECT COUNT(*) FROM plan_exercise"
                    + " WHERE exercise_id IS NULL AND trim(name) <> ''"));
            assertEquals(0, count(connection, "SELECT COUNT(*) FROM training_record"
                    + " WHERE exercise_id IS NULL AND trim(exercise_name) <> ''"));

            // 旧 name 列保留（历史引用可回退），exercise_id 指向内置动作。
            assertEquals("杠铃深蹲", text(connection, "SELECT e.name_zh FROM plan_exercise p"
                    + " JOIN exercise e ON e.exercise_id = p.exercise_id WHERE p.name = ?", "深蹲"));
            assertEquals("杠铃卧推", text(connection, "SELECT e.name_zh FROM plan_exercise p"
                    + " JOIN exercise e ON e.exercise_id = p.exercise_id WHERE p.name = ?", "卧推"));
            assertEquals("杠铃卧推", text(connection, "SELECT e.name_zh FROM plan_exercise p"
                    + " JOIN exercise e ON e.exercise_id = p.exercise_id WHERE p.name = ?",
                    "杠铃卧推"));
            assertEquals("引体向上 (辅助)", text(connection,
                    "SELECT e.name_zh FROM training_record r JOIN exercise e ON e.exercise_id = r.exercise_id"
                            + " WHERE r.exercise_name = ?", "引体向上(辅助)"));
            assertEquals("深蹲", text(connection, "SELECT name FROM plan_exercise WHERE id = 1"),
                    "旧名称列必须保留");

            // 未知动作：保留原始名，确定性 USER 自定义行，tracking=CUSTOM。
            Map<String, Object> custom = row(connection,
                    "SELECT exercise_id, name_zh, source, custom_flag, tracking_type FROM exercise"
                            + " WHERE name_zh = ?", "祖传秘技");
            assertNotNull(custom, "未知动作应保留为自定义动作");
            assertEquals("USER", stringValue(custom, "source"));
            assertEquals(1, intValue(custom, "custom_flag"));
            assertEquals("CUSTOM", stringValue(custom, "tracking_type"));
            assertTrue(stringValue(custom, "exercise_id").equals(
                    domain.exercise.ExerciseIds.customId("祖传秘技")), "自定义 ID 应确定性生成");
            assertNotNull(text(connection, "SELECT alias FROM exercise_alias WHERE exercise_id = ?",
                    stringValue(custom, "exercise_id")), "自定义动作应保留原名别名");

            String reportJson = text(connection,
                    "SELECT report_json FROM migration_log WHERE version = ?", 9);
            Map<String, Object> report = SimpleJson.asObject(SimpleJson.parse(reportJson));
            Map<String, Object> details = SimpleJson.asObject(report.get("details"));
            assertEquals(3.0, SimpleJson.number(details, "planExerciseMappedHigh", -1), 1e-9);
            assertEquals(1.0, SimpleJson.number(details, "planExerciseMappedUnknown", -1), 1e-9);
            assertEquals(2.0, SimpleJson.number(details, "trainingRecordMappedHigh", -1), 1e-9);
            assertEquals(1.0, SimpleJson.number(details, "trainingRecordMappedUnknown", -1), 1e-9);
            assertEquals(2.0, SimpleJson.number(details, "customCreatedRows", -1), 1e-9);
            assertEquals(3.0, SimpleJson.number(details, "mappedByNameZhRows", -1), 1e-9,
                    "杠铃卧推/引体向上(辅助)/杠铃划船应按规范名命中");
            assertEquals(2.0, SimpleJson.number(details, "mappedByAliasRows", -1), 1e-9,
                    "深蹲/卧推应记录为别名命中原因");
            assertEquals(0.0, SimpleJson.number(details, "planExerciseUnmapped", -1), 1e-9);
            assertEquals(0.0, SimpleJson.number(details, "trainingRecordUnmapped", -1), 1e-9);
            assertTrue(MigrationVerifier.verify(connection).isEmpty(),
                    () -> "回填后 verify 应通过：" + MigrationVerifier.verify(connection));
        }
    }

    @Test
    @DisplayName("重复执行 v9 幂等：行数/映射/自定义动作不重复，自检通过")
    void repeatedApplyIsIdempotent() throws Exception {
        Database.initialize();
        long exerciseRows;
        long aliasRows;
        long muscleRows;
        long alternativeRows;
        long guideRows;
        try (Connection connection = Database.getConnection()) {
            exerciseRows = count(connection, "SELECT COUNT(*) FROM exercise");
            aliasRows = count(connection, "SELECT COUNT(*) FROM exercise_alias");
            muscleRows = count(connection, "SELECT COUNT(*) FROM exercise_muscle");
            alternativeRows = count(connection, "SELECT COUNT(*) FROM exercise_alternative");
            guideRows = count(connection, "SELECT COUNT(*) FROM exercise_guide");
            V9ExerciseMigration migration = new V9ExerciseMigration();
            migration.apply(connection);
            migration.apply(connection);
            java.util.List<String> problems = V9ExerciseMigration.verify(connection, 1154);
            assertTrue(problems.isEmpty(), () -> "重复执行后自检应通过：" + problems);
            assertEquals(exerciseRows, count(connection, "SELECT COUNT(*) FROM exercise"));
            assertEquals(aliasRows, count(connection, "SELECT COUNT(*) FROM exercise_alias"));
            assertEquals(muscleRows, count(connection, "SELECT COUNT(*) FROM exercise_muscle"));
            assertEquals(alternativeRows, count(connection, "SELECT COUNT(*) FROM exercise_alternative"));
            assertEquals(guideRows, count(connection, "SELECT COUNT(*) FROM exercise_guide"));
            assertEquals(Database.SCHEMA_VERSION, MigrationVerifier.readUserVersion(connection));
        }
    }

    // ---- v7 样本库 ----

    private static void createV7SampleDatabase(Path databaseFile) throws Exception {
        try (Connection connection = DriverManager.getConnection(jdbcUrl(databaseFile));
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE training_plan (id INTEGER PRIMARY KEY AUTOINCREMENT,"
                    + " name TEXT NOT NULL, description TEXT, created_at TIMESTAMP)");
            statement.execute("CREATE TABLE plan_exercise (id INTEGER PRIMARY KEY AUTOINCREMENT,"
                    + " plan_id INTEGER NOT NULL, sort_order INTEGER NOT NULL, name TEXT NOT NULL,"
                    + " muscle_group TEXT NOT NULL, exercise_type TEXT NOT NULL)");
            statement.execute("CREATE TABLE training_session (id INTEGER PRIMARY KEY AUTOINCREMENT,"
                    + " user_id INTEGER NOT NULL, plan_id INTEGER NOT NULL, training_date DATE NOT NULL)");
            statement.execute("CREATE TABLE training_record (id INTEGER PRIMARY KEY AUTOINCREMENT,"
                    + " session_id INTEGER NOT NULL, exercise_name TEXT NOT NULL, rpe REAL DEFAULT 0,"
                    + " velocity REAL DEFAULT 0, rest_seconds INTEGER NOT NULL DEFAULT 0)");
            statement.execute("INSERT INTO training_plan (name) VALUES ('历史计划')");
            statement.execute("INSERT INTO plan_exercise (plan_id, sort_order, name, muscle_group,"
                    + " exercise_type) VALUES (1, 1, '深蹲', 'LEGS', 'WEIGHTED')");
            statement.execute("INSERT INTO plan_exercise (plan_id, sort_order, name, muscle_group,"
                    + " exercise_type) VALUES (1, 2, '卧推', 'CHEST', 'WEIGHTED')");
            statement.execute("INSERT INTO plan_exercise (plan_id, sort_order, name, muscle_group,"
                    + " exercise_type) VALUES (1, 3, '杠铃卧推', 'CHEST', 'WEIGHTED')");
            statement.execute("INSERT INTO plan_exercise (plan_id, sort_order, name, muscle_group,"
                    + " exercise_type) VALUES (1, 4, '祖传秘技', 'CHEST', 'WEIGHTED')");
            statement.execute("INSERT INTO training_session (user_id, plan_id, training_date)"
                    + " VALUES (1, 1, '2026-11-01')");
            statement.execute("INSERT INTO training_record (session_id, exercise_name)"
                    + " VALUES (1, '引体向上(辅助)')");
            statement.execute("INSERT INTO training_record (session_id, exercise_name)"
                    + " VALUES (1, '杠铃划船')");
            statement.execute("INSERT INTO training_record (session_id, exercise_name)"
                    + " VALUES (1, '未知训练动作')");
            statement.execute("PRAGMA user_version = 7");
        }
    }

    private static String jdbcUrl(Path file) {
        return "jdbc:sqlite:" + file.toAbsolutePath().toString().replace((char) 92, (char) 47);
    }

    private static int count(Connection connection, String sql, Object... values) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            bind(ps, values);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    private static String text(Connection connection, String sql, Object... values) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            bind(ps, values);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private static Map<String, Object> row(Connection connection, String sql, Object... values)
            throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            bind(ps, values);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                int columns = rs.getMetaData().getColumnCount();
                Map<String, Object> row = new java.util.LinkedHashMap<>();
                for (int i = 1; i <= columns; i++) {
                    row.put(rs.getMetaData().getColumnLabel(i), rs.getObject(i));
                }
                return row;
            }
        }
    }

    private static void bind(PreparedStatement ps, Object... values) throws SQLException {
        for (int i = 0; i < values.length; i++) {
            if (values[i] instanceof Integer integer) {
                ps.setInt(i + 1, integer);
            } else {
                ps.setString(i + 1, values[i] == null ? null : String.valueOf(values[i]));
            }
        }
    }

    private static String stringValue(Map<String, Object> row, String column) {
        Object value = row.get(column);
        return value == null ? null : String.valueOf(value);
    }

    private static int intValue(Map<String, Object> row, String column) {
        Object value = row.get(column);
        return value == null ? 0 : ((Number) value).intValue();
    }

    private static boolean tableExists(Connection connection, String table) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT name FROM sqlite_master WHERE type = 'table' AND name = ?")) {
            ps.setString(1, table);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static boolean indexExists(Connection connection, String index) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "SELECT name FROM sqlite_master WHERE type = 'index' AND name = ?")) {
            ps.setString(1, index);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }
}
