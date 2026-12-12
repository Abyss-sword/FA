package ui;

import model.Exercise;
import model.TrainingSet;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 现场训练的组记录（纯模型，不依赖 JavaFX，便于回归测试）。
 *
 * <p>每一组按发生时间保存，并分配本次训练内稳定的 entry id。界面日志行由 {@link #entries()}
 * 推导，不再单独维护一份「显示用」列表，避免撤销时数据与界面各改一套而漂移。
 *
 * <p>撤销语义（FA3 规范 §3.3 / E2E-03）：撤销「指定动作的最后一组」——按记录身份找到并移除该组，
 * 其他动作的组与日志行不受影响。交替动作 A1 → B1 → A2 时选择 B 撤销，只会移除 B1，
 * 不会像旧实现那样误删全局日志末行（A2）。
 */
public final class LiveWorkoutLog {

    /** 已记录的一组。id 在本次训练内唯一且稳定，不随列表顺序变化。 */
    public record Entry(long id, Exercise exercise, TrainingSet set) {
        public Entry {
            if (exercise == null) {
                throw new IllegalArgumentException("动作不能为 null");
            }
            if (set == null) {
                throw new IllegalArgumentException("训练组不能为 null");
            }
        }
    }

    private final List<Entry> entries = new ArrayList<>();
    private long nextId = 1L;

    /** 追加一组，返回带稳定 id 的条目。 */
    public Entry add(Exercise exercise, TrainingSet set) {
        Entry entry = new Entry(nextId++, exercise, set);
        entries.add(entry);
        return entry;
    }

    /** 撤销指定动作的最后一组；该动作没有已记录组时返回空。 */
    public Optional<Entry> undoLast(Exercise exercise) {
        if (exercise == null) {
            return Optional.empty();
        }
        for (int i = entries.size() - 1; i >= 0; i--) {
            if (entries.get(i).exercise().equals(exercise)) {
                return Optional.of(entries.remove(i));
            }
        }
        return Optional.empty();
    }

    /** 按发生时间返回只读快照。 */
    public List<Entry> entries() {
        return Collections.unmodifiableList(new ArrayList<>(entries));
    }

    /** 指定动作的已记录组，按发生时间排序。 */
    public List<Entry> entriesFor(Exercise exercise) {
        if (exercise == null) {
            return Collections.emptyList();
        }
        List<Entry> result = new ArrayList<>();
        for (Entry entry : entries) {
            if (entry.exercise().equals(exercise)) {
                result.add(entry);
            }
        }
        return Collections.unmodifiableList(result);
    }

    /** 该组在所属动作内的序号（1 起）；组已被撤销时返回 0，调用方不应再显示它。 */
    public int ordinalOf(Entry entry) {
        if (entry == null) {
            return 0;
        }
        int ordinal = 0;
        for (Entry candidate : entries) {
            if (candidate.exercise().equals(entry.exercise())) {
                ordinal++;
                if (candidate.id() == entry.id()) {
                    return ordinal;
                }
            }
        }
        return 0;
    }

    /** 按动作分组（动作按首次出现顺序），供保存 TrainingRecord 与计划完成度统计使用。 */
    public Map<Exercise, List<TrainingSet>> setsByExercise() {
        Map<Exercise, List<TrainingSet>> grouped = new LinkedHashMap<>();
        for (Entry entry : entries) {
            grouped.computeIfAbsent(entry.exercise(), key -> new ArrayList<>()).add(entry.set());
        }
        return grouped;
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    public int setCount() {
        return entries.size();
    }

    public int exerciseCount() {
        return setsByExercise().size();
    }

    /** 已完成组的训练量合计（kg×次）。 */
    public double totalVolume() {
        double volume = 0;
        for (Entry entry : entries) {
            volume += entry.set().getVolume();
        }
        return volume;
    }
}