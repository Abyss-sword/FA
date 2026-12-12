package application.data;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.Database;
import storage.StorageException;
import util.StoragePaths;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** 3.3 硬化 A：UUID 回填的备份、隔离演练、复核与回滚边界。 */
class RecordUuidBackfillServiceTest {

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() throws Exception {
        Files.createDirectories(tempDir.resolve("data"));
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, tempDir.resolve("data").toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        seedRows();
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    @Test
    @DisplayName("演练生成备份与临时库并校验，但绝不修改真实库")
    void rehearsalDoesNotTouchRealDatabase() {
        RecordUuidBackfillService service = new RecordUuidBackfillService();
        RecordUuidBackfillService.Rehearsal rehearsal = service.rehearse();

        assertTrue(rehearsal.valid());
        assertEquals(2, rehearsal.missingRows());
        assertTrue(Files.isRegularFile(rehearsal.backup()), "必须存在一致性备份：" + rehearsal.backup());
        assertTrue(Files.isRegularFile(rehearsal.rehearsalDb()), "必须保留演练临时库");
        assertTrue(rehearsal.backup().toString().contains("backup"));
        assertEquals(RecordUuidBackfillService.checksumOf(rehearsal.backup()), rehearsal.checksum());
        assertTrue(rehearsal.detailJson().contains("\"validated\":true"), rehearsal.detailJson());

        assertEquals(2, service.missingRowCount(), "演练后真实库缺行数必须不变");
        assertEquals(List.of("keep-uuid"), existingUuids());
    }

    @Test
    @DisplayName("execute 复核通过后回填真实库且幂等：行数不变、UUID 唯一、已有 UUID 保留")
    void executeBackfillsAndIsRepeatable() {
        RecordUuidBackfillService service = new RecordUuidBackfillService();
        RecordUuidBackfillService.Rehearsal first = service.rehearse();
        RecordUuidBackfillService.Result result = service.execute(first);

        assertEquals(2, result.updated());
        assertEquals(first.checksum(), result.checksum());
        assertEquals(0, service.missingRowCount());
        assertEquals(3, totalRecords());
        List<String> uuids = allUuids();
        Set<String> unique = new HashSet<>(uuids);
        assertEquals(3, unique.size(), "回填后 UUID 必须唯一");
        assertTrue(uuids.contains("keep-uuid"), "已存在的 UUID 不能被改写");

        RecordUuidBackfillService.Rehearsal second = service.rehearse();
        assertEquals(0, second.missingRows());
        assertEquals(0, service.execute(second).updated(), "二次回填应为幂等空操作");
        assertEquals(0, service.missingRowCount());
    }

    @Test
    @DisplayName("备份校验和不一致 → 拒绝执行，真实库不写入")
    void tamperedChecksumRefusesExecution() {
        RecordUuidBackfillService service = new RecordUuidBackfillService();
        RecordUuidBackfillService.Rehearsal rehearsal = service.rehearse();
        RecordUuidBackfillService.Rehearsal tampered = new RecordUuidBackfillService.Rehearsal(
                rehearsal.rehearsalId(), rehearsal.missingRows(), rehearsal.backup(),
                rehearsal.rehearsalDb(), "0".repeat(64), rehearsal.detailJson());
        assertThrows(StorageException.class, () -> service.execute(tampered));
        assertEquals(2, service.missingRowCount(), "复核失败不得写真实库");
    }

    @Test
    @DisplayName("演练后真实库缺行数变化 → 拒绝执行并保留原数据")
    void changedMissingRowsRefusesExecution() {
        RecordUuidBackfillService service = new RecordUuidBackfillService();
        RecordUuidBackfillService.Rehearsal rehearsal = service.rehearse();
        Database.inTransaction(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO training_record(session_id, exercise_name, uuid) VALUES (1, '新动作', NULL)")) {
                ps.executeUpdate();
            }
            return null;
        }, "追加缺 UUID 记录失败");
        assertThrows(StorageException.class, () -> service.execute(rehearsal));
        assertEquals(3, service.missingRowCount(), "复核失败不得写真实库");
    }

    @Test
    @DisplayName("演练详情自相矛盾（validated=false）→ 拒绝执行，真实库不写入")
    void inconsistentDetailRefusesExecution() {
        RecordUuidBackfillService service = new RecordUuidBackfillService();
        RecordUuidBackfillService.Rehearsal rehearsal = service.rehearse();
        RecordUuidBackfillService.Rehearsal tampered = new RecordUuidBackfillService.Rehearsal(
                rehearsal.rehearsalId(), rehearsal.missingRows(), rehearsal.backup(),
                rehearsal.rehearsalDb(), rehearsal.checksum(),
                "{\"rehearsalId\":\"" + rehearsal.rehearsalId() + "\",\"validated\":false}");
        assertThrows(StorageException.class, () -> service.execute(tampered));
        assertEquals(2, service.missingRowCount());
    }

    @Test
    @DisplayName("备份文件缺失 → 拒绝执行")
    void missingBackupRefusesExecution() throws Exception {
        RecordUuidBackfillService service = new RecordUuidBackfillService();
        RecordUuidBackfillService.Rehearsal rehearsal = service.rehearse();
        Files.delete(rehearsal.backup());
        assertThrows(StorageException.class, () -> service.execute(rehearsal));
        assertEquals(2, service.missingRowCount());
    }

    private static void seedRows() {
        Database.inTransaction(connection -> {
            try (PreparedStatement plan = connection.prepareStatement(
                    "INSERT INTO training_plan(name) VALUES ('回填计划')");
                 PreparedStatement session = connection.prepareStatement(
                         "INSERT INTO training_session(user_id, plan_id, training_date, title) "
                                 + "VALUES (1, 1, '2026-12-01', '回填训练')");
                 PreparedStatement record = connection.prepareStatement(
                         "INSERT INTO training_record(session_id, exercise_name) VALUES (?, ?)")) {
                plan.executeUpdate();
                session.executeUpdate();
                for (String name : new String[] {"卧推", "深蹲", "硬拉"}) {
                    record.setInt(1, 1);
                    record.setString(2, name);
                    record.addBatch();
                }
                record.executeBatch();
            }
            try (PreparedStatement update = connection.prepareStatement(
                    "UPDATE training_record SET uuid='keep-uuid' WHERE exercise_name='硬拉'")) {
                update.executeUpdate();
            }
            return null;
        }, "写入回填测试数据失败");
    }

    private static int totalRecords() {
        try (var connection = Database.getConnection();
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM training_record")) {
            return rs.next() ? rs.getInt(1) : -1;
        } catch (java.sql.SQLException e) {
            throw new AssertionError("统计行数失败", e);
        }
    }

    private static List<String> allUuids() {
        List<String> values = new ArrayList<>();
        try (var connection = Database.getConnection();
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(
                     "SELECT uuid FROM training_record ORDER BY id")) {
            while (rs.next()) {
                values.add(rs.getString(1));
            }
        } catch (java.sql.SQLException e) {
            throw new AssertionError("读取 UUID 失败", e);
        }
        return values;
    }

    private static List<String> existingUuids() {
        List<String> values = new ArrayList<>();
        try (var connection = Database.getConnection();
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(
                     "SELECT uuid FROM training_record WHERE uuid IS NOT NULL AND uuid<>''")) {
            while (rs.next()) {
                values.add(rs.getString(1));
            }
        } catch (java.sql.SQLException e) {
            throw new AssertionError("读取已有 UUID 失败", e);
        }
        return values;
    }
}
