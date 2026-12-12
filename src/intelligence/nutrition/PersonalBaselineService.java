package intelligence.nutrition;

import intelligence.DataCompleteness;
import intelligence.Metric;
import intelligence.MetricWindow;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.WeekFields;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * ALG-05 个人基线服务（纯内存）：按指标维护近 4–8 周中位数/四分位分布、样本数、充分度、版本与来源。
 *
 * <p>支持重建（rebuild）、删除（delete）、纠错（correct：整组替换后重建）、追加/移除单条样本；
 * 不写数据库、不训练黑盒模型、不把 LLM 自述当事实。实例非跨线程共享使用（方法同步，仅供单实例）。</p>
 */
public final class PersonalBaselineService {

    /** 体重基线指标。 */
    public static final String METRIC_BODY_WEIGHT = "m3.baseline.body_weight_kg";
    /** e1RM 基线指标。 */
    public static final String METRIC_E1RM = "m3.baseline.e1rm_kg";
    /** 训练量（工作组吨位）基线指标。 */
    public static final String METRIC_TRAINING_VOLUME = "m3.baseline.training_volume_kg";
    /** 工作组数基线指标。 */
    public static final String METRIC_WORKING_SETS = "m3.baseline.working_sets";
    /** 饮食完整度基线指标（0–1 比例）。 */
    public static final String METRIC_DIET_COMPLETENESS = "m3.baseline.diet_completeness_ratio";

    private static final Map<String, String> DEFAULT_UNITS = Map.of(
            METRIC_BODY_WEIGHT, "kg",
            METRIC_E1RM, "kg",
            METRIC_TRAINING_VOLUME, "kg",
            METRIC_WORKING_SETS, "sets",
            METRIC_DIET_COMPLETENESS, "ratio");

    private final BaselinePolicy policy;
    private final Map<String, List<PersonalBaselineSample>> samplesByMetric = new LinkedHashMap<>();
    private final Map<String, String> unitsByMetric = new HashMap<>();
    private final Map<String, PersonalBaseline> baselines = new LinkedHashMap<>();

    /** 使用默认策略（近 8 周、至少 4 个样本）。 */
    public PersonalBaselineService() {
        this(BaselinePolicy.defaults());
    }

    /** 使用自定义策略。 */
    public PersonalBaselineService(BaselinePolicy policy) {
        this.policy = policy == null ? BaselinePolicy.defaults() : policy;
    }

    /** 当前策略。 */
    public BaselinePolicy policy() {
        return policy;
    }

    /**
     * 重建某指标基线（整组样本替换）。
     *
     * @param metricId 指标 ID
     * @param unit     单位；null 使用默认单位
     * @param samples  样本集合（可含窗口外/重复样本，窗口外会被裁剪并标记）
     * @param asOf     统计截止日（必填）
     * @return 新基线（样本不足时 metric.value=null 且带标记）
     */
    public synchronized PersonalBaseline rebuild(String metricId, String unit,
                                                 List<PersonalBaselineSample> samples, LocalDate asOf) {
        if (metricId == null || metricId.isBlank()) {
            throw new IllegalArgumentException("基线指标 ID 不能为空");
        }
        if (asOf == null) {
            throw new IllegalArgumentException("基线统计截止日不能为空");
        }
        String effectiveUnit = unit == null || unit.isBlank() ? defaultUnitFor(metricId) : unit.trim();
        List<PersonalBaselineSample> all = validSamples(samples);
        LocalDate start = asOf.minusDays(policy.windowWeeks() * 7L - 1);
        List<PersonalBaselineSample> windowSamples = new ArrayList<>();
        for (PersonalBaselineSample sample : all) {
            if (!sample.date().isBefore(start) && !sample.date().isAfter(asOf)) {
                windowSamples.add(sample);
            }
        }
        windowSamples.sort(Comparator.comparing(PersonalBaselineSample::date));
        Set<String> flags = new TreeSet<>();
        if (windowSamples.size() < all.size()) {
            flags.add(NutritionFlags.BASELINE_WINDOW_TRIMMED);
        }
        List<Double> values = new ArrayList<>(windowSamples.size());
        LinkedHashSet<String> sourceIds = new LinkedHashSet<>();
        TreeSet<String> weeks = new TreeSet<>();
        WeekFields weekFields = WeekFields.ISO;
        for (PersonalBaselineSample sample : windowSamples) {
            values.add(sample.value());
            if (!sample.sourceId().isBlank()) {
                sourceIds.add(sample.sourceId());
            }
            weeks.add(sample.date().get(weekFields.weekBasedYear()) + "-"
                    + sample.date().get(weekFields.weekOfWeekBasedYear()));
        }
        int sampleCount = values.size();
        int weeksCovered = weeks.size();
        Double median = null;
        Double p25 = null;
        Double p75 = null;
        DataCompleteness completeness;
        if (sampleCount < policy.minSamples()) {
            completeness = DataCompleteness.INSUFFICIENT;
            flags.add(NutritionFlags.BASELINE_INSUFFICIENT_SAMPLES);
        } else {
            median = round2(WeightSmoother.median(values));
            p25 = round2(WeightSmoother.percentile(values, NutritionAlgorithmVersion.BASELINE_PERCENTILE_25));
            p75 = round2(WeightSmoother.percentile(values, NutritionAlgorithmVersion.BASELINE_PERCENTILE_75));
            boolean full = sampleCount >= policy.fullSamples() && weeksCovered >= policy.minWeeksForFull();
            completeness = full ? DataCompleteness.FULL : DataCompleteness.PARTIAL;
            if (weeksCovered < policy.minWeeksForFull()) {
                flags.add(NutritionFlags.BASELINE_WEEKS_INSUFFICIENT);
            }
        }
        MetricWindow window = MetricWindow.range(start, asOf);
        Metric metric = new Metric(metricId.trim(), median, effectiveUnit, window, sampleCount,
                completeness, flags, NutritionAlgorithmVersion.ALG_05, capEvidence(sourceIds));
        String method = "WINDOWED_MEDIAN_IQR_" + policy.windowWeeks() + "W";
        PersonalBaseline baseline = new PersonalBaseline(metricId.trim(), effectiveUnit,
                policy.windowWeeks(), metric, p25, p75, sampleCount, weeksCovered, method,
                Instant.now(), capEvidence(sourceIds));
        samplesByMetric.put(metricId.trim(), List.copyOf(all));
        unitsByMetric.put(metricId.trim(), effectiveUnit);
        baselines.put(metricId.trim(), baseline);
        return baseline;
    }

