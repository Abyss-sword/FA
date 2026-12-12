package ui.anatomy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 人体肌群图的完整视图模型（M3 SVG 人体肌群图）。
 *
 * <p>本类是纯数据契约，不依赖数据库或分析服务。调用方按“每肌群一组状态 + 图例 + 说明文本”
 * 组装模型后交给 {@link BodyMuscleMapView}；模型会保证 {@link BodyMuscle} 的每个区域都有状态，
 * 缺失的区域自动补成 level 0 / 无数据（界面显示灰色），不会虚构强度。
 *
 * <p>典型注入方式：
 * <pre>{@code
 * List<MuscleState> states = List.of(
 *         BodyMapData.state(BodyMuscle.BACK_LATS, 12, 8, 4, 4, 1),
 *         BodyMapData.state(BodyMuscle.CHEST_UPPER, 0, 0, 0, 3, null));
 * BodyMapModel model = BodyMapData.model(states, "本周", BodyMapTexts.current());
 * view.setModel(model);
 * }</pre>
 *
 * <p>{@code legend}、{@code dataSourceNote} 与 {@code disclaimer} 都属于数据契约：
 * 分析口径变化时由调用方替换文案，而不是让视图写死解释。
 */
public record BodyMapModel(
        List<MuscleState> states,
        LevelThresholds thresholds,
        List<LegendEntry> legend,
        String windowLabel,
        String dataSourceNote,
        String disclaimer) {

    /** 规范化状态列表：补齐缺失区域、按枚举顺序排序、校验重复。 */
    public BodyMapModel {
        thresholds = thresholds == null ? LevelThresholds.DEFAULT : thresholds;
        Map<BodyMuscle, MuscleState> byMuscle = new EnumMap<>(BodyMuscle.class);
        if (states != null) {
            for (MuscleState state : states) {
                if (state == null) {
                    throw new IllegalArgumentException("states 不能包含 null");
                }
                MuscleState previous = byMuscle.put(state.muscle(), state);
                if (previous != null) {
                    throw new IllegalArgumentException("同一肌群出现了多个状态: " + state.muscle().id());
                }
            }
        }
        List<MuscleState> ordered = new ArrayList<>(BodyMuscle.values().length);
        for (BodyMuscle muscle : BodyMuscle.values()) {
            MuscleState state = byMuscle.get(muscle);
            ordered.add(state == null ? BodyMapData.emptyState(muscle, thresholds) : state);
        }
        states = Collections.unmodifiableList(ordered);
        legend = legend == null ? List.of() : List.copyOf(legend);
        windowLabel = windowLabel == null ? "" : windowLabel;
        dataSourceNote = dataSourceNote == null ? "" : dataSourceNote;
        disclaimer = disclaimer == null ? "" : disclaimer;
    }

    /** 组装模型（状态缺失会自动补成全灰）。 */
    public static BodyMapModel create(List<MuscleState> states, LevelThresholds thresholds,
            List<LegendEntry> legend, String windowLabel, String dataSourceNote, String disclaimer) {
        return new BodyMapModel(states, thresholds, legend, windowLabel, dataSourceNote, disclaimer);
    }

    /** 按肌群取状态；模型内所有区域都有状态，不会返回 {@code null}。 */
    public MuscleState stateOf(BodyMuscle muscle) {
        if (muscle == null) {
            return null;
        }
        for (MuscleState state : states) {
            if (state.muscle() == muscle) {
                return state;
            }
        }
        return null;
    }

    /** 按稳定 id 取状态；未知 id 返回空。 */
    public Optional<MuscleState> findState(String muscleId) {
        return BodyMuscle.fromId(muscleId).map(this::stateOf);
    }

    /** 当前被标记为“动作目标”的区域（按枚举顺序）。 */
    public List<BodyMuscle> targetMuscles() {
        List<BodyMuscle> targets = new ArrayList<>();
        for (MuscleState state : states) {
            if (state.target()) {
                targets.add(state.muscle());
            }
        }
        return Collections.unmodifiableList(targets);
    }

    /** 任意区域是否有完成组记录（决定显示空状态提示）。 */
    public boolean hasAnyData() {
        for (MuscleState state : states) {
            if (state.hasData()) {
                return true;
            }
        }
        return false;
    }

    /** 任意区域是否有计划组（仅用于判断是否显示“计划中”图例）。 */
    public boolean hasAnyPlanned() {
        for (MuscleState state : states) {
            if (state.plannedSets() > 0) {
                return true;
            }
        }
        return false;
    }
}

