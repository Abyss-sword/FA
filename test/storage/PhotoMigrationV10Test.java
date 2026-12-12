package storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import storage.migration.MigrationVerifier;
import storage.migration.V10PhotoMigration;
import util.StoragePaths;

/**
 * v10 照片库迁移（M3 PH-01）：真实临时 SQLite 覆盖
 * v9→v10 数据保留、新表/索引、pre-v10 备份、fresh 库直接 v10、重复执行幂等与 verify 诊断。
 */
class PhotoMigrationV10Test {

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
    @DisplayName("v9 库升级最新结构：v10 表/索引与 v11 记忆表出现、业务数据不丢、pre-v10 备份、verify 通过")
    void upgradesV9DatabasePreservingData() throws Exception {
        Path databaseFile = dataDir.resolve("fitness_analyzer.db");
        createV7SampleDatabase(databaseFile);
        Database.initialize();
        assertEquals(Database.SCHEMA_VERSION, Database.getSchemaVersion());

        // 模拟“真实用户库还停在 v9”的状态：移除 v10/v11 结构与日志，回退 user_version。
        try (Connection raw = DriverManager.getConnection(jdbcUrl(databaseFile));
             Statement statement = raw.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS progress_photo");
            statement.execute("DROP TABLE IF EXISTS agent_memory");
            statement.execute("DELETE FROM migration_log WHERE version IN (10, 11)");
            statement.execute("PRAGMA user_version = 9");
        }
        Database.resetForTesting();
        clearMigrationBackups();
        Database.initialize();

        assertEquals(Database.SCHEMA_VERSION, Database.getSchemaVersion(),
                "v9 应推进 user_version 到当前最新版本");
        try (Connection connection = Database.getConnection()) {
            assertTrue(tableExists(connection, "progress_photo"), "应创建 v10 表 progress_photo");
            assertTrue(indexExists(connection, "idx_progress_photo_date"), "应创建时间轴索引");
            assertTrue(indexExists(connection, "idx_progress_photo_view"), "应创建视角索引");
            assertEquals(1, count(connection, "SELECT COUNT(*) FROM training_plan"),
                    "v9→v10 不应丢旧计划");
            assertEquals(1, count(connection, "SELECT COUNT(*) FROM training_session"),
                    "v9→v10 不应丢旧会话");
            assertEquals(1, count(connection, "SELECT COUNT(*) FROM training_set"),
                    "v9→v10 不应丢组数据");
            assertEquals(1154, count(connection,
                    "SELECT COUNT(*) FROM exercise WHERE source = 'BUILTIN'"),
                    "v9 动作库数据应保留");
            assertEquals(0, count(connection, "SELECT COUNT(*) FROM progress_photo"),
                    "迁移只建结构，不伪造照片行");
            assertEquals(1, count(connection,
                    "SELECT COUNT(*) FROM migration_log WHERE version = ? AND status = ?", 10,
                    "SUCCESS"), "v10 应有成功迁移日志");
            assertTrue(tableExists(connection, "agent_memory"), "应创建 v11 表 agent_memory");
            assertEquals(1, count(connection,
                    "SELECT COUNT(*) FROM migration_log WHERE version = ? AND status = ?", 11,
                    "SUCCESS"), "v11 应有成功迁移日志");
            assertTrue(MigrationVerifier.verify(connection).isEmpty(),
                    () -> "v10 迁移后 verify 应通过：" + MigrationVerifier.verify(connection));
        }

        Path backup = latestMigrationBackup("pre-v10-");
        assertNotNull(backup, "v10 迁移前应生成一致性快照");
        assertEquals(9, userVersion(backup), "pre-v10 备份应保存 v9 结构");
        assertEquals(1, tableRowCount(backup, "training_plan"), "备份应带迁移前数据");
    }

