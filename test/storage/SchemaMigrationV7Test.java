package storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Date;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import util.StoragePaths;

/**
 * v6 → v7 迁移（M1-03）。
 *
 * <p>手工构造一个 v6 样本库（含旧数据）→ Database.initialize：
 * <ul>
 *   <li>PRAGMA user_version 升到当前常量（本用例覆盖 v6→v7 内联迁移 + v8 MigrationRunner），
 *       迁移前自动备份仍是 v6；</li>
 *   <li>training_set / training_session / diet_entry 新列存在，旧数据保留、新列取默认值（NULL 不伪造）；</li>
 *   <li>workout_session_draft 新表与 client_id 部分唯一索引存在；</li>
 *   <li>二次 initialize 幂等。</li>
 * </ul>
 */
class SchemaMigrationV7Test {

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
        createV6SampleDatabase(dataDir.resolve("fitness_analyzer.db"));
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    @Test
    @DisplayName("v6 样本库升级 v7：新列/新表/索引 + 旧数据保留 + 迁移前备份")
    void migratesV6SampleToV7() throws Exception {
        Database.initialize();

        // v7 迁移之后还有 v8 MigrationRunner；测试只锁定「库版本 = 当前常量」，
        // 避免每次结构升级都改这份历史迁移测试。
        assertEquals(Database.SCHEMA_VERSION, Database.getSchemaVersion());

        // 迁移前自动备份：备份文件仍是 v6 结构，并且带着旧数据
        Path backup = latestBackup();
        assertNotNull(backup, "迁移前应自动生成数据库备份");
        try (Connection backupConn = DriverManager.getConnection(jdbcUrl(backup));
             Statement stmt = backupConn.createStatement();
             ResultSet rs = stmt.executeQuery("PRAGMA user_version")) {
            assertTrue(rs.next());
            assertEquals(6, rs.getInt(1), "备份应保存迁移前的 v6 结构，而不是迁移后的 v7");
        }

        try (Connection conn = Database.getConnection()) {
            for (String column : List.of("client_id", "state", "revision", "completed_at")) {
                assertColumn(conn, "training_set", column);
            }
            for (String column : List.of("client_id", "status", "local_started_at", "ended_at", "zone_id", "revision")) {
                assertColumn(conn, "training_session", column);
            }
            for (String column : List.of("basis", "portion_grams", "completeness", "provenance")) {
                assertColumn(conn, "diet_entry", column);
            }
            assertTrue(tableExists(conn, "workout_session_draft"), "应创建 workout_session_draft 表");

            List<String> indexes = indexNames(conn);
            assertTrue(indexes.contains("ux_training_session_client_id"),
                    "training_session.client_id 应有部分唯一索引：" + indexes);
            assertTrue(indexes.contains("ux_training_set_client_id"),
                    "training_set.client_id 应有部分唯一索引：" + indexes);

            // 旧会话数据保留；新的可空列是 NULL，状态/版本取默认值
            try (Statement stmt = conn.createStatement();
                 ResultSet rs = stmt.executeQuery("""
                     SELECT title, duration, total_volume, client_id, status,
                            local_started_at, ended_at, zone_id, revision
                     FROM training_session
                     WHERE id = 1
                     """)) {
                assertTrue(rs.next(), "旧会话应保留");
                assertEquals("旧会话", rs.getString("title"));
                assertEquals(45, rs.getInt("duration"));
                assertEquals(1234.5, rs.getDouble("total_volume"), 1e-9);
                assertNull(rs.getString("client_id"), "旧数据 client_id 应为 NULL");
                assertEquals("COMPLETED", rs.getString("status"), "旧会话状态默认 COMPLETED");
                assertNull(rs.getString("local_started_at"), "旧数据时间线应为 NULL 而不是伪造值");
                assertNull(rs.getString("ended_at"));
                assertNull(rs.getString("zone_id"));
                assertEquals(1, rs.getInt("revision"));
            }

            // 旧训练组数据保留；新列默认值正确
            try (Statement stmt = conn.createStatement();
                 ResultSet rs = stmt.executeQuery("""
                     SELECT weight, reps, rpe, rir, rest_seconds, failed,
                            client_id, state, revision, completed_at
                     FROM training_set
                     WHERE id = 1
                     """)) {
                assertTrue(rs.next(), "旧训练组应保留");
                assertEquals(100.5, rs.getDouble("weight"), 1e-9);
                assertEquals(5, rs.getInt("reps"));
                assertEquals(8.0, rs.getDouble("rpe"), 1e-9);
                assertEquals(2.0, rs.getDouble("rir"), 1e-9);
                assertEquals(90, rs.getInt("rest_seconds"));
                assertNull(rs.getString("client_id"));
                assertEquals("COMPLETED", rs.getString("state"));
                assertEquals(1, rs.getInt("revision"));
                assertNull(rs.getString("completed_at"));
            }

            // 旧饮食数据保留；M1-10 预留列存在但为 NULL
            try (Statement stmt = conn.createStatement();
                 ResultSet rs = stmt.executeQuery("""
                     SELECT name, calories, basis, portion_grams, completeness, provenance
                     FROM diet_entry
                     WHERE id = 1
                     """)) {
                assertTrue(rs.next(), "旧饮食记录应保留");
                assertEquals("燕麦", rs.getString("name"));
                assertEquals(300.0, rs.getDouble("calories"), 1e-9);
                assertNull(rs.getString("basis"));
                assertNull(rs.getObject("portion_grams"));
                assertNull(rs.getString("completeness"));
                assertNull(rs.getString("provenance"));
            }

            assertEquals(1, count(conn, "SELECT COUNT(*) FROM training_session"));
            assertEquals(1, count(conn, "SELECT COUNT(*) FROM training_record"));
            assertEquals(1, count(conn, "SELECT COUNT(*) FROM training_set"));
            assertEquals(1, count(conn, "SELECT COUNT(*) FROM diet_entry"));
        }

        // 二次 initialize 幂等：版本不变、数据不丢、不会重复加列/建表
        Database.resetForTesting();
        Database.initialize();
        assertEquals(Database.SCHEMA_VERSION, Database.getSchemaVersion());
        try (Connection conn = Database.getConnection()) {
            assertEquals(1, count(conn, "SELECT COUNT(*) FROM training_session"));
            assertEquals(1, count(conn, "SELECT COUNT(*) FROM training_set"));
            assertEquals(1, count(conn, "SELECT COUNT(*) FROM diet_entry"));
            assertColumn(conn, "training_set", "completed_at");
        }
    }

