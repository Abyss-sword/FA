package service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import util.StoragePaths;

/** 现场训练草稿持久化测试。 */
class WorkoutDraftStoreTest {

    @TempDir
    static Path tempDir;

    @BeforeEach
    void setUp() {
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, tempDir.resolve("data").toString());
        StoragePaths.resetForTesting();
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
    }

    @Test
    @DisplayName("保存/恢复/清除训练草稿")
    void savesLoadsAndClearsDraft() {
        LocalDate date = LocalDate.of(2026, 11, 8);
        WorkoutDraftStore.save(List.of(
                new WorkoutDraftStore.Entry(date, "卧推", 62.5, 8, 8),
                new WorkoutDraftStore.Entry(date, "卧推", 62.5, 7, 8.5)));

        List<WorkoutDraftStore.Entry> loaded = WorkoutDraftStore.load();
        assertEquals(2, loaded.size());
        assertEquals(62.5, loaded.get(0).weight(), 1e-9);
        assertEquals("卧推", loaded.get(0).exercise());
        assertTrue(WorkoutDraftStore.load().stream().anyMatch(entry -> entry.reps() == 7));

        WorkoutDraftStore.clear();
        assertTrue(WorkoutDraftStore.load().isEmpty());
    }
}
