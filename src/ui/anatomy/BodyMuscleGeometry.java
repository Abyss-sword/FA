package ui.anatomy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * 人体肌群图的 SVG 几何数据（M3 SVG 人体肌群图）。
 *
 * <p>几何只追求“能辨认出正视/背视人体与主要区域”，不是 3D 解剖或医学示意图。
 * 坐标系固定为 200 × 390：正视与背视各用一份相同的轮廓（{@link #silhouettePaths()}），
 * 肌群区域用 {@link javafx.scene.shape.SVGPath} 的 path 数据绘制；辅助区域（有氧）使用胶囊形。
 *
 * <p>本类只提供字符串，不创建 JavaFX 节点、不包含颜色，因此可以在无工具包的纯单元测试中检查
 * “每个区域都有几何数据”。颜色与描边由 CSS 样式类决定（见 {@code BodyMuscleMapView}）。
 */
public final class BodyMuscleGeometry {

    /** 单个人体画布的逻辑宽度。 */
    public static final double VIEW_WIDTH = 200;

    /** 单个人体画布的逻辑高度。 */
    public static final double VIEW_HEIGHT = 390;

    /** 辅助区域胶囊的逻辑宽度。 */
    public static final double AUX_WIDTH = 104;

    /** 辅助区域胶囊的逻辑高度。 */
    public static final double AUX_HEIGHT = 38;

    private static final Map<BodyMuscle, String> FRONT_PATHS = new EnumMap<>(BodyMuscle.class);
    private static final Map<BodyMuscle, String> BACK_PATHS = new EnumMap<>(BodyMuscle.class);

    private static final String AUX_PILL_PATH =
            "M 8,5 L 92,5 Q 97,5 97,10 L 97,26 Q 97,31 92,31 L 8,31 Q 3,31 3,26 L 3,10 Q 3,5 8,5 Z";

    static {
        // ---------- 正视 ----------
        FRONT_PATHS.put(BodyMuscle.NECK,
                "M 90,52 L 110,52 L 111,66 Q 100,71 89,66 Z");
        FRONT_PATHS.put(BodyMuscle.SHOULDERS_FRONT,
                "M 72,64 Q 64,70 63,82 Q 69,92 80,88 L 82,72 Q 78,66 72,64 Z "
                        + "M 128,64 Q 136,70 137,82 Q 131,92 120,88 L 118,72 Q 122,66 128,64 Z");
        FRONT_PATHS.put(BodyMuscle.SHOULDERS_MID,
                "M 63,84 Q 57,94 58,110 Q 65,116 71,106 L 70,90 Q 67,85 63,84 Z "
                        + "M 137,84 Q 143,94 142,110 Q 135,116 129,106 L 130,90 Q 133,85 137,84 Z");
        FRONT_PATHS.put(BodyMuscle.CHEST_UPPER,
                "M 82,70 L 98,76 L 98,94 L 82,96 Q 79,82 82,70 Z "
                        + "M 118,70 L 102,76 L 102,94 L 118,96 Q 121,82 118,70 Z");
        FRONT_PATHS.put(BodyMuscle.CHEST_MIDLOWER,
                "M 82,98 L 98,96 L 98,122 L 84,118 Q 80,108 82,98 Z "
                        + "M 118,98 L 102,96 L 102,122 L 116,118 Q 120,108 118,98 Z");
        FRONT_PATHS.put(BodyMuscle.ARMS_BICEPS,
                "M 68,90 Q 60,110 56,136 Q 62,142 69,136 L 76,102 Q 72,94 68,90 Z "
                        + "M 132,90 Q 140,110 144,136 Q 138,142 131,136 L 124,102 Q 128,94 132,90 Z");
        FRONT_PATHS.put(BodyMuscle.ARMS_FOREARM,
                "M 52,140 Q 45,168 41,196 Q 47,202 53,196 L 61,144 Q 57,140 52,140 Z "
                        + "M 148,140 Q 155,168 159,196 Q 153,202 147,196 L 139,144 Q 143,140 148,140 Z");
        FRONT_PATHS.put(BodyMuscle.CORE_ABS,
                "M 89,124 L 111,124 L 112,168 L 88,168 Z");
        FRONT_PATHS.put(BodyMuscle.CORE_OBLIQUES,
                "M 76,122 L 88,124 L 88,168 L 78,164 Q 74,142 76,122 Z "
                        + "M 124,122 L 112,124 L 112,168 L 122,164 Q 126,142 124,122 Z");
        FRONT_PATHS.put(BodyMuscle.CORE_STABILITY,
                "M 74,168 L 126,168 L 128,182 L 72,182 Z");
        FRONT_PATHS.put(BodyMuscle.LEGS_QUADS,
                "M 76,202 L 96,202 L 94,270 L 78,270 Q 74,236 76,202 Z "
                        + "M 124,202 L 104,202 L 106,270 L 122,270 Q 126,236 124,202 Z");

        // ---------- 背视 ----------
        BACK_PATHS.put(BodyMuscle.BACK_TRAPS,
                "M 84,58 L 100,52 L 116,58 L 122,78 L 100,90 L 78,78 Z");
        BACK_PATHS.put(BodyMuscle.BACK_MIDLOW_TRAP,
                "M 84,92 L 116,92 L 112,118 L 88,118 Z");
        BACK_PATHS.put(BodyMuscle.BACK_LATS,
                "M 72,110 Q 82,120 88,148 L 84,178 L 70,168 Q 64,138 72,110 Z "
                        + "M 128,110 Q 118,120 112,148 L 116,178 L 130,168 Q 136,138 128,110 Z");
        BACK_PATHS.put(BodyMuscle.BACK_TERES,
                "M 74,104 Q 82,104 87,112 L 82,122 L 73,116 Z "
                        + "M 126,104 Q 118,104 113,112 L 118,122 L 127,116 Z");
        BACK_PATHS.put(BodyMuscle.BACK_RHOMBOIDS,
                "M 88,94 L 98,96 L 98,120 L 90,116 Z "
                        + "M 112,94 L 102,96 L 102,120 L 110,116 Z");
        BACK_PATHS.put(BodyMuscle.BACK_ERECTOR,
                "M 92,124 L 98,124 L 98,188 L 92,188 Z "
                        + "M 108,124 L 102,124 L 102,188 L 108,188 Z");
        BACK_PATHS.put(BodyMuscle.SHOULDERS_REAR,
                "M 68,76 Q 58,82 57,96 Q 64,104 74,98 L 78,82 Q 74,76 68,76 Z "
                        + "M 132,76 Q 142,82 143,96 Q 136,104 126,98 L 122,82 Q 126,76 132,76 Z");
        BACK_PATHS.put(BodyMuscle.ARMS_TRICEPS,
                "M 62,94 L 54,134 Q 58,142 64,140 L 72,102 Q 66,96 62,94 Z "
                        + "M 138,94 L 146,134 Q 142,142 136,140 L 128,102 Q 134,96 138,94 Z");
        BACK_PATHS.put(BodyMuscle.GLUTES,
                "M 76,198 Q 86,192 98,198 L 98,228 Q 86,236 76,228 Z "
                        + "M 124,198 Q 114,192 102,198 L 102,228 Q 114,236 124,228 Z");
        BACK_PATHS.put(BodyMuscle.LEGS_HAMSTRINGS,
                "M 78,234 L 96,234 L 94,292 L 79,292 Z "
                        + "M 122,234 L 104,234 L 106,292 L 121,292 Z");
        BACK_PATHS.put(BodyMuscle.CALVES,
                "M 81,298 L 94,298 L 90,358 L 80,358 Z "
                        + "M 119,298 L 106,298 L 110,358 L 120,358 Z");

        // 提前校验每个区域都有几何数据，避免运行时才暴露实现缺陷。
        for (BodyMuscle muscle : BodyMuscle.values()) {
            musclePath(muscle);
        }
    }

    private BodyMuscleGeometry() {
    }

    /**
     * 人体轮廓（头部、颈、躯干、双臂、双腿、脚）的 path 数据；正视/背视共用。
     *
     * <p>轮廓只做装饰与空间参考：节点不可聚焦、鼠标穿透，颜色由 CSS 决定。
     */
    public static List<String> silhouettePaths() {
        List<String> paths = new ArrayList<>();
        paths.add("M 83,36 A 17,21 0 1 1 117,36 A 17,21 0 1 1 83,36 Z");
        paths.add("M 89,52 L 111,52 L 112,68 L 88,68 Z");
        paths.add("M 76,60 Q 90,56 100,56 Q 110,56 124,60 Q 132,72 134,94 L 130,140 "
                + "Q 132,160 136,176 L 126,198 L 74,198 L 64,176 Q 68,160 70,140 L 66,94 "
                + "Q 68,72 76,60 Z");
        paths.add("M 68,64 Q 52,72 48,98 L 40,160 Q 38,178 46,181 Q 54,179 55,160 "
                + "L 63,104 Q 66,82 78,74 Z");
        paths.add("M 132,64 Q 148,72 152,98 L 160,160 Q 162,178 154,181 Q 146,179 145,160 "
                + "L 137,104 Q 134,82 122,74 Z");
        paths.add("M 74,198 L 96,198 L 94,258 L 88,330 L 82,372 L 68,372 L 70,330 L 72,258 Z");
        paths.add("M 104,198 L 126,198 L 128,258 L 130,330 L 132,372 L 118,372 "
                + "L 112,330 L 106,258 Z");
        paths.add("M 66,372 L 84,372 L 84,382 L 66,382 Z");
        paths.add("M 134,372 L 116,372 L 116,382 L 134,382 Z");
        return Collections.unmodifiableList(paths);
    }

    /** 辅助区域（有氧）胶囊路径。 */
    public static String auxPillPath() {
        return AUX_PILL_PATH;
    }

    /**
     * 指定肌群区域的 SVG path 数据。
     *
     * @throws IllegalArgumentException 传入 {@code null}
     * @throws IllegalStateException    区域没有几何数据（应为实现缺陷，测试会守护）
     */
    public static String musclePath(BodyMuscle muscle) {
        if (muscle == null) {
            throw new IllegalArgumentException("muscle 不能为空");
        }
        if (muscle.view() == BodyMuscle.BodyView.AUX) {
            return AUX_PILL_PATH;
        }
        Map<BodyMuscle, String> paths = muscle.view() == BodyMuscle.BodyView.FRONT
                ? FRONT_PATHS : BACK_PATHS;
        String path = paths.get(muscle);
        if (path == null || path.isBlank()) {
            throw new IllegalStateException("肌群缺少 SVG 几何数据: " + muscle.id());
        }
        return path;
    }

    /** 指定视图中的全部区域是否都有几何数据。 */
    public static boolean hasGeometryForAll() {
        for (BodyMuscle muscle : BodyMuscle.values()) {
            try {
                if (musclePath(muscle).isBlank()) {
                    return false;
                }
            } catch (IllegalStateException missing) {
                return false;
            }
        }
        return true;
    }
}

