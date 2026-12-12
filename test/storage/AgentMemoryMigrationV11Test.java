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
import storage.migration.V11AgentMemoryMigration;
import util.StoragePaths;

/**
 * v11 Agent 长期记忆迁移（M4 MEM-01）：真实临时 SQLite 覆盖
 * v10→v11 数据保留、新表/唯一索引、pre-v11 备份、fresh v11、重复执行幂等与 verify 诊断。
 */
class AgentMemoryMigrationV11Test {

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
    @DisplayName("空库直接建 v11：agent_memory 表/列/索引齐全、迁移日志成功、verify 通过、二次初始化幂等")
    void freshDatabaseCreatesV11Structure() throws Exception {
        Database.initialize();

        assertTrue(Database.SCHEMA_VERSION >= 11);
        assertEquals(Database.SCHEMA_VERSION, Database.getSchemaVersion());
        try (Connection connection = Database.getConnection()) {
            assertTrue(tableExists(connection, "agent_memory"), "应创建 v11 表 agent_memory");
            for (String column : List.of("id", "profile_id", "category", "memory_key", "value",
                    "source", "confidence", "created_at", "updated_at", "deleted_at", "revision")) {
                assertTrue(columnExists(connection, "agent_memory", column),
                        "应创建 v11 列：" + column);
            }
            assertTrue(indexExists(connection, "ux_agent_memory_profile_category_key"),
                    "应创建唯一身份索引");
            assertTrue(indexExists(connection, "idx_agent_memory_profile_updated"),
                    "应创建档案列表索引");
            assertEquals(0, count(connection, "SELECT COUNT(*) FROM agent_memory"),
                    "迁移只建结构，不应伪造记忆行");
            assertEquals(1, count(connection,
                    "SELECT COUNT(*) FROM migration_log WHERE version = ? AND status = ?", 11,
                    "SUCCESS"), "v11 应有成功迁移日志");
            assertTrue(MigrationVerifier.verify(connection).isEmpty(),
                    () -> "空库 v11 verify 应通过：" + MigrationVerifier.verify(connection));
        }

        Database.resetForTesting();
        Database.initialize();
        assertEquals(Database.SCHEMA_VERSION, Database.getSchemaVersion());
        try (Connection connection = Database.getConnection()) {
            assertEquals(1, count(connection,
                    "SELECT COUNT(*) FROM migration_log WHERE version = ? AND status = ?", 11,
                    "SUCCESS"), "v11 成功日志应恰好一条");
            assertTrue(MigrationVerifier.verify(connection).isEmpty());
        }
    }

    @Test
    @DisplayName("模拟 v10 库升级 v11：业务数据不丢、pre-v11 备份、记忆表出现、verify 通过")
    void upgradesV10DatabasePreservingData() throws Exception {
        Database.initialize();
        try (Connection connection = Database.getConnection()) {
            insert(connection, "INSERT INTO training_plan(name, uuid, profile_id) VALUES (?,?,?)",
                    "迁移保留计划", UUID.randomUUID().toString(), Database.DEFAULT_PROFILE_ID);
        }

        // 模拟“真实用户库还停在 v10”：移除 v11 结构与日志，回退 user_version。
        try (Connection raw = DriverManager.getConnection(jdbcUrl(dataDir.resolve("fitness_analyzer.db")));
             Statement statement = raw.createStatement()) {
            statement.execute("DROP TABLE IF EXISTS agent_memory");
            statement.execute("DELETE FROM migration_log WHERE version = 11");
            statement.execute("PRAGMA user_version = 10");
        }
        Database.resetForTesting();
        Database.initialize();

        assertEquals(Database.SCHEMA_VERSION, Database.getSchemaVersion(),
                "v10→v11 应推进 user_version");
        try (Connection connection = Database.getConnection()) {
            assertTrue(tableExists(connection, "agent_memory"), "应创建 v11 表");
            assertTrue(indexExists(connection, "ux_agent_memory_profile_category_key"));
            assertEquals(1, count(connection, "SELECT COUNT(*) FROM training_plan"),
                    "v10→v11 不应丢旧计划");
            assertEquals(1, count(connection,
                    "SELECT COUNT(*) FROM migration_log WHERE version = ? AND status = ?", 11,
                    "SUCCESS"), "v11 应有成功迁移日志");
            assertTrue(MigrationVerifier.verify(connection).isEmpty(),
                    () -> "v11 迁移后 verify 应通过：" + MigrationVerifier.verify(connection));
        }

        Path backup = latestMigrationBackup("pre-v11-");
        assertNotNull(backup, "v11 迁移前应生成一致性快照");
        assertEquals(10, userVersion(backup), "pre-v11 备份应保存 v10 结构");
        assertEquals(1, tableRowCount(backup, "training_plan"), "备份应带迁移前数据");
    }

