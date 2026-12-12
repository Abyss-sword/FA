package application.analysis.core;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 3.3-B3 目标类型 → 指标选项注册表（Goal State 的受控指标白名单）。
 *
 * <p>硬性规则：
 * <ul>
 *   <li>目标只能绑定本单位列出的指标；未列出的指标 {@link #allows} 返回 false；</li>
 *   <li>STRENGTH 主指标固定为 {@code strength_e1rm_kg}，明确禁止 {@code effective_volume_kg}
 *       冒充力量主指标；</li>
 *   <li>FAT_LOSS 只绑定身体测量来源的 {@code body_weight_kg}；</li>
 *   <li>方向只列与该目标语义相符的 UP/DOWN/MAINTAIN，不做自由文本。</li>
 * </ul>
 */
public final class GoalMetricCatalog {

    public static final String GOAL_STRENGTH = "STRENGTH";
    public static final String GOAL_HYPERTROPHY = "HYPERTROPHY";
    public static final String GOAL_FAT_LOSS = "FAT_LOSS";
    public static final String GOAL_RECOVERY = "RECOVERY";
    public static final String GOAL_CONSISTENCY = "CONSISTENCY";

    public static final String DIRECTION_UP = "UP";
    public static final String DIRECTION_DOWN = "DOWN";
    public static final String DIRECTION_MAINTAIN = "MAINTAIN";

    /** 一个目标类型可选的指标：中文/英文名、单位、允许的目标方向。 */
    public record MetricOption(String metricId, String labelZh, String labelEn, String unit,
                               Set<String> directions) {
        public MetricOption {
            if (metricId == null || metricId.isBlank()) {
                throw new IllegalArgumentException("metricId 不能为空");
            }
            metricId = metricId.trim();
            labelZh = labelZh == null ? "" : labelZh;
            labelEn = labelEn == null ? "" : labelEn;
            unit = unit == null ? "" : unit;
            directions = directions == null || directions.isEmpty()
                    ? Set.of() : Set.copyOf(new LinkedHashSet<>(directions));
        }
    }

    private static final Set<String> UP_OR_MAINTAIN = orderedSet(DIRECTION_UP, DIRECTION_MAINTAIN);
    private static final Set<String> DOWN_OR_MAINTAIN = orderedSet(DIRECTION_DOWN, DIRECTION_MAINTAIN);

    /** 目标类型 → 指标选项（顺序即 UI 展示顺序，第一个为默认主指标）。 */
    private static final Map<String, List<MetricOption>> OPTIONS = buildOptions();
    private static final Map<String, String> DEFAULT_METRIC = buildDefaults();
    /** 指标 → 单位（与 MetricCatalog 定义保持一致）。 */
    private static final Map<String, String> UNITS = buildUnits();

    private GoalMetricCatalog() {
    }

    /** 未知/空目标类型返回空列表（不做猜测）。 */
    public static List<MetricOption> forGoalType(String goalType) {
        return OPTIONS.getOrDefault(normalize(goalType), List.of());
    }

    /** 该目标类型是否允许把该指标作为目标指标；未知目标类型一律 false。 */
    public static boolean allows(String goalType, String metricId) {
        if (metricId == null || metricId.isBlank()) {
            return false;
        }
        String normalizedMetric = metricId.trim();
        for (MetricOption option : forGoalType(goalType)) {
            if (option.metricId().equals(normalizedMetric)) {
                return true;
            }
        }
        return false;
    }

    /** 默认主指标；未知目标类型返回 null（不套用力量/体重等猜测）。 */
    /**
     * RC3 明确指标样本门槛：不用 datasetVersion/scope 猜测指标类型。
     * 力量 e1RM/top weight 与训练量需要至少 2 个有效样本；依从率需要 2 个计划窗口；
     * 身体测量等单次可测指标最低 1 个。
     */
    public static int minimumSamples(String metricId) {
        String id = metricId == null ? "" : metricId.trim().toLowerCase(java.util.Locale.ROOT);
        return switch (id) {
            case "strength_e1rm_kg", "strength_top_weight_kg", "effective_volume_kg",
                    "effective_sets", "prescription_compliance_ratio" -> 2;
            default -> 1;
        };
    }

    public static String defaultMetric(String goalType) {
        return DEFAULT_METRIC.get(normalize(goalType));
    }

    /** 指标单位；未知指标返回空串（不伪造单位）。 */
    public static String unitOf(String metricId) {
        if (metricId == null || metricId.isBlank()) {
            return "";
        }
        return UNITS.getOrDefault(metricId.trim(), "");
    }

    private static Map<String, List<MetricOption>> buildOptions() {
        Map<String, List<MetricOption>> options = new LinkedHashMap<>();
        options.put(GOAL_STRENGTH, List.of(
                new MetricOption(MetricCatalog.STRENGTH_E1RM.id(), "估算 1RM", "Estimated 1RM",
                        "kg", UP_OR_MAINTAIN),
                new MetricOption(MetricCatalog.STRENGTH_TOP_WEIGHT.id(), "最大工作重量", "Top working weight",
                        "kg", UP_OR_MAINTAIN),
                new MetricOption(MetricCatalog.PRESCRIPTION_COMPLIANCE.id(), "计划遵从度", "Prescription compliance",
                        "ratio", UP_OR_MAINTAIN)));
        options.put(GOAL_HYPERTROPHY, List.of(
                new MetricOption(MetricCatalog.EFFECTIVE_VOLUME.id(), "有效训练量", "Effective volume",
                        "kg", UP_OR_MAINTAIN),
                new MetricOption(MetricCatalog.EFFECTIVE_SETS.id(), "有效工作组", "Effective sets",
                        "set", UP_OR_MAINTAIN),
                new MetricOption(MetricCatalog.PRESCRIPTION_COMPLIANCE.id(), "计划遵从度", "Prescription compliance",
                        "ratio", UP_OR_MAINTAIN)));
        options.put(GOAL_FAT_LOSS, List.of(
                new MetricOption(MetricCatalog.BODY_WEIGHT.id(), "体重", "Body weight",
                        "kg", DOWN_OR_MAINTAIN)));
        options.put(GOAL_RECOVERY, List.of(
                new MetricOption(MetricCatalog.AVERAGE_RPE.id(), "平均 RPE", "Average RPE",
                        "rpe", DOWN_OR_MAINTAIN),
                new MetricOption(MetricCatalog.EFFECTIVE_SESSIONS.id(), "有效训练次数", "Effective sessions",
                        "session", UP_OR_MAINTAIN),
                new MetricOption(MetricCatalog.TRAINING_DAYS.id(), "训练日数", "Training days",
                        "day", UP_OR_MAINTAIN)));
        options.put(GOAL_CONSISTENCY, List.of(
                new MetricOption(MetricCatalog.TRAINING_DAYS.id(), "训练日数", "Training days",
                        "day", UP_OR_MAINTAIN),
                new MetricOption(MetricCatalog.EFFECTIVE_SESSIONS.id(), "有效训练次数", "Effective sessions",
                        "session", UP_OR_MAINTAIN)));
        return Map.copyOf(options);
    }

    private static Map<String, String> buildDefaults() {
        Map<String, String> defaults = new LinkedHashMap<>();
        for (Map.Entry<String, List<MetricOption>> entry : OPTIONS.entrySet()) {
            if (!entry.getValue().isEmpty()) {
                defaults.put(entry.getKey(), entry.getValue().get(0).metricId());
            }
        }
        return Map.copyOf(defaults);
    }

    private static Map<String, String> buildUnits() {
        Map<String, String> units = new LinkedHashMap<>();
        for (MetricDefinition definition : List.of(
                MetricCatalog.EFFECTIVE_SETS,
                MetricCatalog.EFFECTIVE_VOLUME,
                MetricCatalog.AVERAGE_RPE,
                MetricCatalog.EFFECTIVE_SESSIONS,
                MetricCatalog.TRAINING_DAYS,
                MetricCatalog.EFFECTIVE_EXERCISES,
                MetricCatalog.EXERCISE_VOLUME,
                MetricCatalog.STRENGTH_E1RM,
                MetricCatalog.STRENGTH_TOP_WEIGHT,
                MetricCatalog.PRESCRIPTION_COMPLIANCE,
                MetricCatalog.BODY_WEIGHT)) {
            units.put(definition.id(), definition.unit());
        }
        return Map.copyOf(units);
    }

    private static Set<String> orderedSet(String... values) {
        Set<String> result = new LinkedHashSet<>();
        for (String value : values) {
            result.add(value);
        }
        return Set.copyOf(result);
    }

    private static String normalize(String goalType) {
        return goalType == null ? "" : goalType.trim().toUpperCase(Locale.ROOT);
    }
}
