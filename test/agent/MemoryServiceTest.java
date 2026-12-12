package agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;

import application.DomainError;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * MEM-01 长期记忆：CRUD、纠错、软删除、复活、revision CAS 与持久化。
 */
class MemoryServiceTest {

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
    @DisplayName("创建/读取/清单/分类：revision 从 1 开始，重复创建冲突需显式纠错")
    void createReadListAndDuplicateConflict() {
        MemoryService.MemoryEntry entry = memory.remember(null, MemoryService.Category.PREFERENCE,
                "preferred_equipment", "杠铃", "用户设置", MemoryService.Confidence.USER_CONFIRMED);
        assertEquals(1, entry.revision());
        assertEquals("杠铃", entry.value());
        assertEquals(MemoryService.Category.PREFERENCE, entry.category());
        assertEquals(MemoryService.Confidence.USER_CONFIRMED, entry.confidence());
        assertFalse(entry.deleted());
        assertTrue(memory.get(entry.id()).isPresent());
        assertEquals(1, memory.listActive(null).size());
        assertEquals(1, memory.listByCategory(null, MemoryService.Category.PREFERENCE).size());
        assertEquals(0, memory.listByCategory(null, MemoryService.Category.GOAL).size());
        assertEquals(1, memory.countActive(null));

        DomainError duplicate = assertThrows(DomainError.class, () -> memory.remember(null,
                MemoryService.Category.PREFERENCE, "preferred_equipment", "哑铃", "用户设置",
                MemoryService.Confidence.USER_CONFIRMED));
        assertEquals(DomainError.Code.CONFLICT, duplicate.getCode());
        assertEquals("杠铃", memory.get(entry.id()).orElseThrow().value(), "冲突不能静默覆盖");
    }

    @Test
    @DisplayName("纠错使用 revision CAS：旧 revision 冲突，新值可读且持久化")
    void correctUsesRevisionCasAndPersists() {
        MemoryService.MemoryEntry entry = memory.remember(null, MemoryService.Category.GOAL,
                "main_goal", "增肌", "用户输入", MemoryService.Confidence.USER_CONFIRMED);
        MemoryService.MemoryEntry corrected = memory.correct(entry.id(), "减脂", entry.revision());
        assertEquals(2, corrected.revision());
        assertEquals("减脂", corrected.value());
        assertEquals(entry.createdAt(), corrected.createdAt(), "纠错不应改创建时间");

        DomainError conflict = assertThrows(DomainError.class,
                () -> memory.correct(entry.id(), "保持", 1));
        assertEquals(DomainError.Code.CONFLICT, conflict.getCode());

        MemoryService reloaded = new MemoryService();
        assertEquals("减脂", reloaded.get(entry.id()).orElseThrow().value(), "记忆应持久化");
        assertEquals(2, reloaded.get(entry.id()).orElseThrow().revision());
    }

    @Test
    @DisplayName("软删除/列表明细/复活：删除后默认不可见，可重新创建并 revision+1")
    void softDeleteAndResurrect() {
        MemoryService.MemoryEntry entry = memory.remember(null, MemoryService.Category.PROFILE,
                "experience", "中级", "用户输入", MemoryService.Confidence.USER_CONFIRMED);
        assertTrue(memory.delete(entry.id(), entry.revision()));
        MemoryService.MemoryEntry deleted = memory.get(entry.id()).orElseThrow();
        assertTrue(deleted.deleted());
        assertEquals(2, deleted.revision());
        assertEquals(0, memory.listActive(null).size());
        assertEquals(1, memory.listAll(null, true).size());
        assertEquals(0, memory.listAll(null, false).size());

        assertFalse(memory.delete(entry.id(), 1), "已删除记忆重复删除应幂等返回 false");

        MemoryService.MemoryEntry resurrected = memory.remember(null, MemoryService.Category.PROFILE,
                "experience", "高级", "用户更正", MemoryService.Confidence.USER_CONFIRMED);
        assertEquals(entry.id(), resurrected.id(), "同身份应复活同一行而不是新建");
        assertEquals(3, resurrected.revision());
        assertFalse(resurrected.deleted());
        assertEquals("高级", resurrected.value());
        assertEquals(1, memory.listActive(null).size());
    }

    @Test
    @DisplayName("参数校验与不存在错误：空 key INVALID、未知 id NOT_FOUND")
    void validationAndNotFound() {
        assertEquals(DomainError.Code.INVALID, assertThrows(DomainError.class,
                () -> memory.remember(null, MemoryService.Category.PREFERENCE, "  ", "值", "来源",
                        MemoryService.Confidence.USER_CONFIRMED)).getCode());
        assertEquals(DomainError.Code.INVALID, assertThrows(DomainError.class,
                () -> memory.remember(null, null, "k", "值", "来源",
                        MemoryService.Confidence.USER_CONFIRMED)).getCode());
        assertEquals(DomainError.Code.NOT_FOUND, assertThrows(DomainError.class,
                () -> memory.correct("missing-id", "值", 1)).getCode());
        assertEquals(DomainError.Code.NOT_FOUND, assertThrows(DomainError.class,
                () -> memory.delete("missing-id", 1)).getCode());
        assertEquals(DomainError.Code.INVALID, assertThrows(DomainError.class,
                () -> memory.correct("x", "值", 0)).getCode());
    }

    @Test
    @DisplayName("多档案隔离：不同 profileId 的同键记忆互不覆盖")
    void profileIsolation() {
        String otherProfile = "00000000-0000-0000-0000-000000000002";
        MemoryService.MemoryEntry first = memory.remember(otherProfile,
                MemoryService.Category.PREFERENCE, "unit", "kg", "用户输入",
                MemoryService.Confidence.USER_CONFIRMED);
        MemoryService.MemoryEntry second = memory.remember(null,
                MemoryService.Category.PREFERENCE, "unit", "lb", "用户输入",
                MemoryService.Confidence.USER_CONFIRMED);
        assertNotEquals(first.id(), second.id());
        assertEquals(1, memory.listActive(otherProfile).size());
        assertEquals(1, memory.listActive(null).size());
        List<MemoryService.MemoryEntry> all = memory.listActive(otherProfile);
        assertEquals("kg", all.get(0).value());
    }
}
