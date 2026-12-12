package application.analysis.core;

import intelligence.DataCompleteness;
import model.TrainingPlan;
import service.PlannedWorkoutStore;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 3.3 统一分析入口：数据集（含计划版本/动作库 ID/身体/饮食）→ 指标观测 → 任务充分度。
 *
 * <p>数据集缓存签名包含全部影响指标的原始字段与只读补充数据；数据库不可用（单测/旧库）时
 * 退回空补充数据，不阻断纯计算口径。</p>
 */
public final class UnifiedAnalysisService {

    private static final AnalysisDatasetCache CACHE = new AnalysisDatasetCache();

    public AnalysisDataset dataset(TrainingPlan plan) {
        AnalysisDatasetEnrichment enrichment = safeEnrichment(plan);
        String signature = AnalysisDatasetCache.signature(plan, enrichment);
        AnalysisDataset cached = CACHE.get(signature);
        if (cached != null) {
            return cached;
        }
        AnalysisDataset dataset = AnalysisDatasetBuilder.from(plan, Instant.now(), enrichment);
        CACHE.put(signature, dataset);
        return dataset;
    }

    /** 固定生成时间用于测试/审计；不走缓存。 */
    public AnalysisDataset dataset(TrainingPlan plan, Instant generatedAt) {
        return AnalysisDatasetBuilder.from(plan, generatedAt);
    }

    /** 固定生成时间 + 显式补充数据（测试/离线流水线）；不走缓存。 */
    public AnalysisDataset dataset(TrainingPlan plan, Instant generatedAt,
                                   AnalysisDatasetEnrichment enrichment) {
        return AnalysisDatasetBuilder.from(plan, generatedAt, enrichment);
    }

    private static AnalysisDatasetEnrichment safeEnrichment(TrainingPlan plan) {
        if (plan == null) {
            return AnalysisDatasetEnrichment.empty();
        }
        try {
            return JdbcDatasetEnrichment.load(plan);
        } catch (RuntimeException e) {
            // 单测/旧库/未初始化数据库：补充数据为空，但训练组数据仍可分析。
            return AnalysisDatasetEnrichment.empty();
        }
    }

    public static void invalidateCache() {
        CACHE.invalidateAll();
    }

    public static int cacheSize() {
        return CACHE.size();
    }

    public List<MetricObservation> observations(AnalysisDataset dataset) {
        if (dataset == null) {
            return List.of();
        }
        AnalysisDataset.Counts c = dataset.counts();
        LocalDate start = dataset.firstDate();
        LocalDate end = dataset.lastDate();
        List<EvidenceRef> effectiveEvidence = dataset.sets().stream()
                .filter(AnalysisDataset.SetInfo::effective)
                .limit(100)
                .map(set -> EvidenceRef.set(set.id(), set.date(), set.exerciseName()))
                .toList();
        List<String> flags = new ArrayList<>();
        if (c.effectiveWorkingSets() > 0 && c.rpeSamples() < c.effectiveWorkingSets()) {
            flags.add("UNKNOWN_RPE_PRESENT");
        }
        if (c.skippedSets() + c.pendingSets() + c.warmupSets() > 0) {
            flags.add("EXCLUDED_SETS_PRESENT");
        }
        if (dataset.sets().stream().anyMatch(s -> s.effective() && s.weightKg() <= 0)) {
            flags.add("BODYWEIGHT_OR_ZERO_WEIGHT");
        }
        List<MetricObservation> result = new ArrayList<>();
        result.add(observation(MetricCatalog.EFFECTIVE_SETS, c.effectiveWorkingSets(),
                c.effectiveWorkingSets() > 0 ? DataCompleteness.FULL : DataCompleteness.INSUFFICIENT,
                start, end, c.effectiveWorkingSets(), c.effectiveWorkingSets(),
                flags, effectiveEvidence));
        result.add(observation(MetricCatalog.EFFECTIVE_VOLUME, c.effectiveVolumeKg(),
                c.effectiveWorkingSets() > 0 ? DataCompleteness.FULL : DataCompleteness.INSUFFICIENT,
                start, end, c.effectiveWorkingSets(), c.effectiveWorkingSets(), flags, effectiveEvidence));
        DataCompleteness rpeCompleteness = c.rpeSamples() == 0 ? DataCompleteness.INSUFFICIENT
                : c.rpeSamples() < c.effectiveWorkingSets() ? DataCompleteness.PARTIAL : DataCompleteness.FULL;
        result.add(new MetricObservation("average_rpe", MetricCatalog.AVERAGE_RPE, c.averageRpe(),
                "rpe", "ALL", start, end, c.rpeSamples(), c.effectiveWorkingSets(), rpeCompleteness,
                flags, AnalysisRules.RULE_VERSION, effectiveEvidence));
        result.add(observation(MetricCatalog.EFFECTIVE_SESSIONS, c.effectiveSessions(),
                c.effectiveSessions() > 0 ? DataCompleteness.FULL : DataCompleteness.INSUFFICIENT,
                start, end, c.effectiveSessions(), c.effectiveWorkingSets(), flags, effectiveEvidence));
        result.add(observation(MetricCatalog.TRAINING_DAYS, c.distinctTrainingDays(),
                c.distinctTrainingDays() > 0 ? DataCompleteness.FULL : DataCompleteness.INSUFFICIENT,
                start, end, c.distinctTrainingDays(), c.effectiveWorkingSets(), flags, effectiveEvidence));
        result.add(observation(MetricCatalog.EFFECTIVE_EXERCISES, c.effectiveExercises(),
                c.effectiveExercises() > 0 ? DataCompleteness.FULL : DataCompleteness.INSUFFICIENT,
                start, end, c.effectiveExercises(), c.effectiveWorkingSets(), flags, effectiveEvidence));
        for (Map.Entry<String, List<AnalysisDataset.SetInfo>> entry : setsByExercise(dataset).entrySet()) {
            List<AnalysisDataset.SetInfo> values = entry.getValue();
            double volume = values.stream().mapToDouble(AnalysisDataset.SetInfo::volumeKg).sum();
            List<EvidenceRef> evidence = values.stream().limit(50)
                    .map(set -> EvidenceRef.set(set.id(), set.date(), set.exerciseName())).toList();
            result.add(new MetricObservation("exercise_volume_kg", MetricCatalog.EXERCISE_VOLUME, volume,
                    "kg", entry.getKey(), start, end, values.size(), values.size(),
                    DataCompleteness.FULL, flags, AnalysisRules.RULE_VERSION, evidence));
        }
        // 力量目标使用同动作可比 e1RM / 最大重量，不以总训练量替代力量进步。
        result.addAll(StrengthMetrics.observations(dataset));
        addBodyWeightObservation(dataset, result);
        return result;
    }