    @Test
    @DisplayName("空库直接建 v11：v10 照片表/列/索引与 v11 记忆表齐全、verify 通过、二次初始化幂等")
    void freshDatabaseCreatesV10Structure() throws Exception {
        Database.initialize();

        assertTrue(Database.SCHEMA_VERSION >= 11);
        assertEquals(Database.SCHEMA_VERSION, Database.getSchemaVersion());
        try (Connection connection = Database.getConnection()) {
            assertTrue(tableExists(connection, "progress_photo"), "应创建 v10 表");
            for (String column : List.of("id", "uuid", "photo_date", "view", "condition_json",
                    "encrypted_path", "thumb_path", "width", "height", "sha256", "note",
                    "created_at", "deleted_at")) {
                assertTrue(columnExists(connection, "progress_photo", column),
                        "应创建 v10 列：" + column);
            }
            assertTrue(indexExists(connection, "idx_progress_photo_date"));
            assertTrue(indexExists(connection, "idx_progress_photo_view"));
            assertTrue(tableExists(connection, "agent_memory"), "应创建 v11 表");
            assertTrue(indexExists(connection, "ux_agent_memory_profile_category_key"),
                    "应创建 v11 唯一索引");
            assertTrue(MigrationVerifier.verify(connection).isEmpty(),
                    () -> "空库 v11 verify 应通过：" + MigrationVerifier.verify(connection));
        }

        // 二次初始化：版本不变、日志不重复、结构仍在。
        Database.resetForTesting();
        // 第二次迁移前清掉第一批备份，避免新增 v13/v14 后备份轮换把 pre-v10 删掉，
        // 保证本测试验证的正是 v9→v10 的迁移前快照。
        clearMigrationBackups();
        Database.initialize();
        assertEquals(Database.SCHEMA_VERSION, Database.getSchemaVersion());
        try (Connection connection = Database.getConnection()) {
            assertEquals(1, count(connection,
                    "SELECT COUNT(*) FROM migration_log WHERE version = ? AND status = ?",
                    Database.SCHEMA_VERSION, "SUCCESS"), "当前版本成功日志应恰好一条");
            assertTrue(MigrationVerifier.verify(connection).isEmpty());
        }
    }

    @Test
    @DisplayName("v10 迁移重复执行幂等：已有照片行不丢、索引不重复、verify 通过")
    void reapplyingV10IsIdempotent() throws Exception {
        Database.initialize();
        String uuid = UUID.randomUUID().toString();
        try (Connection connection = Database.getConnection()) {
            insert(connection, "INSERT INTO progress_photo (uuid, photo_date, \"view\", encrypted_path,"
                            + " created_at) VALUES (?, ?, ?, ?, ?)", uuid, "2026-11-30", "FRONT",
                    "photos/vault/" + uuid + ".fapv", Instant.now().toString());
        }

        V10PhotoMigration migration = new V10PhotoMigration();
        try (Connection connection = Database.getConnection()) {
            migration.apply(connection);
            migration.apply(connection);
            assertEquals(1, count(connection, "SELECT COUNT(*) FROM progress_photo"),
                    "重复执行迁移不应丢照片行");
            assertEquals(Database.SCHEMA_VERSION, MigrationVerifier.readUserVersion(connection));
            assertTrue(MigrationVerifier.verify(connection).isEmpty(),
                    () -> "重复执行后 verify 应通过：" + MigrationVerifier.verify(connection));
        }
    }

    @Test
    @DisplayName("verify 能发现 v10 缺索引与非法视角行")
    void verifierReportsV10Problems() throws Exception {
        Database.initialize();
        try (Connection connection = Database.getConnection()) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("DROP INDEX idx_progress_photo_view");
            }
            List<String> missing = MigrationVerifier.verify(connection);
            assertTrue(missing.stream().anyMatch(problem -> problem.contains("v10 索引")),
                    "缺索引应被 verify 报告：" + missing);

