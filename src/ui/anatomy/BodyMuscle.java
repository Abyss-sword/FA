package ui.anatomy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.LinkedHashSet;

import model.MuscleGroup;

/**
 * 人体肌群图的肌群区域定义（M3 SVG 人体肌群图）。
 *
 * <p>每个枚举常量是一个可交互的身体区域，而不是一块精确的解剖肌肉：
 * 区域与既有 {@link MuscleGroup} 对齐，并尽量复用
 * {@code service.ExerciseCatalog.regionKeys(MuscleGroup)} 里的区域键
 * （例如 {@code back.lats}、{@code shoulders.front}），方便把动作记录直接映射到图上。
 * 没有细分区域键的肌群（臀部、小腿、颈部、有氧）使用整块大肌群区域。
 *
 * <p><b>边界</b>：颜色只表达“记录到的训练组数量级”，不是医学恢复结论；
 * 本枚举只描述结构与数据归属，不包含任何颜色或样式值。
 */
public enum BodyMuscle {

    /** 颈部（正视）。 */
    NECK("neck", MuscleGroup.NECK, null, BodyView.FRONT),

    /** 三角肌前束（正视）。 */
    SHOULDERS_FRONT("shoulders.front", MuscleGroup.SHOULDERS, "shoulders.front", BodyView.FRONT),

    /** 三角肌中束（正视）。 */
    SHOULDERS_MID("shoulders.mid", MuscleGroup.SHOULDERS, "shoulders.mid", BodyView.FRONT),

    /** 上胸（正视）。 */
    CHEST_UPPER("chest.upper", MuscleGroup.CHEST, "upper", BodyView.FRONT),

    /** 中下胸（正视）。 */
    CHEST_MIDLOWER("chest.midlower", MuscleGroup.CHEST, "midlower", BodyView.FRONT),

    /** 肱二头肌（正视）。 */
    ARMS_BICEPS("arms.biceps", MuscleGroup.ARMS, "arms.biceps", BodyView.FRONT),

    /** 前臂（正视）。 */
    ARMS_FOREARM("arms.forearm", MuscleGroup.ARMS, "arms.forearm", BodyView.FRONT),

    /** 腹直肌（正视）。 */
    CORE_ABS("core.abs", MuscleGroup.CORE, "core.abs", BodyView.FRONT),

    /** 侧腹（正视）。 */
    CORE_OBLIQUES("core.obliques", MuscleGroup.CORE, "core.obliques", BodyView.FRONT),

    /** 核心稳定（正视腰部束带，代表稳定类动作的汇总，不是单块肌肉）。 */
    CORE_STABILITY("core.stability", MuscleGroup.CORE, "core.stability", BodyView.FRONT),

    /** 股四头肌（正视）。 */
    LEGS_QUADS("legs.quads", MuscleGroup.LEGS, "legs.quads", BodyView.FRONT),

    /** 斜方肌（背视，复用上斜方区域键）。 */
    BACK_TRAPS("back.traps", MuscleGroup.TRAPS, "back.uppertrap", BodyView.BACK),

    /** 中下斜方（背视）。 */
    BACK_MIDLOW_TRAP("back.midlowertrap", MuscleGroup.BACK, "back.midlowertrap", BodyView.BACK),

    /** 背阔肌（背视）。 */
    BACK_LATS("back.lats", MuscleGroup.BACK, "back.lats", BodyView.BACK),

    /** 大圆肌（背视）。 */
    BACK_TERES("back.teres", MuscleGroup.BACK, "back.teres", BodyView.BACK),

    /** 菱形肌（背视）。 */
    BACK_RHOMBOIDS("back.rhomboids", MuscleGroup.BACK, "back.rhomboids", BodyView.BACK),

    /** 竖脊肌（背视）。 */
    BACK_ERECTOR("back.erector", MuscleGroup.BACK, "back.erector", BodyView.BACK),

    /** 三角肌后束（背视）。 */
    SHOULDERS_REAR("shoulders.rear", MuscleGroup.SHOULDERS, "shoulders.rear", BodyView.BACK),

    /** 肱三头肌（背视）。 */
    ARMS_TRICEPS("arms.triceps", MuscleGroup.ARMS, "arms.triceps", BodyView.BACK),

    /** 臀部（背视）。 */
    GLUTES("glutes", MuscleGroup.GLUTES, null, BodyView.BACK),

    /** 腘绳肌（背视）。 */
    LEGS_HAMSTRINGS("legs.hamstrings", MuscleGroup.LEGS, "legs.hamstrings", BodyView.BACK),

    /** 小腿（背视）。 */
    CALVES("calves", MuscleGroup.CALVES, null, BodyView.BACK),