    /**
     * 含日程处方达成率的指标全集（自适应决策使用）：基础指标 + 处方达成率。
     */
    public List<MetricObservation> observations(AnalysisDataset dataset,
                                                List<PlannedWorkoutStore.ScheduledWorkout> schedule,
                                                LocalDate until) {
        List<MetricObservation> result = new ArrayList<>(observations(dataset));
        result.addAll(PrescriptionCompliance.observations(dataset, schedule, until));
        return result;
    }

    private static void addBodyWeightObservation(AnalysisDataset dataset, List<MetricObservation> result) {
        AnalysisDataset.MeasurementInfo latest = null;
        if (dataset != null) {
            for (AnalysisDataset.MeasurementInfo measurement : dataset.measurements()) {
                if (!JdbcDatasetEnrichment.KIND_WEIGHT.equalsIgnoreCase(measurement.kind())
                        || measurement.value() == null) {
                    continue;
                }
                if (latest == null || measurement.date().isAfter(latest.date())) {
                    latest = measurement;
                }
            }
        }
        List<String> flags = new ArrayList<>();
        List<EvidenceRef> evidence = new ArrayList<>();
        Double value = latest == null ? null : latest.value();
        if (latest == null) {
            flags.add("NO_BODY_WEIGHT_MEASUREMENT");
        } else {
            evidence.add(new EvidenceRef("MEASUREMENT", latest.id(), latest.date(),
                    AnalysisRules.SOURCE_LOCAL, latest.kind()));
        }
        result.add(new MetricObservation(MetricCatalog.BODY_WEIGHT.id(), MetricCatalog.BODY_WEIGHT,
                value, MetricCatalog.BODY_WEIGHT.unit(), "ALL",
                latest == null ? null : latest.date(), latest == null ? null : latest.date(),
                latest == null ? 0 : 1, 0,
                latest == null ? DataCompleteness.INSUFFICIENT : DataCompleteness.FULL,
                flags, AnalysisRules.RULE_VERSION, evidence));
    }

    public List<SufficiencyAssessment> assessments(AnalysisDataset dataset) {
        return new ArrayList<>(ProfessionalSufficiency.assessAll(dataset).values());
    }

    public MetricObservation observation(AnalysisDataset dataset, String metricId, String scope) {
        return find(observations(dataset), metricId, scope);
    }

    /** 含日程处方达成率的单指标查询；决策/目标进度使用。 */
    public MetricObservation observation(AnalysisDataset dataset, String metricId, String scope,
                                         List<PlannedWorkoutStore.ScheduledWorkout> schedule,
                                         LocalDate until) {
        return find(observations(dataset, schedule, until), metricId, scope);
    }

    private static MetricObservation find(List<MetricObservation> values, String metricId, String scope) {
        for (MetricObservation observation : values) {
            if (observation.metricId().equals(metricId)
                    && (scope == null || scope.isBlank() || observation.scope().equals(scope))) {
                return observation;
            }
        }
        return null;
    }

    private static MetricObservation observation(MetricDefinition definition, double value,
                                                 DataCompleteness completeness, LocalDate start,
                                                 LocalDate end, int samples, int effectiveSets,
                                                 List<String> flags, List<EvidenceRef> evidence) {
        return new MetricObservation(definition.id(), definition, value, definition.unit(), "ALL",
                start, end, samples, effectiveSets, completeness, flags,
                AnalysisRules.RULE_VERSION, evidence);
    }

    private static Map<String, List<AnalysisDataset.SetInfo>> setsByExercise(AnalysisDataset dataset) {
        Map<String, List<AnalysisDataset.SetInfo>> values = new LinkedHashMap<>();
        for (AnalysisDataset.SetInfo set : dataset.sets()) {
            if (set.effective()) {
                values.computeIfAbsent(set.exerciseName(), key -> new ArrayList<>()).add(set);
            }
        }
        return values;
    }
}