    /** 重建（使用默认单位）。 */
    public synchronized PersonalBaseline rebuild(String metricId, List<PersonalBaselineSample> samples,
                                                 LocalDate asOf) {
        String key = metricId == null ? null : metricId.trim();
        return rebuild(metricId, key == null ? null : unitsByMetric.get(key), samples, asOf);
    }

    /** 纠错：整组替换样本并重建（等价于 rebuild，语义化入口，便于审计与 UI 调用）。 */
    public synchronized PersonalBaseline correct(String metricId, List<PersonalBaselineSample> correctedSamples,
                                                 LocalDate asOf) {
        return rebuild(metricId, correctedSamples, asOf);
    }

    /** 追加一条样本并重建；指标不存在时自动创建（单位取默认值）。 */
    public synchronized PersonalBaseline appendSample(String metricId, PersonalBaselineSample sample,
                                                      LocalDate asOf) {
        if (sample == null) {
            throw new IllegalArgumentException("追加的基线样本不能为空");
        }
        String key = metricId == null ? "" : metricId.trim();
        List<PersonalBaselineSample> existing = new ArrayList<>(
                samplesByMetric.getOrDefault(key, List.of()));
        existing.add(sample);
        return rebuild(metricId, unitsByMetric.get(key), existing, asOf);
    }

    /** 按来源 ID 移除样本并重建（纠错/删除单条数据后调用）。 */
    public synchronized PersonalBaseline removeSample(String metricId, String sourceId, LocalDate asOf) {
        String key = metricId == null ? "" : metricId.trim();
        List<PersonalBaselineSample> existing = samplesByMetric.getOrDefault(key, List.of());
        List<PersonalBaselineSample> remaining = new ArrayList<>();
        String target = sourceId == null ? "" : sourceId.trim();
        for (PersonalBaselineSample sample : existing) {
            if (!sample.sourceId().equals(target)) {
                remaining.add(sample);
            }
        }
        return rebuild(metricId, unitsByMetric.get(key), remaining, asOf);
    }

    /** 删除某指标基线及其样本；不存在返回 false。 */
    public synchronized boolean delete(String metricId) {
        if (metricId == null) {
            return false;
        }
        String key = metricId.trim();
        unitsByMetric.remove(key);
        samplesByMetric.remove(key);
        return baselines.remove(key) != null;
    }

    /** 清空全部基线。 */
    public synchronized void clear() {
        samplesByMetric.clear();
        unitsByMetric.clear();
        baselines.clear();
    }

    /** 查询某指标基线。 */
    public synchronized Optional<PersonalBaseline> find(String metricId) {
        if (metricId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(baselines.get(metricId.trim()));
    }

    /** 全部基线（按指标 ID 排序）。 */
    public synchronized List<PersonalBaseline> all() {
        List<PersonalBaseline> result = new ArrayList<>(baselines.values());
        result.sort(Comparator.comparing(PersonalBaseline::metricId));
        return List.copyOf(result);
    }

    /** 默认单位；未知指标返回空串。 */
    public static String defaultUnitFor(String metricId) {
        return metricId == null ? "" : DEFAULT_UNITS.getOrDefault(metricId.trim(), "");
    }

    private static Double round2(Double value) {
        if (value == null || !Double.isFinite(value)) {
            return null;
        }
        double scale = Math.pow(10.0, NutritionAlgorithmVersion.BASELINE_ROUNDING_SCALE);
        return Math.round(value * scale) / scale;
    }

    private static List<PersonalBaselineSample> validSamples(List<PersonalBaselineSample> samples) {
        List<PersonalBaselineSample> result = new ArrayList<>();
        if (samples == null) {
            return result;
        }
        for (PersonalBaselineSample sample : samples) {
            if (sample != null && sample.value() != null && Double.isFinite(sample.value())) {
                result.add(sample);
            }
        }
        return result;
    }

    private static List<String> capEvidence(Set<String> sourceIds) {
        List<String> result = new ArrayList<>(sourceIds);
        if (result.size() <= NutritionAlgorithmVersion.MAX_EVIDENCE_REFS) {
            return List.copyOf(result);
        }
        return List.copyOf(result.subList(0, NutritionAlgorithmVersion.MAX_EVIDENCE_REFS));
    }
}
