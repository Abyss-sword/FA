package storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.List;

import model.DietEntry;
import model.FavoriteFood;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import util.StoragePaths;

/**
 * 饮食存储 M1-10 扩展测试：真实临时 SQLite（隔离方式同 {@link StorageIntegrationTest}）。
 *
 * <p>锁定：v7 新增列（basis/portion_grams/completeness/provenance）往返（含 null）、
 * 旧构造器写入 NULL 兼容、recentEntries 按名称去重并按最近排序、复制保留完整度快照。</p>
 */
class DietStorageTest {

    @TempDir
    static Path tempDir;

    private final DietStorage storage = new DietStorage();
    private final LocalDate today = LocalDate.now();

    @BeforeAll
    static void setUpClass() {
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, tempDir.resolve("data").toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
    }

    @AfterAll
    static void tearDownClass() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    @BeforeEach
    void cleanTable() throws Exception {
        try (Connection connection = Database.getConnection();
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("DELETE FROM diet_entry");
            statement.executeUpdate("DELETE FROM diet_favorite");
        }
    }

    @Test
    @DisplayName("新列往返：basis/portionGrams/completeness/provenance 原样读写")
    void newNutritionColumnsRoundTrip() {
        int id = storage.addEntry(DietEntry.newEntry(today, "breakfast", "鸡胸肉", 247.5, 46.5, 0, 5.4,
                DietEntry.BASIS_PER_100G, 150.0, DietEntry.COMPLETE, DietEntry.PROVENANCE_MANUAL));
        assertTrue(id > 0);

        List<DietEntry> entries = storage.entriesOn(today);
        assertEquals(1, entries.size());
        DietEntry loaded = entries.get(0);
        assertEquals(id, loaded.id());
        assertEquals(today, loaded.date());
        assertEquals("breakfast", loaded.meal());
        assertEquals("鸡胸肉", loaded.name());
        assertEquals(247.5, loaded.calories(), 1e-9);
        assertEquals(46.5, loaded.protein(), 1e-9);
        assertEquals(DietEntry.BASIS_PER_100G, loaded.basis());
        assertEquals(150.0, loaded.portionGrams(), 1e-9);
        assertEquals(DietEntry.COMPLETE, loaded.completeness());
        assertEquals(DietEntry.PROVENANCE_MANUAL, loaded.provenance());
        assertEquals(today, loaded.date());
    }

    @Test
    @DisplayName("旧构造器与旧列插入写 NULL：新列读回 null，不伪造 0/空串")
    void legacyEntriesKeepNullColumns() throws Exception {
        // 1）旧 8 参构造器（带餐次）
        storage.addEntry(DietEntry.newEntry(today, "午餐", "米饭", 200, 4, 45, 1));
        // 2）旧 7 参构造器（无餐次）
        storage.addEntry(DietEntry.newEntry(today, "面条", 300, 10, 55, 3));
        // 3）模拟历史库：只写旧列，新列保持 NULL
        try (Connection connection = Database.getConnection();
             PreparedStatement stmt = connection.prepareStatement(
                     "INSERT INTO diet_entry(entry_date, meal, name, calories, protein, carbs, fat) "
                             + "VALUES(?,?,?,?,?,?,?)")) {
            stmt.setString(1, today.toString());
            stmt.setString(2, "dinner");
            stmt.setString(3, "旧数据");
            stmt.setDouble(4, 500);
            stmt.setDouble(5, 30);
            stmt.setDouble(6, 60);
            stmt.setDouble(7, 15);
            stmt.executeUpdate();
        }

        List<DietEntry> entries = storage.entriesOn(today);
        assertEquals(3, entries.size());
        for (DietEntry entry : entries) {
            assertNull(entry.basis(), entry.name() + " 的 basis 应为 null");
            assertNull(entry.portionGrams(), entry.name() + " 的 portionGrams 应为 null");
            assertNull(entry.completeness(), entry.name() + " 的 completeness 应为 null");
            assertNull(entry.provenance(), entry.name() + " 的 provenance 应为 null");
        }
        assertEquals("午餐", entries.get(0).meal(), "旧 8 参构造器餐次原样保留");
        assertEquals("", entries.get(1).meal(), "旧 7 参构造器餐次为空串，保持兼容");
    }

