package service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.Database;
import util.StoragePaths;

import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WeeklyPlanStoreTest {

    @TempDir
    static Path tempDir;

    @BeforeEach
    void setUp() {
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, tempDir.resolve("weekly-data").toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        try (var connection = Database.getConnection();
             var statement = connection.createStatement()) {
            statement.executeUpdate("DELETE FROM weekly_plan");
        } catch (Exception ignored) {
            // 表由 Database.initialize 创建
        }
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    @Test
    void savesAndLoadsByPlanName() {
        WeeklyPlanStore.save("增肌计划", "## 一周安排\n- 第 1 天 推\n");
        Optional<String> loaded = WeeklyPlanStore.load("增肌计划");
        assertTrue(loaded.isPresent());
        assertTrue(loaded.get().contains("第 1 天"));

        Optional<String> other = WeeklyPlanStore.load("不存在的计划");
        assertTrue(other.isEmpty());
    }

    @Test
    void overwritesExistingPlan() {
        WeeklyPlanStore.save("计划A", "v1");
        WeeklyPlanStore.save("计划A", "v2");
        assertEquals("v2", WeeklyPlanStore.load("计划A").orElse(""));
    }
}
