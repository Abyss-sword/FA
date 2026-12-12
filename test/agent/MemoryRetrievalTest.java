package agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.Database;

/** M4.5 第三批：结构化记忆检索（关键词/类别/置信度/冲突）与用户管理。 */
class MemoryRetrievalTest {

    @TempDir
    Path tempDir;

    private MemoryService memory;

    @BeforeEach
    void setUp() throws Exception {
        AgentTestSupport.prepare(tempDir.resolve("data"));
        memory = new MemoryService();
    }

    @AfterEach
    void tearDown() {
        AgentTestSupport.cleanup();
    }

    @Test
    @DisplayName("关键词/类别/置信度过滤与排序；删除后不可检索")
    void searchFilters() {
        memory.remember(Database.DEFAULT_PROFILE_ID, MemoryService.Category.PREFERENCE,
                "weight.unit", "kg", "user", MemoryService.Confidence.USER_CONFIRMED);
        memory.remember(Database.DEFAULT_PROFILE_ID, MemoryService.Category.GOAL,
                "goal.focus", "增肌优先", "user", MemoryService.Confidence.USER_CONFIRMED);
        memory.remember(Database.DEFAULT_PROFILE_ID, MemoryService.Category.SEMANTIC,
                "bench.trend", "卧推缓慢上升，属推断", "rule",
                MemoryService.Confidence.INFERRED);

        assertEquals(1, memory.search(Database.DEFAULT_PROFILE_ID, "KG", null, null, 10).size());
        assertEquals(1, memory.search(Database.DEFAULT_PROFILE_ID, null,
                MemoryService.Category.GOAL, null, 10).size());
        assertEquals(1, memory.search(Database.DEFAULT_PROFILE_ID, null,
                MemoryService.Category.PREFERENCE, null, 10).size());
        assertEquals(2, memory.search(Database.DEFAULT_PROFILE_ID, null, null,
                MemoryService.Confidence.USER_CONFIRMED, 10).size());
        assertEquals(1, memory.search(Database.DEFAULT_PROFILE_ID, "卧推", null, null, 10).size());
        assertEquals(3, memory.search(Database.DEFAULT_PROFILE_ID, null, null,
                MemoryService.Confidence.INFERRED, 10).size());

        MemoryService.MemoryEntry inferred = memory.search(Database.DEFAULT_PROFILE_ID, "卧推",
                null, null, 10).get(0);
        assertTrue(memory.delete(inferred.id(), inferred.revision()));
        assertEquals(0, memory.search(Database.DEFAULT_PROFILE_ID, "卧推", null, null, 10).size());
    }

    @Test
    @DisplayName("同 key 不同值在不同类别下被标记冲突；同值不冲突；不自动合并")
    void detectsConflictsWithoutAutoMerge() {
        memory.remember(Database.DEFAULT_PROFILE_ID, MemoryService.Category.PREFERENCE,
                "训练时间", "晚上", "user", MemoryService.Confidence.USER_CONFIRMED);
        memory.remember(Database.DEFAULT_PROFILE_ID, MemoryService.Category.GOAL,
                "训练时间", "早上", "user", MemoryService.Confidence.USER_CONFIRMED);
        var conflicts = memory.conflicts(Database.DEFAULT_PROFILE_ID);
        assertEquals(1, conflicts.size());
        assertEquals(2, conflicts.get(0).entries().size());
        assertEquals(2, memory.listActive(Database.DEFAULT_PROFILE_ID).size(),
                "冲突不自动合并或删除");
    }
}