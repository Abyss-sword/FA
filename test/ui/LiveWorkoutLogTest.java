package ui;

import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingSet;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * FIX-01 回归测试：现场训练交替动作撤销的一致性。
 *
 * <p>缺陷背景（FA3 规范 §3.3 / E2E-03）：旧 LiveWorkoutDialog 撤销的是「选中动作的末组」，
 * 却移除「全局日志列表的末行」；交替动作 A1 → B1 → A2 时选择 B 撤销，会删掉 B1 的数据、
 * 却从界面上抹掉 A2 的日志行，留下 B1 的过期行。
 *
 * <p>测试只针对纯模型 LiveWorkoutLog：日志行由剩余记录推导，不维护第二份易漂移的列表。
 * 合成数据，不接触数据库与 JavaFX。
 */
class LiveWorkoutLogTest {

    private static Exercise exercise(String name, MuscleGroup group) {
        return new Exercise(name, group, ExerciseType.WEIGHTED);
    }

    /** 规范 E2E-03：A1 → B1 → A2 → 选择 B → 撤销，只移除 B1，日志与数据一致。 */
    @Test
    void alternatingUndoRemovesOnlySelectedExerciseLastSet() {
        Exercise bench = exercise("卧推", MuscleGroup.CHEST);
        Exercise row = exercise("划船", MuscleGroup.BACK);
        LiveWorkoutLog log = new LiveWorkoutLog();

        LiveWorkoutLog.Entry a1 = log.add(bench, new TrainingSet(60, 10));
        LiveWorkoutLog.Entry b1 = log.add(row, new TrainingSet(50, 12));
        LiveWorkoutLog.Entry a2 = log.add(bench, new TrainingSet(62.5, 8));

        Optional<LiveWorkoutLog.Entry> removed = log.undoLast(row);

        assertEquals(Optional.of(b1), removed, "应撤销选中的 B 动作末组");
        assertEquals(List.of(a1, a2), log.entries(), "A1、A2 必须按发生时间保留，B1 被移除");
        assertEquals(2, log.setCount());
        assertEquals(2, log.entriesFor(bench).size());
        assertTrue(log.entriesFor(row).isEmpty());
        assertEquals(1, log.ordinalOf(a1), "A1 仍是 A 的第 1 组");
        assertEquals(2, log.ordinalOf(a2), "A2 仍是 A 的第 2 组（旧实现会丢失这一行）");
        assertEquals(0, log.ordinalOf(b1), "已撤销的组不应再产生日志行");
    }

    @Test
    void undoWithoutAnySetForExerciseKeepsLogUnchanged() {
        Exercise bench = exercise("卧推", MuscleGroup.CHEST);
        Exercise row = exercise("划船", MuscleGroup.BACK);
        LiveWorkoutLog log = new LiveWorkoutLog();
        LiveWorkoutLog.Entry a1 = log.add(bench, new TrainingSet(60, 10));

        assertTrue(log.undoLast(row).isEmpty());
        assertEquals(List.of(a1), log.entries());
        assertEquals(1, log.ordinalOf(a1));
    }

    @Test
    void consecutiveUndoRemovesSetsOneByOneForTheSameExercise() {
        Exercise bench = exercise("卧推", MuscleGroup.CHEST);
        Exercise row = exercise("划船", MuscleGroup.BACK);
        LiveWorkoutLog log = new LiveWorkoutLog();
        LiveWorkoutLog.Entry a1 = log.add(bench, new TrainingSet(60, 10));
        LiveWorkoutLog.Entry b1 = log.add(row, new TrainingSet(50, 12));
        LiveWorkoutLog.Entry b2 = log.add(row, new TrainingSet(52.5, 10));

        assertEquals(Optional.of(b2), log.undoLast(row));
        assertEquals(Optional.of(b1), log.undoLast(row));
        assertTrue(log.undoLast(row).isEmpty());
        assertEquals(List.of(a1), log.entries());
        assertEquals(1, log.setCount());
    }

    @Test
    void setsByExerciseKeepsChronologicalPerExerciseOrder() {
        Exercise bench = exercise("卧推", MuscleGroup.CHEST);
        Exercise row = exercise("划船", MuscleGroup.BACK);
        LiveWorkoutLog log = new LiveWorkoutLog();
        log.add(bench, new TrainingSet(60, 10));
        log.add(row, new TrainingSet(50, 12));
        log.add(bench, new TrainingSet(62.5, 8));

        Map<Exercise, List<TrainingSet>> grouped = log.setsByExercise();
        assertEquals(List.of(bench, row), List.copyOf(grouped.keySet()), "动作按首次出现排序");
        assertEquals(2, grouped.get(bench).size());
        assertEquals(60, grouped.get(bench).get(0).getWeight(), 0.0001);
        assertEquals(62.5, grouped.get(bench).get(1).getWeight(), 0.0001);
        assertEquals(1, grouped.get(row).size());
    }

    @Test
    void entriesSnapshotIsReadOnlyAndKeepsChronologyForDraft() {
        Exercise bench = exercise("卧推", MuscleGroup.CHEST);
        Exercise row = exercise("划船", MuscleGroup.BACK);
        LiveWorkoutLog log = new LiveWorkoutLog();
        LiveWorkoutLog.Entry a1 = log.add(bench, new TrainingSet(60, 10));
        LiveWorkoutLog.Entry b1 = log.add(row, new TrainingSet(50, 12));
        LiveWorkoutLog.Entry a2 = log.add(bench, new TrainingSet(62.5, 8));

        assertEquals(List.of(a1, b1, a2), log.entries(), "草稿必须按发生时间保存，而不是按动作分组重排");
        List<LiveWorkoutLog.Entry> snapshot = log.entries();
        assertThrows(UnsupportedOperationException.class, () -> snapshot.add(a1));
        assertEquals(1700.0, log.totalVolume(), 0.0001);
    }

    @Test
    void invalidArgumentsAreRejected() {
        LiveWorkoutLog log = new LiveWorkoutLog();
        assertThrows(IllegalArgumentException.class, () -> log.add(null, new TrainingSet(60, 10)));
        assertThrows(IllegalArgumentException.class, () -> log.add(exercise("卧推", MuscleGroup.CHEST), null));
        assertTrue(log.undoLast(null).isEmpty());
    }
}