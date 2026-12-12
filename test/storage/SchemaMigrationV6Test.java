package storage;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import util.StoragePaths;

/** v6 迁移：把旧版本写在 velocity 字段里的休息秒数搬到 rest_seconds。 */
class SchemaMigrationV6Test {

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() {
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, tempDir.resolve("data").toString());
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
    void legacyVelocityBecomesRestSeconds() throws Exception {
        Database.initialize();
        int sessionId;
        try (Connection conn = Database.getConnection()) {
            try (PreparedStatement plan = conn.prepareStatement(
                    "INSERT INTO training_plan (name) VALUES ('迁移测试')");
                 Statement keys = conn.createStatement()) {
                plan.executeUpdate();
            }
            try (PreparedStatement session = conn.prepareStatement(
                    "INSERT INTO training_session (user_id, plan_id, training_date) VALUES (1, 1, '2026-11-01')");
                 Statement keys = conn.createStatement()) {
                session.executeUpdate();
            }
            try (Statement stmt = conn.createStatement();
                 ResultSet rs = stmt.executeQuery("SELECT MAX(id) FROM training_session")) {
                sessionId = rs.next() ? rs.getInt(1) : 0;
            }
            try (PreparedStatement record = conn.prepareStatement(
                    "INSERT INTO training_record (session_id, exercise_name, rpe, velocity, rest_seconds) VALUES (?, ?, 8, ?, 0)")) {
                record.setInt(1, sessionId);
                record.setString(2, "卧推");
                record.setDouble(3, 90);
                record.executeUpdate();
                record.setString(2, "深蹲");
                record.setDouble(3, 0.5);
                record.executeUpdate();
            }
            try (Statement stmt = conn.createStatement()) {
                stmt.execute("PRAGMA user_version = 5");
            }
        }

        Database.resetForTesting();
        Database.initialize();

        try (Connection conn = Database.getConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(
                     "SELECT exercise_name, velocity, rest_seconds FROM training_record ORDER BY id")) {
            rs.next();
            assertEquals("卧推", rs.getString("exercise_name"));
            assertEquals(0.0, rs.getDouble("velocity"), 0.0001, "迁移后 velocity 应清零");
            assertEquals(90, rs.getInt("rest_seconds"), "休息秒数应搬到 rest_seconds");
            rs.next();
            assertEquals("深蹲", rs.getString("exercise_name"));
            assertEquals(0.5, rs.getDouble("velocity"), 0.0001, "正常动作速度不应被改写");
            assertEquals(0, rs.getInt("rest_seconds"));
        }
        assertEquals(Database.SCHEMA_VERSION, Database.getSchemaVersion());
    }
}