            V10PhotoMigration.createIndexes(connection);
            String uuid = UUID.randomUUID().toString();
            insert(connection, "INSERT INTO progress_photo (uuid, photo_date, \"view\", encrypted_path,"
                            + " created_at) VALUES (?, ?, ?, ?, ?)", uuid, "2026-11-30", "SIDE_WAY",
                    "photos/vault/" + uuid + ".fapv", Instant.now().toString());
            List<String> badRows = MigrationVerifier.verify(connection);
            assertTrue(badRows.stream().anyMatch(problem -> problem.contains("view 缺失或非法")),
                    "非法视角应被 verify 报告：" + badRows);
        }
    }

    // ---- 样本库与查询辅助 ----

    /** 最小 v7 样本：只建带数据的表，其余表由 createSchema 建空表。 */
    private static void createV7SampleDatabase(Path databaseFile) throws Exception {
        try (Connection connection = DriverManager.getConnection(jdbcUrl(databaseFile));
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE training_plan (id INTEGER PRIMARY KEY AUTOINCREMENT,"
                    + " name TEXT NOT NULL, description TEXT, created_at TIMESTAMP)");
            statement.execute("CREATE TABLE plan_exercise (id INTEGER PRIMARY KEY AUTOINCREMENT,"
                    + " plan_id INTEGER NOT NULL, sort_order INTEGER NOT NULL, name TEXT NOT NULL,"
                    + " muscle_group TEXT NOT NULL, exercise_type TEXT NOT NULL)");
            statement.execute("CREATE TABLE training_session (id INTEGER PRIMARY KEY AUTOINCREMENT,"
                    + " user_id INTEGER NOT NULL, plan_id INTEGER NOT NULL, training_date DATE NOT NULL,"
                    + " title TEXT)");
            statement.execute("CREATE TABLE training_record (id INTEGER PRIMARY KEY AUTOINCREMENT,"
                    + " session_id INTEGER NOT NULL, exercise_name TEXT NOT NULL, rpe REAL DEFAULT 0,"
                    + " velocity REAL DEFAULT 0, rest_seconds INTEGER NOT NULL DEFAULT 0)");
            statement.execute("CREATE TABLE training_set (id INTEGER PRIMARY KEY AUTOINCREMENT,"
                    + " record_id INTEGER NOT NULL, set_order INTEGER NOT NULL, weight REAL NOT NULL,"
                    + " reps INTEGER NOT NULL, warmup INTEGER DEFAULT 0, rpe REAL, rir REAL,"
                    + " rest_seconds INTEGER DEFAULT 0, failed INTEGER DEFAULT 0)");
            statement.execute("CREATE TABLE diet_entry (id INTEGER PRIMARY KEY AUTOINCREMENT,"
                    + " entry_date DATE, meal TEXT, name TEXT, calories REAL, protein REAL,"
                    + " carbs REAL, fat REAL)");
            statement.execute("CREATE TABLE body_data (id INTEGER PRIMARY KEY AUTOINCREMENT,"
                    + " user_id INTEGER, date DATE, weight REAL)");
            statement.execute("INSERT INTO training_plan (name, description) VALUES ('迁移计划A', 'v10 样本')");
            statement.execute("INSERT INTO plan_exercise (plan_id, sort_order, name, muscle_group,"
                    + " exercise_type) VALUES (1, 1, '深蹲', 'LEGS', 'WEIGHTED')");
            statement.execute("INSERT INTO training_session (user_id, plan_id, training_date, title)"
                    + " VALUES (1, 1, '2026-10-01', '旧会话')");
            statement.execute("INSERT INTO training_record (session_id, exercise_name, rpe)"
                    + " VALUES (1, '深蹲', 8.0)");
            statement.execute("INSERT INTO training_set (record_id, set_order, weight, reps, rpe)"
                    + " VALUES (1, 1, 100.5, 5, 8.0)");
            statement.execute("INSERT INTO diet_entry (entry_date, meal, name, calories)"
                    + " VALUES ('2026-10-01', 'BREAKFAST', '燕麦', 300.0)");
            statement.execute("INSERT INTO body_data (user_id, date, weight) VALUES (1, '2026-10-01', 70.0)");
            statement.execute("PRAGMA user_version = 7");
        }
    }

    private static void insert(Connection connection, String sql, Object... values)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) {
                statement.setObject(i + 1, values[i]);
            }
            statement.executeUpdate();
        }
    }

    private static long count(Connection connection, String sql, Object... values)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) {
                statement.setObject(i + 1, values[i]);
            }
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? rs.getLong(1) : -1L;
            }
        }
    }

    private static boolean tableExists(Connection connection, String table) throws SQLException {
        return exists(connection, "table", table);
    }

    private static boolean indexExists(Connection connection, String index) throws SQLException {
        return exists(connection, "index", index);
    }

    private static boolean exists(Connection connection, String type, String name)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT name FROM sqlite_master WHERE type = ? AND name = ?")) {
            statement.setString(1, type);
            statement.setString(2, name);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static boolean columnExists(Connection connection, String table, String column)
            throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (rs.next()) {
                if (column.equalsIgnoreCase(rs.getString("name"))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int userVersion(Path databaseFile) throws SQLException {
        try (Connection connection = DriverManager.getConnection(jdbcUrl(databaseFile));
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("PRAGMA user_version")) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    private static int tableRowCount(Path databaseFile, String table) throws SQLException {
        try (Connection connection = DriverManager.getConnection(jdbcUrl(databaseFile));
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    private static void clearMigrationBackups() throws Exception {
        Path directory = StoragePaths.migrationBackupDir();
        if (!Files.isDirectory(directory)) return;
        try (Stream<Path> stream = Files.list(directory)) {
            for (Path path : stream.toList()) {
                if (path.getFileName().toString().endsWith(".db")) Files.deleteIfExists(path);
            }
        }
    }

    private static Path latestMigrationBackup(String prefix) throws Exception {
        Path directory = StoragePaths.migrationBackupDir();
        if (!Files.isDirectory(directory)) {
            return null;
        }
        try (Stream<Path> stream = Files.list(directory)) {
            return stream
                    .filter(path -> path.getFileName().toString().startsWith(prefix))
                    .filter(path -> path.getFileName().toString().endsWith(".db"))
                    .filter(path -> !path.getFileName().toString().contains("rehearsal"))
                    .max(Comparator.comparing(path -> path.getFileName().toString()))
                    .orElse(null);
        }
    }

    private static String jdbcUrl(Path databaseFile) {
        return "jdbc:sqlite:" + databaseFile.toAbsolutePath().toString().replace((char) 92, (char) 47);
    }
}