    /** 有氧（辅助区域，不是局部肌肉；单独用胶囊形节点展示记录量级）。 */
    CARDIO("cardio", MuscleGroup.CARDIO, null, BodyView.AUX);

    /** 区域所在的人体视图。 */
    public enum BodyView {
        /** 正视人体。 */
        FRONT,
        /** 背视人体。 */
        BACK,
        /** 人体轮廓之外的辅助区域（例如有氧）。 */
        AUX
    }

    private final String id;
    private final MuscleGroup muscleGroup;
    private final String regionKey;
    private final BodyView view;

    BodyMuscle(String id, MuscleGroup muscleGroup, String regionKey, BodyView view) {
        this.id = id;
        this.muscleGroup = muscleGroup;
        this.regionKey = regionKey;
        this.view = view;
    }

    /** 稳定的区域 id，用于点击回调、数据映射与选中状态（如 {@code back.lats}）。 */
    public String id() {
        return id;
    }

    /** 所属大肌群（与 {@link model.MuscleGroup} 对齐）。 */
    public MuscleGroup muscleGroup() {
        return muscleGroup;
    }

    /**
     * 对应的动作库细分区域键；没有细分区域时为 {@code null}。
     *
     * <p>取值与 {@code service.ExerciseCatalog.regionKeys(MuscleGroup)} 返回的键一致；
     * 本包不直接依赖该类，避免 UI 组件与动作目录耦合。
     */
    public String regionKey() {
        return regionKey;
    }

    /** 该区域画在正视、背视还是辅助区域。 */
    public BodyView view() {
        return view;
    }

    /** 指定视图中的区域，按枚举声明顺序（也是键盘 Tab 顺序与文字摘要顺序）。 */
    public static List<BodyMuscle> inView(BodyView view) {
        List<BodyMuscle> result = new ArrayList<>();
        for (BodyMuscle muscle : values()) {
            if (muscle.view == view) {
                result.add(muscle);
            }
        }
        return Collections.unmodifiableList(result);
    }

    /** 全部区域（按枚举顺序）。 */
    public static List<BodyMuscle> all() {
        return Collections.unmodifiableList(List.of(values()));
    }

    /** 所有被覆盖的动作库细分区域键（不含只有大肌群的区域）。 */
    public static Set<String> regionKeys() {
        Set<String> keys = new LinkedHashSet<>();
        for (BodyMuscle muscle : values()) {
            if (muscle.regionKey != null) {
                keys.add(muscle.regionKey);
            }
        }
        return Collections.unmodifiableSet(keys);
    }

    /** 按稳定 id 查找；未知/空白返回空。 */
    public static Optional<BodyMuscle> fromId(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(BY_ID.get(id));
    }

    /** 按动作库区域键查找；未知/空白返回空。 */
    public static Optional<BodyMuscle> fromRegionKey(String regionKey) {
        if (regionKey == null || regionKey.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(BY_REGION.get(regionKey));
    }

    /**
     * 按大肌群 + 可选细分区域键查找。
     *
     * <p>有区域键时优先按区域键匹配；没有区域键时只有“该肌群恰好对应一个区域”才返回，
     * 避免把整个大肌群的数字复制到多个细分区域上造成重复计数。
     */
    public static Optional<BodyMuscle> fromMuscleGroupAndRegion(MuscleGroup group, String regionKey) {
        if (group == null) {
            return Optional.empty();
        }
        if (regionKey != null && !regionKey.isBlank()) {
            Optional<BodyMuscle> byRegion = fromRegionKey(regionKey);
            if (byRegion.isPresent()) {
                return byRegion;
            }
        }
        BodyMuscle single = null;
        for (BodyMuscle muscle : values()) {
            if (muscle.muscleGroup != group) {
                continue;
            }
            if (single != null) {
                return Optional.empty();
            }
            single = muscle;
        }
        return Optional.ofNullable(single);
    }

    private static final Map<String, BodyMuscle> BY_ID;
    private static final Map<String, BodyMuscle> BY_REGION;

    static {
        Map<String, BodyMuscle> byId = new LinkedHashMap<>();
        Map<String, BodyMuscle> byRegion = new LinkedHashMap<>();
        for (BodyMuscle muscle : values()) {
            BodyMuscle previous = byId.put(muscle.id, muscle);
            if (previous != null) {
                throw new IllegalStateException("BodyMuscle id 重复: " + muscle.id);
            }
            if (muscle.regionKey != null) {
                previous = byRegion.put(muscle.regionKey, muscle);
                if (previous != null) {
                    throw new IllegalStateException("BodyMuscle 区域键重复: " + muscle.regionKey);
                }
            }
        }
        BY_ID = Collections.unmodifiableMap(byId);
        BY_REGION = Collections.unmodifiableMap(byRegion);
    }

    @Override
    public String toString() {
        return id;
    }
}

