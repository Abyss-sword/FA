package storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.PlanVersionStorage.PlanVersion;
import util.SimpleJson;
import util.StoragePaths;

/**
 * {@link PlanVersionStorage} 集成测试（M2 TR-01）：版本自动 +1、快照不可变、parent/latest、计划身份查询。
 */
class PlanVersionStorageTest {

    @TempDir
    Path tempDir;

    private PlanVersionStorage storage;

    @BeforeEach
    void setUp() throws Exception {
        Path dataDir = tempDir.resolve("data");
        Files.createDirectories(dataDir);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, dataDir.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        storage = new PlanVersionStorage();
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    @Test
    @DisplayName("发布版本自动 +1、旧快照不可变、parent/latest 正确")
    void publishAppendsImmutableVersions() {
        String planUuid = UUID.randomUUID().toString();
        PlanVersion v1 = storage.publish(null, planUuid, "{\"version\":1}", "MANUAL", null);
        assertEquals(1, v1.version());
        assertNull(v1.parentVersionId(), "首个版本没有父版本");
        assertEquals(1, storage.countVersions(planUuid));

        PlanVersion v2 = storage.publish(null, planUuid, "{\"version\":2}", "MANUAL", null);
        assertEquals(2, v2.version());
        assertEquals(v1.id(), v2.parentVersionId(), "未显式指定父版本时应自动指向最新版本");
        assertEquals("{\"version\":1}", storage.getVersionSnapshot(v1.id()).orElseThrow(),
                "v1 快照在发布 v2 后必须原样保留");
        assertEquals("{\"version\":2}", storage.getVersionSnapshot(v2.id()).orElseThrow());

        List<PlanVersion> versions = storage.listVersions(planUuid);
        assertEquals(List.of(1, 2), versions.stream().map(PlanVersion::version).toList());
        assertEquals(v2.id(), storage.latest(planUuid).orElseThrow().id());
        assertEquals(3, storage.nextVersion(planUuid));
        assertNotNull(storage.getVersion(v1.id()).orElseThrow().createdAt());
    }

    @Test
    @DisplayName("snapshotFactory 收到的版本号与行号一致（快照 version 字段不漂移）")
    void publishWithFactoryKeepsVersionFieldConsistent() {
        String planUuid = UUID.randomUUID().toString();
        PlanVersion version = storage.publish(null, planUuid,
                v -> "{\"version\":" + v + "}", "MANUAL", null);
        Map<String, Object> root = SimpleJson.asObject(SimpleJson.parse(
                storage.getVersionSnapshot(version.id()).orElseThrow()));
        assertEquals(version.version(), ((Number) root.get("version")).intValue());
        assertEquals(version.id(), storage.latest(planUuid).orElseThrow().id());
    }

    @Test
    @DisplayName("按 uuid 解析 training_plan 身份，并把 plan_id 写入版本行")
    void resolvesPlanIdentity() {
        String planUuid = UUID.randomUUID().toString();
        Database.inTransaction(connection -> {
            try (java.sql.PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO training_plan (name, uuid, profile_id) VALUES (?, ?, ?)")) {
                insert.setString(1, "版本计划");
                insert.setString(2, planUuid);
                insert.setString(3, Database.DEFAULT_PROFILE_ID);
                insert.executeUpdate();
            }
            return null;
        }, "测试插入计划失败");
        Integer planId = storage.findPlanId(planUuid);
        assertNotNull(planId);
        assertEquals("版本计划", storage.findPlanName(planUuid));
        PlanVersion version = storage.publish(planId, planUuid, "{}", "TEST", null);
        assertEquals(planId, version.planId());
        assertNull(storage.findPlanId(UUID.randomUUID().toString()));
        assertNull(storage.findPlanName(UUID.randomUUID().toString()));
    }

    @Test
    @DisplayName("非法参数：空计划 uuid / 空快照被拒绝，未知 id 返回 empty")
    void rejectsInvalidInputs() {
        assertThrows(StorageException.class, () -> storage.publish(null, " ", "{}", "x", null));
        assertThrows(StorageException.class,
                () -> storage.publish(null, UUID.randomUUID().toString(), " ", "x", null));
        assertTrue(storage.listVersions(null).isEmpty());
        assertTrue(storage.getVersion("missing").isEmpty());
        assertTrue(storage.latest("missing").isEmpty());
        assertEquals(0, storage.countVersions("missing"));
    }
}
