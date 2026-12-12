package domain.exercise;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.Locale;
import java.util.UUID;

import intelligence.TrackingType;
import model.ExerciseType;
import model.MuscleGroup;

/**
 * 稳定 ID 与归一化/启发式工具（EX-01）。
 *
 * <p>ID 使用 UUID v3（{@link UUID#nameUUIDFromBytes(byte[])}，基于 MD5 命名空间），
 * 命名空间字符串固定，因此同一动作名在不同机器、重复迁移之间生成同一个 UUID：</p>
 * <ul>
 *   <li>内置动作：{@code FitnessAnalyzer:exercise:<归一化中文名>}；</li>
 *   <li>用户/历史未知动作：{@code FitnessAnalyzer:exercise:user:<归一化名称>}，
 *       与内置命名空间分离，避免未来目录新增同名动作时静默撞 ID。</li>
 * </ul>
 *
 * <p>归一化只做“同一名称的不同写法”收敛（全角/半角、空白、大小写、常见标点），
 * 不做同义词替换；同义词由别名表显式维护，避免把“杠铃卧推”和“卧推”混成同一动作。</p>
 */
public final class ExerciseIds {

    /** 内置动作 ID 命名空间前缀。 */
    public static final String BUILTIN_NAMESPACE = "FitnessAnalyzer:exercise:";
    /** 用户/导入未知动作 ID 命名空间前缀。 */
    public static final String CUSTOM_NAMESPACE = "FitnessAnalyzer:exercise:user:";

    private ExerciseIds() {
    }

    /** 内置动作的确定性稳定 ID。 */
    public static String builtinId(String nameZh) {
        return uuid(BUILTIN_NAMESPACE + normalizeName(nameZh));
    }

    /** 历史未知/用户自定义动作的确定性稳定 ID（与内置命名空间隔离）。 */
    public static String customId(String rawName) {
        return uuid(CUSTOM_NAMESPACE + normalizeName(rawName));
    }

