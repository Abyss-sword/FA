package ui.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** M5-0：ChangeSet revision 与冲突保护，不静默覆盖用户后续修改。 */
class LegacyChangeSetTest {

    @Test
    @DisplayName("前置条件成立才撤销；用户后续修改时记冲突且不执行 undo")
    void undoRespectsPreconditionsAndRevision() {
        LegacyChangeSet set = new LegacyChangeSet("cs-1");
        AtomicInteger undoneA = new AtomicInteger();
        AtomicInteger undoneB = new AtomicInteger();
        set.add(new LegacyChangeSet.Change("diet", "A", undoneA::incrementAndGet, () -> true));
        set.add(new LegacyChangeSet.Change("training", "B", undoneB::incrementAndGet, () -> false));
        long revisionBefore = set.revision();
        LegacyChangeSet.UndoOutcome outcome = set.undoAll();
        assertEquals(1, outcome.undone());
        assertEquals(1, outcome.conflicts());
        assertEquals(1, undoneA.get(), "A 的前置条件为 true 应执行");
        assertEquals(0, undoneB.get(), "B 前置条件 false 不得执行");
        assertFalse(outcome.clean());
        assertTrue(set.revision() > revisionBefore);
    }
}
