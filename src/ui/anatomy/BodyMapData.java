package ui.anatomy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * 人体肌群图的数据映射工具（M3 SVG 人体肌群图）。
 *
 * <p>本类只做“数值 → 数据契约”的纯函数，不依赖数据库、分析服务或 JavaFX 工具包；
 * 阈值、level 推导、近期训练窗口、默认图例与免责声明都集中在这里，便于单元测试与后续调整。
 *
 * <p><b>核心规则</b>：
 * <ul>
 *   <li>level 只由<b>已完成</b>工作组数推导（0 = 无数据/0 组）；</li>
 *   <li>plannedSets 永不参与 level 计算：计划组只标记“计划中”，不冒充训练量；</li>
 *   <li>没有完成组（{@code sets == 0}）时区域必须显示灰色，即使有近期或计划数据；</li>
 *   <li>颜色只表达记录量级，不是医学恢复结论，免责声明由调用方随模型注入。</li>
 * </ul>
 */
public final class BodyMapData {

    /** 近期训练的默认窗口（天）：最近 7 天内有完成组即标记“近期训练”。 */
    public static final int RECENT_WINDOW_DAYS = 7;

    private BodyMapData() {
    }

    /**
     * 创建单个区域状态（默认阈值、非动作目标）。
     *
     * <p>{@code sets} 小于直接组 + 间接组时会自动抬升为两者之和，避免总组数被低估；
     * 负数计数按 0 处理。
     */
    public static MuscleState state(BodyMuscle muscle, int sets, int directSets, int indirectSets,
            int plannedSets, Integer recentDays) {
        return state(muscle, sets, directSets, indirectSets, plannedSets, recentDays, false,
                LevelThresholds.DEFAULT);
    }

    /** 创建单个区域状态，并标注是否为当前动作目标。 */
    public static MuscleState state(BodyMuscle muscle, int sets, int directSets, int indirectSets,
            int plannedSets, Integer recentDays, boolean target) {
        return state(muscle, sets, directSets, indirectSets, plannedSets, recentDays, target,
                LevelThresholds.DEFAULT);
    }

    /** 创建单个区域状态（自定义量级阈值）。 */
    public static MuscleState state(BodyMuscle muscle, int sets, int directSets, int indirectSets,
            int plannedSets, Integer recentDays, LevelThresholds thresholds) {
        return state(muscle, sets, directSets, indirectSets, plannedSets, recentDays, false, thresholds);
    }

    /** 创建单个区域状态，使用指定阈值并标注动作目标。 */
    public static MuscleState state(BodyMuscle muscle, int sets, int directSets, int indirectSets,
            int plannedSets, Integer recentDays, boolean target, LevelThresholds thresholds) {
        Objects.requireNonNull(muscle, "muscle 不能为空");
        LevelThresholds effectiveThresholds = thresholds == null ? LevelThresholds.DEFAULT : thresholds;
        int safeDirect = Math.max(0, directSets);
        int safeIndirect = Math.max(0, indirectSets);
        int completedSets = Math.max(Math.max(0, sets), safeDirect + safeIndirect);
        int level = effectiveThresholds.levelOf(completedSets);
        return new MuscleState(muscle, completedSets, safeDirect, safeIndirect, Math.max(0, plannedSets),
                recentDays, completedSets > 0, level, target);
    }

    /** 无数据（灰色）状态。 */
    public static MuscleState emptyState(BodyMuscle muscle, LevelThresholds thresholds) {
        return new MuscleState(muscle, 0, 0, 0, 0, null, false, 0, false);
    }

    /** 全部区域的无数据状态（按枚举顺序）。 */
    public static List<MuscleState> emptyStates(LevelThresholds thresholds) {
        LevelThresholds effectiveThresholds = thresholds == null ? LevelThresholds.DEFAULT : thresholds;
        List<MuscleState> states = new ArrayList<>(BodyMuscle.values().length);
        for (BodyMuscle muscle : BodyMuscle.values()) {
            states.add(emptyState(muscle, effectiveThresholds));
        }
        return Collections.unmodifiableList(states);
    }

