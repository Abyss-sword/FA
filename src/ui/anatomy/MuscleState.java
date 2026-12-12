package ui.anatomy;

import java.util.Objects;

/**
 * 单个肌群区域在某一时间窗内的数据状态（M3 SVG 人体肌群图）。
 *
 * <p><b>口径</b>：
 * <ul>
 *   <li>{@code sets} 是已完成的工作组总数（一般等于直接组 + 间接组），用于推导 level；</li>
 *   <li>{@code plannedSets} 是计划组数，只用于“计划中”标记，<b>不计入</b> {@code sets} 与 level；</li>
 *   <li>{@code recentDays} 是最近一次有完成组距今天数，{@code null} 表示没有可用记录；</li>
 *   <li>{@code hasData} 由 {@code sets > 0} 决定，缺失/为 0 时界面必须显示灰色且不虚构强度。</li>
 * </ul>
 *
 * <p>本类不依赖数据库或分析服务；请优先使用 {@link BodyMapData#state(BodyMuscle, int, int, int, int, Integer)}
 * 创建实例，它会按 {@link LevelThresholds} 统一推导 level。
 */
public record MuscleState(
        BodyMuscle muscle,
        int sets,
        int directSets,
        int indirectSets,
        int plannedSets,
        Integer recentDays,
        boolean hasData,
        int level,
        boolean target) {

    /** 规范化计数并校验 level 与完成组的一致性。 */
    public MuscleState {
        Objects.requireNonNull(muscle, "muscle 不能为空");
        sets = Math.max(0, sets);
        directSets = Math.max(0, directSets);
        indirectSets = Math.max(0, indirectSets);
        plannedSets = Math.max(0, plannedSets);
        // 负的天数没有业务含义，按“未知”处理；0 表示今天。
        recentDays = recentDays == null || recentDays < 0 ? null : recentDays;
        // hasData 只由完成组决定，避免调用方把计划组或缺失值标成有数据。
        hasData = sets > 0;
        if (level < 0 || level > 4) {
            throw new IllegalArgumentException("level 必须在 0–4 之间: " + level);
        }
        if (sets == 0 && level != 0) {
            throw new IllegalArgumentException("没有完成组时 level 必须为 0，实际=" + level);
        }
        if (sets > 0 && level == 0) {
            throw new IllegalArgumentException("有完成组时 level 必须为 1–4，实际=" + level);
        }
    }

    /** 该区域稳定 id（等价于 {@code muscle.id()}，便于按字符串消费）。 */
    public String muscleId() {
        return muscle.id();
    }

    /** 只有计划组、没有任何完成组：必须按“无完成训练量”展示，不得计算 level。 */
    public boolean plannedOnly() {
        return plannedSets > 0 && sets == 0;
    }

    /**
     * 最近一次训练是否落在给定天数窗口内（含窗口边界）。
     *
     * <p>{@code recentDays == null} 表示没有可用记录，不标记“近期训练”。
     */
    public boolean isRecent(int windowDays) {
        return recentDays != null && windowDays >= 0 && recentDays <= windowDays;
    }

    /** 是否记录了完成组（与 {@link #hasData()} 一致，便于阅读）。 */
    public boolean hasRecordedSets() {
        return sets > 0;
    }
}

