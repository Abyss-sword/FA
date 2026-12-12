package storage;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import util.StoragePaths;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** RC3 迁移验收：只复制真实数据库副本并在副本上升级，不修改用户真实数据。 */
class RealDatabaseCopyMigrationTest {

    @TempDir Path tempDir;

    @BeforeEach
    void setUp() {
        Database.resetForTesting();
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    @Test
    @DisplayName("RC3：真实数据库副本升级到 v19，完整性/行数保留")
    void copiesRealDatabaseAndMigrates() throws Exception {
        String appData = System.getenv("APPDATA");
        Path real = appData == null ? null
                : Path.of(appData, "FitnessAnalyzer", "fitness_analyzer.db");
        assumeTrue(real != null && Files.isRegularFile(real),
                "当前环境没有可复制的真实数据库，跳过");
        Path data = tempDir.resolve("copy");
        Files.createDirectories(data);
        Path copy = data.resolve("fitness_analyzer.db");
        Files.copy(real, copy, StandardCopyOption.REPLACE_EXISTING);
        for (String suffix : new String[] {"-wal", "-shm"}) {
            Path side = Path.of(real + suffix);
            if (Files.isRegularFile(side)) {
                Files.copy(side, Path.of(copy + suffix), StandardCopyOption.REPLACE_EXISTING);
            }
        }
        long sourceSessions = tableCount(copy, "training_session");
        long sourceSets = tableCount(copy, "training_set");
        prepareV18Copy(copy);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, data.toString());
        StoragePaths.resetForTesting();
        Database.initialize();
        assertEquals(Database.SCHEMA_VERSION, Database.getSchemaVersion());
        try (Connection connection = Database.getConnection();
             Statement statement = connection.createStatement()) {
            try (ResultSet rs = statement.executeQuery("PRAGMA integrity_check")) {
                assertTrue(rs.next());
                assertEquals("ok", rs.getString(1));
            }
            try (ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM training_session")) {
                assertEquals(sourceSessions, rs.getLong(1), "训练会话行数必须保留");
            }
            try (ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM training_set")) {
                assertEquals(sourceSets, rs.getLong(1), "训练组行数必须保留");
            }
            try (ResultSet rs = statement.executeQuery(
                    "SELECT COUNT(*) FROM migration_log WHERE version = 19")) {
                assertTrue(rs.getLong(1) > 0, "应记录 v19 后续迁移");
            }
            try (ResultSet rs = statement.executeQuery(
                    "SELECT COUNT(*) FROM migration_log WHERE version = 20")) {
                assertTrue(rs.getLong(1) > 0, "应记录 v20 后续迁移");
            }
            try (ResultSet rs = statement.executeQuery(
                    "SELECT COUNT(*) FROM adaptive_prescription_snapshot")) {
                assertEquals(0, rs.getLong(1), "新快照表应为空而不是伪造历史");
            }
        }
    }

    /** 将副本归一为 v18 结构，明确覆盖 V18 → V19 后续迁移；源库不被修改。 */
    private static void prepareV18Copy(Path copy) throws Exception {
        try (Connection connection = DriverManager.getConnection(
                "jdbc:sqlite:" + copy.toAbsolutePath().toString().replace('\\', '/'));
             Statement statement = connection.createStatement()) {
            int version = 0;
            try (ResultSet rs = statement.executeQuery("PRAGMA user_version")) {
                if (rs.next()) version = rs.getInt(1);
            }
            if (version <= 18) return;
            statement.execute("DROP TABLE IF EXISTS adaptive_prescription_snapshot");
            dropColumn(statement, "training_session", "source_workout_uuid");
            dropColumn(statement, "training_session", "source_prescription_revision");
            dropColumn(statement, "outcome_evaluation", "execution_deadline");
            dropColumn(statement, "training_session", "source_planned_date");
            try { statement.execute("DELETE FROM migration_log WHERE version >= 19"); }
            catch (Exception ignored) { }
            statement.execute("PRAGMA user_version = 18");
        }
    }

    private static void dropColumn(Statement statement, String table, String column) {
        try {
            statement.execute("ALTER TABLE " + table + " DROP COLUMN " + column);
        } catch (Exception ignored) {
            // 旧 SQLite 不支持 DROP COLUMN 时保留列；user_version 仍可驱动 v19 幂等迁移。
        }
    }

    private static long tableCount(Path database, String table) throws Exception {
        try (Connection connection = DriverManager.getConnection(
                "jdbc:sqlite:" + database.toAbsolutePath().toString().replace('\\', '/'));
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
            return rs.next() ? rs.getLong(1) : 0;
        }
    }
}
