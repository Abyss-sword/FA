package intelligence;

import model.Exercise;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * 历史特征层（ALG-02）：构造可比历史、最近 1–3 次有效记录、个人基线与趋势，并判断数据充分性。
 *
 * <p>可比口径：同动作名称 + 同追踪类型 + 同器械（器械未知时视为可比但标 EQUIPMENT_UNKNOWN）。
 * 只读取 COMPLETED 会话中的已完成工作组；未完成/热身/进行中会话不进入历史。
 * 数据不足时返回 INSUFFICIENT 的 Metric（value=null），不返回 0 冒充。
 */
public final class FeatureService {

    /** 个人基线：负重（kg，中位数）。 */
    public static final String METRIC_BASELINE_WEIGHT = "alg02.feature.baseline_weight_kg";
    /** 个人基线：e1RM（kg，中位数）。 */
    public static final String METRIC_BASELINE_E1RM = "alg02.feature.baseline_e1rm_kg";
    /** 趋势：e1RM 每周变化（kg/周，线性回归斜率）。 */
    public static final String METRIC_TREND_E1RM = "alg02.feature.trend_e1rm_kg_per_week";

    private final ExerciseMetaPort metaPort;

    public FeatureService() {
        this(CatalogExerciseMetaPort.builtIn());
    }

    public FeatureService(ExerciseMetaPort metaPort) {
        this.metaPort = metaPort == null ? CatalogExerciseMetaPort.builtIn() : metaPort;
    }

    /** 与 MetricService 使用同一份动作元数据（便于提前构造共享端口）。 */
    public static FeatureService of(MetricService metricService) {
        return new FeatureService(metricService == null ? CatalogExerciseMetaPort.builtIn() : metricService.metaPort());
    }

    /** 可比历史（按日期升序，每个会话只保留一条记录）。 */
    public List<ComparableSession> comparableHistory(TrainingPlan plan, String exerciseName) {
        if (plan == null || exerciseName == null || exerciseName.isBlank()) {
            return List.of();
        }
        String targetName = exerciseName.trim();
        Exercise targetExercise = plan.getExerciseByName(targetName);
        ExerciseMeta targetMeta = targetExercise == null ? null : metaOf(targetExercise);
        List<ComparableSession> history = new ArrayList<>();
        for (TrainingSession session : MetricService.sortedCompletedSessions(plan.getSessions())) {
            List<TrainingRecord> matching = new ArrayList<>();
            for (TrainingRecord record : session.getRecords()) {
                if (record.getExercise() != null && targetName.equals(record.getExercise().getName())) {
                    matching.add(record);
                }
            }
            if (matching.isEmpty()) {
                continue;
            }
            if (targetMeta == null) {
                targetMeta = metaOf(matching.get(0).getExercise());
            }
            ExerciseMeta recordMeta = metaOf(matching.get(0).getExercise());
            if (!targetMeta.comparableWith(recordMeta)) {
                continue;
            }
            List<SetOutcome> sets = new ArrayList<>();
            for (TrainingRecord record : matching) {
                for (TrainingSet set : record.getSets()) {
                    sets.add(toOutcome(set));
                }
            }
            if (sets.isEmpty()) {
                continue;
            }
            history.add(new ComparableSession(session.getDate(), targetName, recordMeta.trackingType(),
                    recordMeta.equipment(), sets, MetricService.sessionSourceId(session), true));
        }
        return List.copyOf(history);
    }

    /** 最近 limit 次有效记录（默认最多 3 次），按时间升序返回。 */
    public List<ComparableSession> recentSessions(List<ComparableSession> history, int limit) {
        if (history == null || history.isEmpty()) {
            return List.of();
        }
        int effective = limit <= 0 ? AlgorithmVersion.RECENT_SESSIONS_FOR_DECISION : limit;
        List<ComparableSession> valid = new ArrayList<>();
        for (ComparableSession session : history) {
            if (session != null && session.sessionCompleted() && session.completedWorkingSetCount() > 0) {
                valid.add(session);
            }
        }
        valid.sort(Comparator.comparing(ComparableSession::date));
        int from = Math.max(0, valid.size() - effective);
        return List.copyOf(valid.subList(from, valid.size()));
    }

    /** 最近 1–3 次有效记录（便捷入口）。 */
    public List<ComparableSession> recentSessions(TrainingPlan plan, String exerciseName) {
        return recentSessions(comparableHistory(plan, exerciseName), AlgorithmVersion.RECENT_SESSIONS_FOR_DECISION);
    }

