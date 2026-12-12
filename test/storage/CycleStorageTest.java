package storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.CycleStorage.Cycle;
import util.StoragePaths;

/**
 * {@link CycleStorage} 集成测试（M2 TR-01）：create/list/get/updateStatus 与周日期换算。
 */
class CycleStorageTest {

    @TempDir
    Path tempDir;

    private CycleStorage storage;
    private String planUuid;

    @BeforeEach
    void setUp() throws Exception {
        Path dataDir = tempDir.resolve("data");
        Files.createDirectories(dataDir);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, dataDir.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        storage = new CycleStorage();
        planUuid = UUID.randomUUID().toString();
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    private Cycle cycle(String name, int weeks, LocalDate startDate) {
        return new Cycle(null, planUuid, "version-1", name, weeks, startDate, "增肌", null, null);
    }

    @Test
    @DisplayName("创建/读取/列出/更新状态；计划关联 uuid 与版本 id")
    void createsReadsAndUpdatesCycle() {
        LocalDate start = LocalDate.of(2026, 12, 1);
        String id = storage.create(cycle("8周增肌", 8, start));
        assertNotNull(id);

        Cycle loaded = storage.get(id).orElseThrow();
        assertEquals(planUuid, loaded.planUuid());
        assertEquals("version-1", loaded.planVersionId());
        assertEquals("8周增肌", loaded.name());
        assertEquals(8, loaded.weeks());
        assertEquals(start, loaded.startDate());
        assertEquals("增肌", loaded.focus());
        assertEquals(CycleStorage.STATUS_PLANNED, loaded.status());
        assertNotNull(loaded.createdAt());

        List<Cycle> cycles = storage.list(planUuid);
        assertEquals(1, cycles.size());
        assertEquals(id, cycles.get(0).id());
        assertTrue(storage.list(UUID.randomUUID().toString()).isEmpty());
        assertEquals(id, storage.latest(planUuid).orElseThrow().id());

        assertTrue(storage.updateStatus(id, CycleStorage.STATUS_ACTIVE));
        assertEquals(CycleStorage.STATUS_ACTIVE, storage.get(id).orElseThrow().status());
        assertFalse(storage.updateStatus("missing", CycleStorage.STATUS_ACTIVE));
    }

    @Test
    @DisplayName("周日期换算：第 1 周从开始日，第 N 周 +7(N-1)，越界返回 null")
    void computesWeekRanges() {
        LocalDate start = LocalDate.of(2026, 12, 1);
        Cycle cycle = cycle("4周", 4, start);
        assertEquals(start, cycle.weekStart(1));
        assertEquals(start.plusDays(6), cycle.weekEnd(1));
        assertEquals(start.plusDays(21), cycle.weekStart(4));
        assertEquals(start.plusDays(27), cycle.weekEnd(4));
        assertNull(cycle.weekStart(0));
        assertNull(cycle.weekStart(5));
        assertNull(cycle.weekEnd(0));
        assertNull(cycle.weekEnd(5));
    }

    @Test
    @DisplayName("非法周期参数被拒绝（周数/开始日期/计划 uuid）")
    void rejectsInvalidCycles() {
        assertThrowsIllegalArgument(() -> new Cycle(null, " ", null, "x", 1, LocalDate.now(), null,
                null, null));
        assertThrowsIllegalArgument(() -> new Cycle(null, planUuid, null, "x", 0, LocalDate.now(), null,
                null, null));
        assertThrowsIllegalArgument(() -> new Cycle(null, planUuid, null, "x", 1, null, null, null, null));
    }

    private static void assertThrowsIllegalArgument(Runnable action) {
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, action::run);
    }
}
