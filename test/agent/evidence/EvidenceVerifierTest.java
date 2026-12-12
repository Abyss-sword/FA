package agent.evidence;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.Database;
import util.StoragePaths;

import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.time.LocalDate;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 证据必须能解析到实际数据库记录。 */
class EvidenceVerifierTest {

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() throws Exception {
        Path data = tempDir.resolve("data");
        java.nio.file.Files.createDirectories(data);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, data.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    @Test
    @DisplayName("session/body/memory 证据解析到真实记录；不存在时 NOT_FOUND")
    void resolvesDatabaseRecords() throws Exception {
        LocalDate today = LocalDate.now();
        long millis = today.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
        Database.inTransaction(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO training_session(user_id, plan_id, training_date, title, status, client_id)"
                            + " VALUES (?,?,?,?,?,?)")) {
                ps.setLong(1, 1); ps.setLong(2, 1); ps.setLong(3, millis);
                ps.setString(4, "t"); ps.setString(5, "COMPLETED"); ps.setString(6, "client-x");
                ps.executeUpdate();
            }
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO body_data(user_id, date, weight) VALUES (?,?,?)")) {
                ps.setLong(1, 1); ps.setLong(2, millis); ps.setDouble(3, 80.0);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO agent_memory(id, profile_id, category, memory_key, value, confidence,"
                            + " created_at, updated_at, revision) VALUES (?,?,?,?,?,?,?,?,?)")) {
                ps.setString(1, "mem-1"); ps.setString(2, Database.DEFAULT_PROFILE_ID);
                ps.setString(3, "PREFERENCE"); ps.setString(4, "training_time");
                ps.setString(5, "早上"); ps.setString(6, "USER_CONFIRMED");
                ps.setString(7, "2026-12-01T00:00:00Z"); ps.setString(8, "2026-12-01T00:00:00Z");
                ps.setLong(9, 1);
                ps.executeUpdate();
            }
            return null;
        }, "seed evidence records");

        EvidenceVerifier verifier = new EvidenceVerifier();
        assertTrue(verifier.verify("session:client-x", null).verified());
        assertTrue(verifier.verify("session:" + today, null).verified());
        assertEquals(EvidenceVerifier.Status.NOT_FOUND,
                verifier.verify("body:1900-01-01", null).status());
        assertTrue(verifier.verify("body:" + today, null).verified());
        assertTrue(verifier.verify("memory:mem-1", null).verified());
        assertEquals(EvidenceVerifier.Status.NOT_FOUND,
                verifier.verify("memory:nope", null).status());
    }
}