    /** 构造特征快照：最近记录 + 基线 + 趋势 + 数据充分性。 */
    public FeatureSnapshot features(TrainingPlan plan, String exerciseName) {
        if (exerciseName == null || exerciseName.isBlank()) {
            throw new IllegalArgumentException("动作名称不能为空");
        }
        String targetName = exerciseName.trim();
        List<ComparableSession> history = comparableHistory(plan, targetName);
        List<ComparableSession> recent = recentSessions(history, AlgorithmVersion.RECENT_SESSIONS_FOR_DECISION);
        ExerciseMeta meta = metaOf(plan, targetName);
        Set<String> flags = new TreeSet<>();
        if (!meta.equipmentKnown()) {
            flags.add(QualityFlags.EQUIPMENT_UNKNOWN);
        }
        Set<String> e1rmFlags = new TreeSet<>();
        List<Double> topWeights = new ArrayList<>();
        List<Double> bestE1rms = new ArrayList<>();
        List<Double> dayOffsets = new ArrayList<>();
        LocalDate firstDate = history.isEmpty() ? null : history.get(0).date();
        for (ComparableSession session : history) {
            Double topWeight = session.topWorkingWeightKg();
            if (topWeight != null) {
                topWeights.add(topWeight);
            }
            Double bestE1rm = null;
            for (SetOutcome set : session.workingSets()) {
                Double value = set.e1rmKg(e1rmFlags);
                if (value != null && (bestE1rm == null || value > bestE1rm)) {
                    bestE1rm = value;
                }
            }
            if (bestE1rm != null) {
                bestE1rms.add(bestE1rm);
                dayOffsets.add((double) ChronoUnit.DAYS.between(firstDate, session.date()));
            }
        }
        flags.addAll(e1rmFlags);
        MetricWindow window = history.isEmpty() ? MetricWindow.allHistory()
                : MetricWindow.range(history.get(0).date(), history.get(history.size() - 1).date());
        Metric baselineWeight = baseline(METRIC_BASELINE_WEIGHT, topWeights, "kg", window, flags);
        Metric baselineE1rm = baseline(METRIC_BASELINE_E1RM, bestE1rms, "kg", window, flags);
        Metric trend = trend(METRIC_TREND_E1RM, dayOffsets, bestE1rms, "kg/week", window, flags);
        int sessionCount = history.size();
        DataCompleteness completeness;
        if (sessionCount < AlgorithmVersion.FEATURE_MIN_SESSIONS) {
            completeness = DataCompleteness.INSUFFICIENT;
        } else if (sessionCount < AlgorithmVersion.FEATURE_FULL_SESSIONS) {
            completeness = DataCompleteness.PARTIAL;
        } else {
            completeness = DataCompleteness.FULL;
        }
        if (sessionCount == 0) {
            flags.add(QualityFlags.NO_HISTORY);
        } else if (sessionCount < AlgorithmVersion.FEATURE_MIN_SESSIONS) {
            flags.add(QualityFlags.INSUFFICIENT_HISTORY);
        }
        return new FeatureSnapshot(targetName, meta, sessionCount, recent, baselineWeight, baselineE1rm,
                trend, completeness, flags);
    }

    /** 个人基线（默认中位数）；样本不足 FEATURE_MIN_SESSIONS 时 INSUFFICIENT。 */
    public Metric baseline(String metricId, Collection<Double> values, String unit,
                           MetricWindow window, Set<String> extraFlags) {
        Set<String> flags = new TreeSet<>();
        if (extraFlags != null) {
            flags.addAll(extraFlags);
        }
        List<Double> samples = finite(values);
        MetricWindow effective = window == null ? MetricWindow.allHistory() : window;
        if (samples.size() < AlgorithmVersion.FEATURE_MIN_SESSIONS) {
            flags.add(QualityFlags.INSUFFICIENT_HISTORY);
            return new Metric(metricId, null, unit, effective, samples.size(),
                    DataCompleteness.INSUFFICIENT, flags, AlgorithmVersion.ALG_02, List.of());
        }
        Double median = percentile(samples, AlgorithmVersion.BASELINE_PERCENTILE);
        DataCompleteness completeness = samples.size() >= AlgorithmVersion.FEATURE_FULL_SESSIONS
                ? DataCompleteness.FULL : DataCompleteness.PARTIAL;
        return new Metric(metricId, MetricService.round(median), unit, effective, samples.size(),
                completeness, flags, AlgorithmVersion.ALG_02, List.of());
    }

