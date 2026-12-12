package service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.Database;
import util.StoragePaths;

/** 饮食安排持久化测试。 */
class DietPlanStoreTest {

    @TempDir
    static Path tempDir;

    private final LocalDate date = LocalDate.of(2026, 11, 8);

    @BeforeEach
    void setUp() {
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, tempDir.resolve("data").toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        try (var connection = Database.getConnection();
             var statement = connection.createStatement()) {
            statement.executeUpdate("DELETE FROM diet_plan");
        } catch (Exception ignored) {
            // 表不存在时由 Database.initialize 创建
        }
        try {
            Files.deleteIfExists(StoragePaths.dataDir().resolve("diet_plans.tsv"));
        } catch (IOException ignored) {
            // 测试清理失败不影响后续断言
        }
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
    }

    @Test
    @DisplayName("添加/读取饮食安排并按日期过滤")
    void addsAndListsMeals() {
        long id = DietPlanStore.add(date, "lunch", "鸡胸饭", 600, 40, 65, 18);
        List<DietPlanStore.PlannedMeal> meals = DietPlanStore.entriesBetween(date, date);
        assertEquals(1, meals.size());
        assertEquals(id, meals.get(0).id());
        assertEquals("鸡胸饭", meals.get(0).food());
        assertEquals(600, meals.get(0).calories(), 0.001);
        assertFalse(meals.get(0).done());
    }

    @Test
    @DisplayName("标记已吃与删除安排")
    void marksDoneAndDeletes() {
        long id = DietPlanStore.add(date, "dinner", "牛肉面", 700, 30, 90, 20);
        DietPlanStore.markDone(id);
        assertTrue(DietPlanStore.all().get(0).done());
        assertTrue(DietPlanStore.delete(id));
        assertTrue(DietPlanStore.all().isEmpty());
    }
}