    /** 是否为确定性 ID（本工具生成的 UUID v3 形状）。 */
    public static boolean isDeterministic(String exerciseId) {
        if (exerciseId == null || exerciseId.isBlank()) {
            return false;
        }
        try {
            UUID uuid = UUID.fromString(exerciseId);
            return uuid.version() == 3;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * 名称归一化：NFKC（全角→半角、兼容字符折叠）、空白折叠、英文小写。
     *
     * <p>仅用于 ID 生成与“同名不同写法”判定；匹配键请用 {@link #matchKey(String)}。</p>
     */
    public static String normalizeName(String raw) {
        if (raw == null) {
            return "";
        }
        String value = Normalizer.normalize(raw, Normalizer.Form.NFKC);
        value = value.replace((char) 0x00A0, ' ').replace((char) 0x3000, ' ');
        value = value.trim().replaceAll("\\s+", " ");
        return value.toLowerCase(Locale.ROOT);
    }

    /**
     * 匹配键：在 {@link #normalizeName(String)} 基础上去除所有空白与标点，只保留字母/数字/汉字。
     *
     * <p>用于别名归一化与历史名称匹配（例如“引体向上 (辅助)”与“引体向上（辅助）”同键）。</p>
     */
    public static String matchKey(String raw) {
        String normalized = normalizeName(raw);
        StringBuilder builder = new StringBuilder(normalized.length());
        for (int i = 0; i < normalized.length(); i++) {
            char c = normalized.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                builder.append(c);
            }
        }
        return builder.toString();
    }

    /** 去掉“版本 N / vN / _变式 / 末尾序号”后的变式基准名（归一化后）；无变式特征时返回原名。 */
    public static String variantBaseName(String raw) {
        String current = normalizeName(raw);
        for (int pass = 0; pass < 3; pass++) {
            String stripped = stripOneVariantSuffix(current);
            if (stripped.equals(current) || stripped.isBlank()) {
                break;
            }
            current = stripped;
        }
        return current;
    }

    private static String stripOneVariantSuffix(String value) {
        String[] patterns = {
                "^(.*?)\\s*\\(\\s*(?:版本|ver|v)\\s*\\d+\\s*\\)$",
                "^(.*?)\\s+(?:版本|ver|v)\\s*\\d+$",
                "^(.*?)_\\s*(?:版本|ver|v)\\s*\\d+$",
                "^(.*?)_\\s*变式(?:\\s*\\d+)?$",
                "^(.*?)\\s+\\d+$"
        };
        for (String pattern : patterns) {
            java.util.regex.Matcher matcher = java.util.regex.Pattern.compile(pattern)
                    .matcher(value);
            if (matcher.matches()) {
                String base = matcher.group(1).trim();
                if (!base.isBlank()) {
                    return base;
                }
            }
        }
        return value;
    }

    private static String uuid(String namespaceName) {
        return UUID.nameUUIDFromBytes(namespaceName.getBytes(StandardCharsets.UTF_8)).toString();
    }

    /**
     * 追踪类型启发式推断：返回类型 + 依据，无法判断时 CUSTOM。
     *
     * <p>规则（按顺序，第一条命中即返回）：</p>
     * <ol>
     *   <li>拉伸肌群 → DURATION；</li>
     *   <li>有氧/计时/Tabata 肌群：距离类关键词 → DISTANCE_TIME，否则 DURATION；</li>
     *   <li>名称含“辅助” → ASSISTED_REPS（辅助重量不是外部负荷）；</li>
     *   <li>距离类关键词 → DISTANCE_TIME；</li>
     *   <li>等长/静力关键词 → ISOMETRIC；</li>
     *   <li>时长类关键词（支撑/拉伸/放松/开合跳/跳绳/高抬腿/波比/计时/爬行）→ DURATION；</li>
     *   <li>负重动作 → WEIGHT_REPS；自重动作 → BODYWEIGHT_REPS；</li>
     *   <li>其余 → CUSTOM（未知不伪造重量×次数口径）。</li>
     * </ol>
     */
    public static TrackingInference inferTracking(ExerciseType type, MuscleGroup group,
                                                  String equipment, String nameZh) {
        String name = nameZh == null ? "" : nameZh;
        if (group == MuscleGroup.STRETCH) {
            return new TrackingInference(TrackingType.DURATION, "肌群=拉伸，按静态拉伸时长记录");
        }
        if (group == MuscleGroup.CARDIO) {
            if (containsAny(name, DISTANCE_KEYWORDS)) {
                return new TrackingInference(TrackingType.DISTANCE_TIME,
                        "肌群=有氧且名称含距离类关键词，按距离+时间记录");
            }
            return new TrackingInference(TrackingType.DURATION, "肌群=有氧，按时间记录");
        }
        if (group == MuscleGroup.TIMED || group == MuscleGroup.TABATA) {
            return new TrackingInference(TrackingType.DURATION,
                    "肌群=" + group.name() + "，按时长记录");
        }
        if (name.contains("辅助")) {
            return new TrackingInference(TrackingType.ASSISTED_REPS,
                    "名称含“辅助”，辅助重量不是外部负荷");
        }
        if (containsAny(name, DISTANCE_KEYWORDS)) {
            return new TrackingInference(TrackingType.DISTANCE_TIME, "名称含距离类关键词");
        }
        if (containsAny(name, ISOMETRIC_KEYWORDS)) {
            return new TrackingInference(TrackingType.ISOMETRIC, "名称含等长/静力关键词");
        }
        if (containsAny(name, DURATION_KEYWORDS)) {
            return new TrackingInference(TrackingType.DURATION, "名称含时长类关键词");
        }
        if (type == ExerciseType.WEIGHTED) {
            return new TrackingInference(TrackingType.WEIGHT_REPS, "负重动作，按重量×次数记录");
        }
        if (type == ExerciseType.BODYWEIGHT) {
            return new TrackingInference(TrackingType.BODYWEIGHT_REPS, "自重动作，按次数记录");
        }
        return new TrackingInference(TrackingType.CUSTOM, "无法从名称/类型/肌群判断追踪类型");
    }

    private static final String[] DISTANCE_KEYWORDS = {
            "跑", "走", "骑行", "单车", "游泳", "划船机", "登山机", "椭圆机", "滑雪", "冲刺"
    };
    private static final String[] ISOMETRIC_KEYWORDS = {
            "等长", "静力", "静蹲", "靠墙", "保持", "静止", "静态"
    };
    private static final String[] DURATION_KEYWORDS = {
            "支撑", "拉伸", "放松", "泡沫轴", "开合跳", "跳绳", "高抬腿", "波比",
            "计时", "tabata", "登山者", "爬行", "悬垂拉伸"
    };

    private static boolean containsAny(String text, String[] keywords) {
        for (String keyword : keywords) {
            if (text.toLowerCase(Locale.ROOT).contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 动作模式启发式推断；无法可靠判断时返回 null（不强行归类）。
     */
    public static MovementPattern inferMovementPattern(MuscleGroup group, String nameZh) {
        String name = nameZh == null ? "" : nameZh;
        if (group == MuscleGroup.STRETCH || group == MuscleGroup.WARMUP) {
            return MovementPattern.MOBILITY;
        }
        if (group == MuscleGroup.CARDIO || group == MuscleGroup.TABATA) {
            return MovementPattern.CARDIO;
        }
        if (group == MuscleGroup.FULL_BODY || group == MuscleGroup.FUNCTIONAL) {
            if (containsAny(name, new String[] {"波比", "开合跳", "高抬腿", "登山", "跑", "跳"})) {
                return MovementPattern.CARDIO;
            }
            if (name.contains("农夫") || name.contains("行走")) {
                return MovementPattern.CARRY;
            }
        }
        if (name.contains("农夫") || name.contains("携重") || name.contains("负重行走")) {
            return MovementPattern.CARRY;
        }
        if (containsAny(name, new String[] {"箭步", "弓步", "保加利亚", "分腿蹲"})) {
            return MovementPattern.LUNGE;
        }
        if (name.contains("深蹲") || (name.endsWith("蹲") && !name.contains("分腿"))) {
            return MovementPattern.SQUAT;
        }
        if (name.contains("硬拉") || name.contains("早安") || name.contains("髋屈伸")
                || name.contains("挺髋")) {
            return MovementPattern.HINGE;
        }
        if (name.contains("引体") || name.contains("下拉") || name.contains("高位拉")) {
            return MovementPattern.VERTICAL_PULL;
        }
        if (name.contains("划船") || name.contains("面拉") || name.contains("反向飞鸟")
                || name.contains("后束")) {
            return MovementPattern.HORIZONTAL_PULL;
        }
        if (name.contains("推举") || name.contains("推肩") || name.contains("肩推")
                || name.contains("倒立") || name.contains("双杠臂屈伸")) {
            return MovementPattern.VERTICAL_PUSH;
        }
        if (name.contains("卧推") || name.contains("推胸") || name.contains("胸推")
                || name.contains("俯卧撑")) {
            return MovementPattern.HORIZONTAL_PUSH;
        }
        if (name.contains("平板") || name.contains("卷腹") || name.contains("举腿")
                || name.contains("转体") || name.contains("仰卧起坐") || name.contains("支撑")
                || name.contains("超人") || name.contains("鸟狗")) {
            return MovementPattern.CORE;
        }
        if (name.contains("弯举") || name.contains("臂屈伸") || name.contains("下压")
                || name.contains("侧平举") || name.contains("前平举") || name.contains("提踵")
                || name.contains("腿屈伸") || name.contains("腿弯举") || name.contains("耸肩")
                || name.contains("飞鸟") || name.contains("夹胸")) {
            return MovementPattern.ISOLATION;
        }
        return null;
    }
}