    /** e1RM 线性趋势（kg/周）；少于 3 个有效点返回 INSUFFICIENT，不把噪声当趋势。 */
    public Metric trend(String metricId, List<Double> dayOffsets, List<Double> values, String unit,
                        MetricWindow window, Set<String> extraFlags) {
        Set<String> flags = new TreeSet<>();
        if (extraFlags != null) {
            flags.addAll(extraFlags);
        }
        MetricWindow effective = window == null ? MetricWindow.allHistory() : window;
        List<Double> xs = finite(dayOffsets);
        List<Double> ys = finite(values);
        int n = Math.min(xs.size(), ys.size());
        if (n < AlgorithmVersion.FEATURE_MIN_SESSIONS) {
            flags.add(QualityFlags.INSUFFICIENT_HISTORY);
            return new Metric(metricId, null, unit, effective, n,
                    DataCompleteness.INSUFFICIENT, flags, AlgorithmVersion.ALG_02, List.of());
        }
        double meanX = 0;
        double meanY = 0;
        for (int i = 0; i < n; i++) {
            meanX += xs.get(i);
            meanY += ys.get(i);
        }
        meanX /= n;
        meanY /= n;
        double covariance = 0;
        double variance = 0;
        for (int i = 0; i < n; i++) {
            double dx = xs.get(i) - meanX;
            covariance += dx * (ys.get(i) - meanY);
            variance += dx * dx;
        }
        if (variance <= 0) {
            flags.add(QualityFlags.INSUFFICIENT_HISTORY);
            return new Metric(metricId, null, unit, effective, n,
                    DataCompleteness.INSUFFICIENT, flags, AlgorithmVersion.ALG_02, List.of());
        }
        double slopePerDay = covariance / variance;
        DataCompleteness completeness = n >= AlgorithmVersion.FEATURE_FULL_SESSIONS
                ? DataCompleteness.FULL : DataCompleteness.PARTIAL;
        return new Metric(metricId, MetricService.round(slopePerDay * 7.0), unit, effective, n,
                completeness, flags, AlgorithmVersion.ALG_02, List.of());
    }

    /** 中位数（0.5 分位，线性插值）。 */
    public static Double median(Collection<Double> values) {
        return percentile(values, 0.5);
    }

    /** 分位数（线性插值，p∈[0,1]）；空/全非法返回 null。 */
    public static Double percentile(Collection<Double> values, double percentile) {
        List<Double> samples = finite(values);
        if (samples.isEmpty()) {
            return null;
        }
        double clamped = Math.max(0.0, Math.min(1.0, percentile));
        samples.sort(Double::compareTo);
        double rank = clamped * (samples.size() - 1);
        int low = (int) Math.floor(rank);
        int high = (int) Math.ceil(rank);
        if (low == high) {
            return samples.get(low);
        }
        double weight = rank - low;
        return samples.get(low) + (samples.get(high) - samples.get(low)) * weight;
    }

    /** 目标动作元数据：优先端口；未收录时按现有 Exercise 类型兜底。 */
    public ExerciseMeta metaOf(TrainingPlan plan, String exerciseName) {
        Optional<ExerciseMeta> found = metaPort.find(exerciseName);
        if (found.isPresent()) {
            return found.get();
        }
        Exercise exercise = plan == null ? null : plan.getExerciseByName(exerciseName);
        return new ExerciseMeta(exercise == null ? TrackingType.CUSTOM
                : exercise.isWeighted() ? TrackingType.WEIGHT_REPS : TrackingType.BODYWEIGHT_REPS,
                "", exercise == null ? List.of() : List.of(exercise.getMuscleGroup()), List.of());
    }

    private ExerciseMeta metaOf(Exercise exercise) {
        Optional<ExerciseMeta> found = metaPort.find(exercise.getName());
        if (found.isPresent()) {
            return found.get();
        }
        return new ExerciseMeta(exercise.isWeighted() ? TrackingType.WEIGHT_REPS : TrackingType.BODYWEIGHT_REPS,
                "", List.of(exercise.getMuscleGroup()), List.of());
    }

    private static SetOutcome toOutcome(TrainingSet set) {
        return new SetOutcome(set.getWeight(), set.getReps(), set.getRir(), set.getRpe(),
                TrainingSet.STATE_COMPLETED.equals(set.getState()), set.isFailed(), false, set.isWarmup());
    }

    private static List<Double> finite(Collection<Double> values) {
        List<Double> result = new ArrayList<>();
        if (values != null) {
            for (Double value : values) {
                if (value != null && Double.isFinite(value)) {
                    result.add(value);
                }
            }
        }
        return result;
    }
}