    @Test
    @DisplayName("recentEntries：按名称去重取最近一条、排除窗口外、limit 生效")
    void recentEntriesDedupesAndOrdersByRecency() {
        storage.addEntry(DietEntry.newEntry(today.minusDays(1), "lunch", "鸡胸肉", 165, 31, 0, 3.6));
        storage.addEntry(DietEntry.newEntry(today, "breakfast", "鸡胸肉", 170, 33, 0, 3.5));
        storage.addEntry(DietEntry.newEntry(today, "lunch", "米饭", 200, 4, 45, 1));
        storage.addEntry(DietEntry.newEntry(today.minusDays(3), "dinner", "沙拉", 120, 5, 12, 6));
        storage.addEntry(DietEntry.newEntry(today.minusDays(20), "dinner", "很久以前", 800, 20, 90, 30));

        List<DietEntry> recent = storage.recentEntries(14, 8);
        assertEquals(3, recent.size(), "只保留 14 天内去重后的名称");
        assertEquals("米饭", recent.get(0).name(), "今天最新一条排最前");
        assertEquals("鸡胸肉", recent.get(1).name());
        assertEquals(170, recent.get(1).calories(), 1e-9, "同名只保留最近一条");
        assertEquals("沙拉", recent.get(2).name());

        List<DietEntry> limited = storage.recentEntries(14, 2);
        assertEquals(2, limited.size());
        assertEquals("米饭", limited.get(0).name());
        assertEquals("鸡胸肉", limited.get(1).name());

        assertTrue(storage.recentEntries(0, 8).isEmpty(), "days<=0 返回空列表");
        assertTrue(storage.recentEntries(14, 0).isEmpty(), "limit<=0 返回空列表");
    }

    @Test
    @DisplayName("复制昨日：保留口径/份量/完整度，来源改为 COPY，日期为今天")
    void copyKeepsSnapshot() {
        int sourceId = storage.addEntry(DietEntry.newEntry(today.minusDays(1), "lunch", "牛肉面",
                480, 28, 60, 12, DietEntry.BASIS_TOTAL, null, DietEntry.PARTIAL,
                DietEntry.PROVENANCE_MANUAL));
        DietEntry source = storage.entriesOn(today.minusDays(1)).get(0);
        assertEquals(sourceId, source.id());

        storage.addEntry(source.copyAs(today, DietEntry.PROVENANCE_COPY));

        List<DietEntry> copiedList = storage.entriesOn(today);
        assertEquals(1, copiedList.size());
        DietEntry copied = copiedList.get(0);
        assertTrue(copied.id() > 0);
        assertEquals(today, copied.date());
        assertEquals("牛肉面", copied.name());
        assertEquals(480, copied.calories(), 1e-9);
        assertEquals(DietEntry.BASIS_TOTAL, copied.basis());
        assertEquals(DietEntry.PARTIAL, copied.completeness(), "复制不应丢失“部分缺失”语义");
        assertEquals(DietEntry.PROVENANCE_COPY, copied.provenance());
    }

    @Test
    @DisplayName("常吃食物与删除行为保持旧语义")
    void favoritesAndDeleteStillWork() {
        LocalDate date = today.minusDays(2);
        int id = storage.addEntry(DietEntry.newEntry(date, "早餐", "鸡蛋", 70, 6, 1, 5));

        storage.saveFavorite(new FavoriteFood(0, "鸡蛋", 70, 6, 1, 5));
        storage.saveFavorite(new FavoriteFood(0, "鸡蛋", 75, 7, 1, 5));
        assertEquals(1, storage.favorites().size(), "同名常吃食物应覆盖而不是重复插入");
        assertEquals(75, storage.favorites().get(0).calories(), 1e-9);
        assertNotNull(storage.favorites().get(0).name());

        assertTrue(storage.deleteEntry(id));
        assertTrue(storage.entriesOn(date).isEmpty());
    }
}