    @Test
    @DisplayName("v11 迁移重复执行幂等：已有记忆行不丢、索引不重复、verify 通过")
    void reapplyingV11IsIdempotent() throws Exception {
        Database.initialize();
        String id = UUID.randomUUID().toString();
        String now = Instant.now().toString();
        try (Connection connection = Database.getConnection()) {
            insert(connection, "INSERT INTO agent_memory(id, profile_id, category, memory_key,"
                            + " value, source, confidence, created_at, updated_at, revision)"
                            + " VALUES (?,?,?,?,?,?,?,?,?,?)",
                    id, Database.DEFAULT_PROFILE_ID, "PREFERENCE", "preferred_equipment", "杠铃",
                    "用户设置", "USER_CONFIRMED", now, now, 1);
        }

        V11AgentMemoryMigration migration = new V11AgentMemoryMigration();
        try (Connection connection = Database.getConnection()) {
            migration.apply(connection);
            migration.apply(connection);
            assertEquals(1, count(connection, "SELECT COUNT(*) FROM agent_memory"),
                    "重复执行迁移不应丢记忆行");
            assertEquals(Database.SCHEMA_VERSION, MigrationVerifier.readUserVersion(connection));
            assertTrue(MigrationVerifier.verify(connection).isEmpty(),
                    () -> "重复执行后 verify 应通过：" + MigrationVerifier.verify(connection));
        }
    }

    @Test
    @DisplayName("verify 能发现 v11 缺唯一索引与非法记忆行")
    void verifierReportsV11Problems() throws Exception {
        Database.initialize();
        try (Connection connection = Database.getConnection()) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("DROP INDEX ux_agent_memory_profile_category_key");
            }
            List<String> missing = MigrationVerifier.verify(connection);
            assertTrue(missing.stream().anyMatch(problem -> problem.contains("v11 索引")),
                    "缺索引应被 verify 报告：" + missing);

            V11AgentMemoryMigration.createIndexes(connection);
            String now = Instant.now().toString();
            insert(connection, "INSERT INTO agent_memory(id, profile_id, category, memory_key,"
                            + " value, source, confidence, created_at, updated_at, revision)"
                            + " VALUES (?,?,?,?,?,?,?,?,?,?)",
                    UUID.randomUUID().toString(), Database.DEFAULT_PROFILE_ID, "PREFERENCE", "",
                    "", null, "", now, now, 0);
            List<String> badRows = MigrationVerifier.verify(connection);
            assertTrue(badRows.stream().anyMatch(problem ->
                            problem.contains("category/memory_key 为空")
                                    || problem.contains("revision < 1")),
                    "非法记忆行应被 verify 报告：" + badRows);
        }
    }

    // ---- 查询辅助 ----

    private static void insert(Connection connection, String sql, Object... values) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) {
                statement.setObject(i + 1, values[i]);
            }
            statement.executeUpdate();
        }
    }

    private static long count(Connection connection, String sql, Object... values) throws SQLException {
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

    private static boolean exists(Connection connection, String type, String name) throws SQLException {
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

    private static Path latestMigrationBackup(String prefix) throws Exception {
        Path directory = StoragePaths.migrationBackupDir();
        if (!Files.isDirectory(directory)) {
            return null;
        }
        try (Stream<Path> stream = Files.list(directory)) {
            return stream.filter(path -> path.getFileName().toString().startsWith(prefix))
                    .filter(path -> path.getFileName().toString().endsWith(".db"))
                    .filter(path -> !path.getFileName().toString().contains("rehearsal"))
                    .max(Comparator.comparing(path -> path.getFileName().toString()))
                    .orElse(null);
        }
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

    private static String jdbcUrl(Path databaseFile) {
        return "jdbc:sqlite:" + databaseFile.toAbsolutePath().toString().replace((char) 92, (char) 47);
    }
}