    @Test
    @DisplayName("client_id 部分唯一索引：NULL 可重复，非 NULL 必须唯一")
    void clientIdIndexIsPartialUnique() throws Exception {
        Database.initialize();
        try (Connection conn = Database.getConnection()) {
            try (Statement stmt = conn.createStatement()) {
                stmt.executeUpdate(
                        "INSERT INTO training_session (user_id, plan_id, training_date) VALUES (1, 1, '2026-11-01')");
                stmt.executeUpdate(
                        "INSERT INTO training_session (user_id, plan_id, training_date) VALUES (1, 1, '2026-11-02')");
            }
            try (PreparedStatement pstmt = conn.prepareStatement(
                    "INSERT INTO training_session (user_id, plan_id, training_date, client_id) VALUES (1, 1, ?, ?)")) {
                pstmt.setDate(1, Date.valueOf("2026-11-03"));
                pstmt.setString(2, "session-client-duplicate");
                pstmt.executeUpdate();

                pstmt.setDate(1, Date.valueOf("2026-11-04"));
                assertThrows(SQLException.class, pstmt::executeUpdate,
                        "同一 client_id 的第二个会话应被部分唯一索引拒绝");
            }
        }
    }

    @Test
    @DisplayName("全新数据库直接建出 v7 结构（不依赖旧库迁移）")
    void freshDatabaseCreatesV7SchemaDirectly() throws Exception {
        Files.deleteIfExists(dataDir.resolve("fitness_analyzer.db"));

        Database.initialize();

        assertEquals(Database.SCHEMA_VERSION, Database.getSchemaVersion());
        try (Connection conn = Database.getConnection()) {
            assertColumn(conn, "training_set", "client_id");
            assertColumn(conn, "training_session", "status");
            assertColumn(conn, "diet_entry", "provenance");
            assertTrue(tableExists(conn, "workout_session_draft"));
            try (PreparedStatement pstmt = conn.prepareStatement("""
                    INSERT INTO workout_session_draft (session_key, plan_name, payload_json)
                    VALUES ('draft-fresh', '计划', '{}')
                    """)) {
                assertEquals(1, pstmt.executeUpdate());
            }
            try (Statement stmt = conn.createStatement();
                 ResultSet rs = stmt.executeQuery(
                         "SELECT revision FROM workout_session_draft WHERE session_key = 'draft-fresh'")) {
                assertTrue(rs.next());
                assertEquals(1, rs.getInt("revision"), "草稿默认 revision 应为 1");
            }
        }
    }

    // ---- 样本库与查询辅助 ----

