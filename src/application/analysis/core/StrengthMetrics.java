package application.analysis.core;

import intelligence.AlgorithmVersion;
import intelligence.DataCompleteness;
import intelligence.E1rmCalculator;
import intelligence.QualityFlags;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 3.3-B3 力量指标：同动作可比 e1RM 与最大工作重量。
 *
 * <p>硬性口径：
 * <ul>
 *   <li>只统计 {@link AnalysisDataset.SetInfo#effective()} 组；热身/跳过/未完成保留在明细但不进入计算；</li>
 *   <li>e1RM 用 {@link E1rmCalculator}（Epley：2–10 次；1 次按实测；失败/高次数组不估计），
 *       RIR/RPE 按组原值传入，未知不作推断；</li>
 *   <li>按 exerciseId 分组（缺失时用动作名 + 动作类型兜底）；不同动作/变体绝不合并或横比，
 *       同名多变体分别输出并标记 {@link #FLAG_MULTIPLE_VARIANTS}；</li>
 *   <li>可估计样本 &lt; 2 → value=null + INSUFFICIENT，原因写入 qualityFlags，绝不按 0；</li>
 *   <li>证据为组级 {@link EvidenceRef#set}，最佳组排第一，便于下钻。</li>
 * </ul>
 */
public final class StrengthMetrics {

    /** 力量目标主指标：同动作最好 e1RM（kg）。 */
    public static final String METRIC_E1RM = MetricCatalog.STRENGTH_E1RM.id();
    /** 同动作最大有效工作重量（kg）。 */
    public static final String METRIC_TOP_WEIGHT = MetricCatalog.STRENGTH_TOP_WEIGHT.id();
    /** 同名动作存在多个 exerciseId（不同动作/器械变体）：分开输出、不横向比较。 */
    public static final String FLAG_MULTIPLE_VARIANTS = "MULTIPLE_EXERCISE_VARIANTS";

    /** e1RM 至少要有 2 个可估计有效组，单组只算一次测量，不构成同动作可比表现。 */
    private static final int MIN_E1RM_SETS = MetricCatalog.STRENGTH_E1RM.minimumSamples();
    private static final int MAX_EVIDENCE = 100;
    /** 只表示计算方法、不降低数据完整度的标记。 */
    private static final Set<String> NEUTRAL_FLAGS = Set.of(QualityFlags.SINGLE_MEASURED);

    private StrengthMetrics() {
    }

    /** 输出每个动作的 e1RM 与最大工作重量；没有组时返回空列表。 */
    public static List<MetricObservation> observations(AnalysisDataset dataset) {
        if (dataset == null || dataset.sets().isEmpty()) {
            return List.of();
        }
        Map<String, ExerciseGroup> groups = group(dataset);
        Map<String, Integer> nameCounts = new LinkedHashMap<>();
        for (ExerciseGroup group : groups.values()) {
            nameCounts.merge(group.displayName(), 1, Integer::sum);
        }
        List<ExerciseGroup> ordered = new ArrayList<>(groups.values());
        ordered.sort(Comparator.comparing(ExerciseGroup::displayName).thenComparing(ExerciseGroup::key));
        List<MetricObservation> result = new ArrayList<>(ordered.size() * 2);
        for (ExerciseGroup group : ordered) {
            result.add(e1rmObservation(dataset, group, nameCounts));
        }
        for (ExerciseGroup group : ordered) {
            result.add(topWeightObservation(dataset, group, nameCounts));
        }
        return List.copyOf(result);
    }

    // ------------------------------------------------------------------
    // 分组：exerciseId 优先，名字 + 动作类型兜底；绝不按名字跨 ID 合并
    // ------------------------------------------------------------------

    private static Map<String, ExerciseGroup> group(AnalysisDataset dataset) {
        Map<String, String> typeById = new LinkedHashMap<>();
        Map<String, Set<String>> typesByName = new LinkedHashMap<>();
        for (AnalysisDataset.ExerciseInfo info : dataset.exercises()) {
            typeById.putIfAbsent(info.id(), info.exerciseType());
            String name = info.name() == null ? "" : info.name().trim();
            if (!name.isEmpty()) {
                typesByName.computeIfAbsent(name, key -> new TreeSet<>()).add(info.exerciseType());
            }
        }
        Map<String, ExerciseGroup> groups = new TreeMap<>();
        for (AnalysisDataset.SetInfo set : dataset.sets()) {
            String id = set.exerciseId() == null ? "" : set.exerciseId().trim();
            String name = set.exerciseName() == null ? "" : set.exerciseName().trim();
            String key;
            if (!id.isEmpty()) {
                key = "id:" + id;
            } else {
                String type = typeById.getOrDefault(id, "");
                if (type.isEmpty()) {
                    Set<String> types = typesByName.get(name);
                    type = types != null && types.size() == 1 ? types.iterator().next() : "UNKNOWN";
                }
                key = "name:" + name + "|" + type;
            }
            groups.computeIfAbsent(key, ignored -> new ExerciseGroup(key, name)).add(set);
        }
        return groups;
    }

    /** 单个动作分组：保留全部组（用于解释排除原因），值只取 effective 组。 */
    private static final class ExerciseGroup {
        private final String key;
        private final List<AnalysisDataset.SetInfo> sets = new ArrayList<>();
        private String displayName;

        private ExerciseGroup(String key, String displayName) {
            this.key = key;
            this.displayName = displayName == null ? "" : displayName.trim();
        }

        private String key() {
            return key;
        }

        private String displayName() {
            if (displayName != null && !displayName.isEmpty()) {
                return displayName;
            }
            if (key.startsWith("id:")) {
                String id = key.substring(3);
                int separator = id.lastIndexOf(':');
                return separator < 0 ? id : id.substring(0, separator);
            }
            return "UNKNOWN_EXERCISE";
        }

        private void add(AnalysisDataset.SetInfo set) {
            sets.add(set);
            if ((displayName == null || displayName.isEmpty()) && set.exerciseName() != null
                    && !set.exerciseName().isBlank()) {
                displayName = set.exerciseName().trim();
            }
        }
    }

    // ------------------------------------------------------------------
    // strength_e1rm_kg
    // ------------------------------------------------------------------

    private static MetricObservation e1rmObservation(AnalysisDataset dataset, ExerciseGroup group,
                                                     Map<String, Integer> nameCounts) {
        Set<String> flags = new TreeSet<>();
        Set<String> excludedFlags = new TreeSet<>();
        List<AnalysisDataset.SetInfo> effective = new ArrayList<>();
        List<ScoredSet> estimable = new ArrayList<>();
        if (nameCounts.getOrDefault(group.displayName(), 0) > 1) {
            flags.add(FLAG_MULTIPLE_VARIANTS);
        }
        for (AnalysisDataset.SetInfo set : group.sets) {
            if (!set.effective()) {
                addExclusionFlag(set, excludedFlags);
                continue;
            }
            effective.add(set);
            Double value = E1rmCalculator.estimate(set.weightKg(), set.reps(), true, false,
                    set.rir(), set.rawRpe(), set.failed(), flags);
            if (value != null) {
                estimable.add(new ScoredSet(set, value));
            }
        }
        LocalDate start = dataset.firstDate();
        LocalDate end = dataset.lastDate();
        String scope = scope(group, nameCounts);
        if (estimable.size() < MIN_E1RM_SETS) {
            Set<String> insufficientFlags = new TreeSet<>(flags);
            insufficientFlags.addAll(excludedFlags);
            insufficientFlags.add(estimable.isEmpty()
                    ? QualityFlags.NO_HISTORY : QualityFlags.INSUFFICIENT_HISTORY);
            return new MetricObservation(METRIC_E1RM, MetricCatalog.STRENGTH_E1RM, null, "kg",
                    scope, start, end, estimable.size(), effective.size(),
                    DataCompleteness.INSUFFICIENT, List.copyOf(insufficientFlags),
                    AnalysisRules.RULE_VERSION, groupEvidence(group));
        }
        estimable.sort(StrengthMetrics::compareE1rm);
        return new MetricObservation(METRIC_E1RM, MetricCatalog.STRENGTH_E1RM,
                round(estimable.get(0).value()), "kg", scope, start, end, estimable.size(),
                effective.size(), completenessOf(flags), List.copyOf(flags),
                AnalysisRules.RULE_VERSION, scoredEvidence(estimable));
    }

    private static int compareE1rm(ScoredSet left, ScoredSet right) {
        int byValue = Double.compare(right.value(), left.value());
        if (byValue != 0) {
            return byValue;
        }
        int byDate = compareDate(left.set().date(), right.set().date());
        return byDate != 0 ? byDate : left.set().id().compareTo(right.set().id());
    }

    // ------------------------------------------------------------------
    // strength_top_weight_kg
    // ------------------------------------------------------------------

    private static MetricObservation topWeightObservation(AnalysisDataset dataset, ExerciseGroup group,
                                                          Map<String, Integer> nameCounts) {
        Set<String> flags = new TreeSet<>();
        Set<String> excludedFlags = new TreeSet<>();
        List<AnalysisDataset.SetInfo> effective = new ArrayList<>();
        List<AnalysisDataset.SetInfo> valid = new ArrayList<>();
        if (nameCounts.getOrDefault(group.displayName(), 0) > 1) {
            flags.add(FLAG_MULTIPLE_VARIANTS);
        }
        for (AnalysisDataset.SetInfo set : group.sets) {
            if (!set.effective()) {
                addExclusionFlag(set, excludedFlags);
                continue;
            }
            effective.add(set);
            if (set.weightKg() > 0 && set.reps() > 0) {
                valid.add(set);
            } else if (set.weightKg() <= 0) {
                flags.add(QualityFlags.UNKNOWN_WEIGHT);
            } else {
                flags.add(QualityFlags.INVALID_REPS);
            }
        }
        LocalDate start = dataset.firstDate();
        LocalDate end = dataset.lastDate();
        String scope = scope(group, nameCounts);
        if (valid.isEmpty()) {
            Set<String> insufficientFlags = new TreeSet<>(flags);
            insufficientFlags.addAll(excludedFlags);
            if (effective.isEmpty()) {
                insufficientFlags.add(QualityFlags.NO_HISTORY);
            }
            return new MetricObservation(METRIC_TOP_WEIGHT, MetricCatalog.STRENGTH_TOP_WEIGHT, null,
                    "kg", scope, start, end, 0, effective.size(),
                    DataCompleteness.INSUFFICIENT, List.copyOf(insufficientFlags),
                    AnalysisRules.RULE_VERSION, groupEvidence(group));
        }
        valid.sort(StrengthMetrics::compareTopWeight);
        List<EvidenceRef> evidence = new ArrayList<>();
        for (AnalysisDataset.SetInfo set : valid) {
            if (evidence.size() >= MAX_EVIDENCE) {
                break;
            }
            evidence.add(evidence(set));
        }
        return new MetricObservation(METRIC_TOP_WEIGHT, MetricCatalog.STRENGTH_TOP_WEIGHT,
                round(valid.get(0).weightKg()), "kg", scope, start, end, valid.size(),
                effective.size(), completenessOf(flags), List.copyOf(flags),
                AnalysisRules.RULE_VERSION, List.copyOf(evidence));
    }

    private static int compareTopWeight(AnalysisDataset.SetInfo left, AnalysisDataset.SetInfo right) {
        int byWeight = Double.compare(right.weightKg(), left.weightKg());
        if (byWeight != 0) {
            return byWeight;
        }
        int byDate = compareDate(left.date(), right.date());
        return byDate != 0 ? byDate : left.id().compareTo(right.id());
    }

    // ------------------------------------------------------------------
    // 公共小工具
    // ------------------------------------------------------------------

    private record ScoredSet(AnalysisDataset.SetInfo set, double value) {
    }

    private static void addExclusionFlag(AnalysisDataset.SetInfo set, Set<String> flags) {
        if (set.warmup()) {
            flags.add(QualityFlags.WARMUP_EXCLUDED);
        } else {
            flags.add(QualityFlags.INCOMPLETE_SET_EXCLUDED);
        }
    }

    private static String scope(ExerciseGroup group, Map<String, Integer> nameCounts) {
        String name = group.displayName();
        if (nameCounts.getOrDefault(name, 0) <= 1) {
            return name;
        }
        String variant = group.key.startsWith("id:") ? group.key.substring(3) : group.key;
        if (variant.startsWith("exercise:")) {
            variant = variant.substring("exercise:".length());
        }
        return name + " [" + variant + "]";
    }

    private static List<EvidenceRef> groupEvidence(ExerciseGroup group) {
        List<EvidenceRef> evidence = new ArrayList<>();
        for (AnalysisDataset.SetInfo set : group.sets) {
            if (evidence.size() >= MAX_EVIDENCE) {
                break;
            }
            evidence.add(evidence(set));
        }
        return List.copyOf(evidence);
    }

    private static List<EvidenceRef> scoredEvidence(List<ScoredSet> scored) {
        List<EvidenceRef> evidence = new ArrayList<>();
        for (ScoredSet item : scored) {
            if (evidence.size() >= MAX_EVIDENCE) {
                break;
            }
            evidence.add(evidence(item.set()));
        }
        return List.copyOf(evidence);
    }

    private static EvidenceRef evidence(AnalysisDataset.SetInfo set) {
        return EvidenceRef.set(set.id(), set.date(), set.exerciseName());
    }

    private static DataCompleteness completenessOf(Set<String> flags) {
        if (flags == null || flags.isEmpty()) {
            return DataCompleteness.FULL;
        }
        for (String flag : flags) {
            if (!NEUTRAL_FLAGS.contains(flag)) {
                return DataCompleteness.PARTIAL;
            }
        }
        return DataCompleteness.FULL;
    }

    private static int compareDate(LocalDate left, LocalDate right) {
        if (left == null && right == null) {
            return 0;
        }
        if (left == null) {
            return 1;
        }
        if (right == null) {
            return -1;
        }
        return left.compareTo(right);
    }

    private static double round(double value) {
        return BigDecimal.valueOf(value)
                .setScale(AlgorithmVersion.ROUNDING_SCALE, RoundingMode.HALF_UP).doubleValue();
    }
}
