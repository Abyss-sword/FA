package ui.agent;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** 一次 AI 确认操作产生的变更集合；undo 前逐项检查前置条件，冲突时不覆盖用户后续修改。 */
public final class LegacyChangeSet {

    /** 单项变更：目标描述、撤销动作、撤销前必须仍成立的条件。 */
    public record Change(String kind, String target, Runnable undo,
                         java.util.function.BooleanSupplier precondition) {
        public Change {
            kind = kind == null ? "" : kind;
            target = target == null ? "" : target;
        }
    }

    /** 撤销结果：成功数、冲突数与逐项说明。 */
    public record UndoOutcome(int undone, int conflicts, List<String> details) {
        public boolean clean() {
            return conflicts == 0;
        }
    }

    private final String changeSetId;
    private final Instant createdAt = Instant.now();
    private final List<Change> changes = new ArrayList<>();
    private long revision = 1;

    public LegacyChangeSet(String changeSetId) {
        this.changeSetId = changeSetId == null || changeSetId.isBlank()
                ? java.util.UUID.randomUUID().toString() : changeSetId.trim();
    }

    public synchronized void add(Change change) {
        if (change != null) {
            changes.add(change);
            revision++;
        }
    }

    public synchronized boolean isEmpty() {
        return changes.isEmpty();
    }

    public String changeSetId() {
        return changeSetId;
    }

    public Instant createdAt() {
        return createdAt;
    }

    public synchronized long revision() {
        return revision;
    }

    /** 反向撤销；前置条件不成立（用户已修改/删除）时记冲突，绝不静默覆盖。 */
    public synchronized UndoOutcome undoAll() {
        int undone = 0;
        int conflicts = 0;
        List<String> details = new ArrayList<>();
        for (int i = changes.size() - 1; i >= 0; i--) {
            Change change = changes.get(i);
            boolean allowed;
            try {
                allowed = change.precondition() == null || change.precondition().getAsBoolean();
            } catch (RuntimeException failure) {
                allowed = false;
            }
            if (!allowed) {
                conflicts++;
                details.add("冲突：" + change.target() + " 已被后续修改，未撤销");
                continue;
            }
            try {
                if (change.undo() != null) {
                    change.undo().run();
                }
                undone++;
            } catch (RuntimeException failure) {
                conflicts++;
                details.add("失败：" + change.target() + " " + failure.getMessage());
            }
        }
        revision++;
        return new UndoOutcome(undone, conflicts, List.copyOf(details));
    }
}