    /**
     * 由若干区域状态组装视图模型：缺失区域自动补成灰色，图例/来源/免责声明使用默认文案。
     *
     * <p>时间窗文案由调用方注入（例如“本周”）；为空时视图不显示时间窗。</p>
     */
    public static BodyMapModel model(List<MuscleState> states, String windowLabel, BodyMapTexts texts) {
        return model(states, windowLabel, texts, LevelThresholds.DEFAULT);
    }

    /** 同上，使用自定义量级阈值。 */
    public static BodyMapModel model(List<MuscleState> states, String windowLabel, BodyMapTexts texts,
            LevelThresholds thresholds) {
        BodyMapTexts effectiveTexts = texts == null ? BodyMapTexts.chinese() : texts;
        LevelThresholds effectiveThresholds = thresholds == null ? LevelThresholds.DEFAULT : thresholds;
        List<MuscleState> effectiveStates = states == null ? List.of() : states;
        boolean hasTarget = false;
        for (MuscleState state : effectiveStates) {
            if (state != null && state.target()) {
                hasTarget = true;
                break;
            }
        }
        return BodyMapModel.create(effectiveStates, effectiveThresholds,
                defaultLegend(effectiveTexts, effectiveThresholds, hasTarget),
                windowLabel == null ? "" : windowLabel, effectiveTexts.dataSourceNote(),
                effectiveTexts.disclaimer());
    }

    /** 全灰空模型：用于“尚无训练数据”的页面状态（仍显示图例与免责声明）。 */
    public static BodyMapModel emptyModel(BodyMapTexts texts) {
        return emptyModel(texts, LevelThresholds.DEFAULT);
    }

    /** 全灰空模型（自定义阈值）。 */
    public static BodyMapModel emptyModel(BodyMapTexts texts, LevelThresholds thresholds) {
        BodyMapTexts effectiveTexts = texts == null ? BodyMapTexts.chinese() : texts;
        LevelThresholds effectiveThresholds = thresholds == null ? LevelThresholds.DEFAULT : thresholds;
        return BodyMapModel.create(emptyStates(effectiveThresholds), effectiveThresholds,
                defaultLegend(effectiveTexts, effectiveThresholds, false), "",
                effectiveTexts.dataSourceNote(), effectiveTexts.disclaimer());
    }

    /** 默认图例（无数据 + 4 个量级 + 计划中 + 近期训练，可选动作目标）。 */
    public static List<LegendEntry> defaultLegend(BodyMapTexts texts, LevelThresholds thresholds) {
        return defaultLegend(texts, thresholds, false);
    }

    /** 默认图例；{@code includeTarget} 为真时追加“动作目标”标记。 */
    public static List<LegendEntry> defaultLegend(BodyMapTexts texts, LevelThresholds thresholds,
            boolean includeTarget) {
        BodyMapTexts effectiveTexts = texts == null ? BodyMapTexts.chinese() : texts;
        LevelThresholds effectiveThresholds = thresholds == null ? LevelThresholds.DEFAULT : thresholds;
        List<LegendEntry> entries = new ArrayList<>();
        entries.add(new LegendEntry("no-data", effectiveTexts.legendNoData(),
                effectiveTexts.legendNoDataDescription(), 0, true, false, false, false));
        for (int level = 1; level <= 4; level++) {
            entries.add(new LegendEntry("level-" + level,
                    effectiveTexts.legendLevel(level, effectiveThresholds),
                    effectiveTexts.legendLevelDescription(), level, false, false, false, false));
        }
        entries.add(new LegendEntry("planned", effectiveTexts.legendPlanned(),
                effectiveTexts.legendPlannedDescription(), -1, false, true, false, false));
        entries.add(new LegendEntry("recent", effectiveTexts.legendRecent(),
                effectiveTexts.legendRecentDescription(), -1, false, false, true, false));
        if (includeTarget) {
            entries.add(new LegendEntry("target", effectiveTexts.legendTarget(),
                    effectiveTexts.legendTargetDescription(), -1, false, false, false, true));
        }
        return Collections.unmodifiableList(entries);
    }

    /** 最近训练天数是否落在默认近期窗口（7 天）内。 */
    public static boolean isRecent(Integer recentDays) {
        return recentDays != null && recentDays >= 0 && recentDays <= RECENT_WINDOW_DAYS;
    }
}

