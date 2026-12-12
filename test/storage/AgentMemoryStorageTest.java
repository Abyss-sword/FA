package storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import util.StoragePaths;

/**
 * agent_memory 存储层：插入/读取/唯一约束/CAS 更新/软删除/复活/计数。
 * 业务语义（DomainError 映射）在 {@code test/agent/MemoryServiceTest}。
 */
class AgentMemoryStorageTest {

    @TempDir
    Path tempDir;

    private AgentMemoryStorage storage;

    @BeforeEach
    void setUp() throws Exception {
        Path dataDir = tempDir.resolve("data");
        java.nio.file.Files.createDirectories(dataDir);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, dataDir.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        storage = new AgentMemoryStorage();
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    @Test
    @DisplayName("插入/按 id/按身份读取；同档案同类别同键唯一约束生效")
    void insertFindAndUniqueConstraint() {
        String id = UUID.randomUUID().toString();
        String now = Instant.now().toString();
        storage.insert(row(id, "PREFERENCE", "preferred_equipment", "杠铃", now));
        assertTrue(storage.find(id).isPresent());
        Optional<AgentMemoryStorage.StoredMemory> byKey = storage.findByKey(
                Database.DEFAULT_PROFILE_ID, "PREFERENCE", "preferred_equipment");
        assertTrue(byKey.isPresent());
        assertEquals("杠铃", byKey.get().value());
        assertEquals(1, storage.list(Database.DEFAULT_PROFILE_ID, null, false, 10).size());
        assertEquals(1, storage.countActive(Database.DEFAULT_PROFILE_ID));

        StorageException duplicate = assertThrows(StorageException.class,
                () -> storage.insert(row(UUID.randomUUID().toString(), "PREFERENCE",
                        "preferred_equipment", "哑铃", now)));
        assertTrue(duplicate.getMessage().contains("保存 Agent 记忆失败"),
                "唯一约束冲突应抛 StorageException：" + duplicate.getMessage());
    }

    @Test
    @DisplayName("CAS 更新/软删除/复活：revision 严格递增，旧 revision 不命中")
    void casUpdateDeleteAndResurrect() {
        String id = UUID.randomUUID().toString();
        String now = Instant.now().toString();
        storage.insert(row(id, "GOAL", "main_goal", "增肌", now));

        assertFalse(storage.updateActiveValue(id, 99, "减脂", now), "旧 revision 不应命中");
        assertTrue(storage.updateActiveValue(id, 1, "减脂", now));
        AgentMemoryStorage.StoredMemory updated = storage.find(id).orElseThrow();
        assertEquals(2, updated.revision());
        assertEquals("减脂", updated.value());

        // 已删除行不可再 CAS 更新
        assertTrue(storage.softDelete(id, 2, now));
        assertFalse(storage.updateActiveValue(id, 3, "保持", now));
        AgentMemoryStorage.StoredMemory deleted = storage.find(id).orElseThrow();
        assertTrue(deleted.deleted());
        assertEquals(3, deleted.revision());
        assertEquals(1, storage.list(Database.DEFAULT_PROFILE_ID, null, true, 10).size());
        assertEquals(0, storage.list(Database.DEFAULT_PROFILE_ID, null, false, 10).size());

        assertTrue(storage.resurrect(id, 3, "保持", "用户更正", "USER_CONFIRMED", now));
        AgentMemoryStorage.StoredMemory resurrected = storage.find(id).orElseThrow();
        assertFalse(resurrected.deleted());
        assertEquals(4, resurrected.revision());
        assertEquals("保持", resurrected.value());
        assertEquals(1, storage.countActive(Database.DEFAULT_PROFILE_ID));
    }

    @Test
    @DisplayName("非法行（缺字段/revision<1）在插入时被拒绝")
    void rejectsInvalidRows() {
        String now = Instant.now().toString();
        assertThrows(StorageException.class, () -> storage.insert(new AgentMemoryStorage.StoredMemory(
                UUID.randomUUID().toString(), Database.DEFAULT_PROFILE_ID, "GOAL", "k", "v",
                null, "USER_CONFIRMED", now, now, null, 0)));
        assertThrows(StorageException.class, () -> storage.insert(new AgentMemoryStorage.StoredMemory(
                UUID.randomUUID().toString(), Database.DEFAULT_PROFILE_ID, "", "k", "v",
                null, "USER_CONFIRMED", now, now, null, 1)));
    }

    @Test
    @DisplayName("列表按更新时间倒序，类别过滤与软删除过滤生效")
    void listOrderingAndFilters() {
        String profile = Database.DEFAULT_PROFILE_ID;
        try (Connection connection = Database.getConnection()) {
            insertRaw(connection, UUID.randomUUID().toString(), profile, "GOAL", "goal_a",
                    "v", "2026-11-01T00:00:00Z", null, 1);
            insertRaw(connection, UUID.randomUUID().toString(), profile, "PREFERENCE", "pref_a",
                    "v", "2026-11-02T00:00:00Z", null, 1);
            insertRaw(connection, UUID.randomUUID().toString(), profile, "GOAL", "goal_deleted",
                    "v", "2026-11-03T00:00:00Z", "2026-11-03T01:00:00Z", 2);
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }
        List<AgentMemoryStorage.StoredMemory> active = storage.list(profile, null, false, 10);
        assertEquals(2, active.size());
        assertEquals("pref_a", active.get(0).memoryKey(), "应按 updated_at 倒序");
        assertEquals(1, storage.list(profile, "GOAL", false, 10).size());
        assertEquals(2, storage.list(profile, "GOAL", true, 10).size());
    }

    private static AgentMemoryStorage.StoredMemory row(String id, String category, String key,
                                                       String value, String now) {
        return new AgentMemoryStorage.StoredMemory(id, Database.DEFAULT_PROFILE_ID, category, key,
                value, "测试", "USER_CONFIRMED", now, now, null, 1);
    }

    private static void insertRaw(Connection connection, String id, String profile, String category,
                                  String key, String value, String updatedAt, String deletedAt,
                                  long revision) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO agent_memory(id, profile_id, category, memory_key, value, source,"
                        + " confidence, created_at, updated_at, deleted_at, revision)"
                        + " VALUES (?,?,?,?,?,?,?,?,?,?,?)")) {
            ps.setString(1, id);
            ps.setString(2, profile);
            ps.setString(3, category);
            ps.setString(4, key);
            ps.setString(5, value);
            ps.setString(6, "测试");
            ps.setString(7, "USER_CONFIRMED");
            ps.setString(8, updatedAt);
            ps.setString(9, updatedAt);
            ps.setString(10, deletedAt);
            ps.setLong(11, revision);
            ps.executeUpdate();
        }
    }
}