    /** 按 v6 真实结构建一个最小样本库（只含迁移会碰到的表）。 */
    private static void createV6SampleDatabase(Path dbFile) throws Exception {
        Class.forName("org.sqlite.JDBC");
        try (Connection conn = DriverManager.getConnection(jdbcUrl(dbFile));
             Statement stmt = conn.createStatement()) {
            stmt.execute("""
                    CREATE TABLE training_plan (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        name TEXT NOT NULL,
                        description TEXT,
                        created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                    )
                    """);
            stmt.execute("""
                    CREATE TABLE training_session (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        user_id INTEGER NOT NULL,
                        plan_id INTEGER NOT NULL,
                        training_date DATE NOT NULL,
                        title TEXT NOT NULL DEFAULT '',
                        duration INTEGER,
                        total_volume REAL
                    )
                    """);
            stmt.execute("""
                    CREATE TABLE training_record (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        session_id INTEGER NOT NULL,
                        exercise_name TEXT NOT NULL,
                        rpe REAL DEFAULT 0,
                        velocity REAL DEFAULT 0,
                        rest_seconds INTEGER NOT NULL DEFAULT 0,
                        FOREIGN KEY (session_id) REFERENCES training_session(id) ON DELETE CASCADE
                    )
                    """);
            stmt.execute("""
                    CREATE TABLE training_set (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        record_id INTEGER NOT NULL,
                        set_order INTEGER NOT NULL,
                        weight REAL NOT NULL,
                        reps INTEGER NOT NULL,
                        warmup INTEGER NOT NULL DEFAULT 0,
                        rpe REAL,
                        rir REAL,
                        rest_seconds INTEGER NOT NULL DEFAULT 0,
                        failed INTEGER NOT NULL DEFAULT 0,
                        FOREIGN KEY (record_id) REFERENCES training_record(id) ON DELETE CASCADE
                    )
                    """);
            stmt.execute("""
                    CREATE TABLE diet_entry (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        entry_date DATE NOT NULL,
                        meal TEXT NOT NULL DEFAULT '',
                        name TEXT NOT NULL,
                        calories REAL NOT NULL DEFAULT 0,
                        protein REAL NOT NULL DEFAULT 0,
                        carbs REAL NOT NULL DEFAULT 0,
                        fat REAL NOT NULL DEFAULT 0
                    )
                    """);
            stmt.executeUpdate(
                    "INSERT INTO training_plan (name, description) VALUES ('迁移计划', 'v6 样本')");
            stmt.executeUpdate("""
                    INSERT INTO training_session (user_id, plan_id, training_date, title, duration, total_volume)
                    VALUES (1, 1, '2026-10-01', '旧会话', 45, 1234.5)
                    """);
            stmt.executeUpdate("""
                    INSERT INTO training_record (session_id, exercise_name, rpe, velocity, rest_seconds)
                    VALUES (1, '深蹲', 8, 0.5, 90)
                    """);
            stmt.executeUpdate("""
                    INSERT INTO training_set (record_id, set_order, weight, reps, warmup, rpe, rir, rest_seconds, failed)
                    VALUES (1, 1, 100.5, 5, 0, 8, 2, 90, 0)
                    """);
            stmt.executeUpdate("""
                    INSERT INTO diet_entry (entry_date, meal, name, calories, protein, carbs, fat)
                    VALUES ('2026-10-01', 'BREAKFAST', '燕麦', 300, 10, 50, 6)
                    """);
            stmt.execute("PRAGMA user_version = 6");
        }
    }

    private static String jdbcUrl(Path file) {
        return "jdbc:sqlite:" + file.toAbsolutePath().toString().replace('\\', '/');
    }

    private static void assertColumn(Connection conn, String table, String column) throws SQLException {
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("PRAGMA table_info(" + table + ")")) {
            List<String> columns = new ArrayList<>();
            while (rs.next()) {
                columns.add(rs.getString("name"));
                if (column.equalsIgnoreCase(rs.getString("name"))) {
                    return;
                }
            }
            throw new AssertionError("表 " + table + " 缺少列 " + column + "，现有列：" + columns);
        }
    }

    private static boolean tableExists(Connection conn, String table) throws SQLException {
        try (PreparedStatement pstmt = conn.prepareStatement(
                "SELECT name FROM sqlite_master WHERE type = 'table' AND name = ?")) {
            pstmt.setString(1, table);
            try (ResultSet rs = pstmt.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static List<String> indexNames(Connection conn) throws SQLException {
        List<String> names = new ArrayList<>();
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(
                     "SELECT name FROM sqlite_master WHERE type = 'index' AND name NOT LIKE 'sqlite_%'")) {
            while (rs.next()) {
                names.add(rs.getString(1));
            }
        }
        return names;
    }

    private static int count(Connection conn, String sql) throws SQLException {
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    /** 取备份目录里最新的一份启动备份。 */
    private static Path latestBackup() throws Exception {
        Path dir = StoragePaths.backupDir();
        if (!Files.isDirectory(dir)) {
            return null;
        }
        try (Stream<Path> stream = Files.list(dir)) {
            return stream.filter(path -> path.getFileName().toString().endsWith(".db"))
                    .max(Comparator.comparing(path -> path.getFileName().toString()))
                    .orElse(null);
        }
    }
}
