package intelligence;

import model.Exercise;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import service.RpeRules;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 事实聚合层（ALG-01）：训练量、e1RM、PR、增肌剂量、频率、遵从度、负荷分量。
 *
 * <p>本类只读模型、不写数据库、不做 UI；所有输出统一封装为 {@link Metric}，
 * 缺失/排除/未知口径都写入 qualityFlags 与 dataCompleteness，绝不返回 0 冒充不可计算。
 *
 * <p>可比性：负重吨位与 e1RM 只统计已完成、非热身、weightKg>0 且追踪类型为
 * {@link TrackingType#WEIGHT_REPS} 的组；自重/辅助负重不计入但会标记；
 * e1RM 只在同动作 + 同追踪类型 + 同器械（或器械未知）的历史内比较。
 */
public final class MetricService {

    /** 可比负重吨位（kg）。 */
    public static final String METRIC_VOLUME_KG = "alg01.volume.comparable_kg";
    /** 历史最好 e1RM（kg）。 */
    public static final String METRIC_E1RM_KG = "alg01.e1rm.best_kg";
    /** PR：最大重量（kg）。 */
    public static final String METRIC_PR_MAX_WEIGHT = "alg01.pr.max_weight_kg";
    /** PR：最多次数（次）。 */
    public static final String METRIC_PR_MAX_REPS = "alg01.pr.max_reps";
    /** PR：最高 e1RM（kg）。 */
    public static final String METRIC_PR_MAX_E1RM = "alg01.pr.max_e1rm_kg";
    /** PR：单次训练量（kg）。 */
    public static final String METRIC_PR_SESSION_VOLUME = "alg01.pr.session_volume_kg";
    /** 遵从度（0..1 比值）。 */
    public static final String METRIC_COMPLIANCE_RATIO = "alg01.compliance.ratio";
    /** 负荷：工作组数（组）。 */
    public static final String METRIC_LOAD_WORKING_SETS = "alg03.load.working_sets";
    /** 负荷：可比负重吨位（kg）。 */
    public static final String METRIC_LOAD_TONNAGE_KG = "alg03.load.comparable_tonnage_kg";
    /** 负荷：时长×会话 RPE（RPE*min）。 */
    public static final String METRIC_LOAD_SRPE = "alg03.load.srpe";
    /** 总训练日频率（天）。 */
    public static final String METRIC_FREQUENCY_TOTAL_DAYS = "alg01.frequency.total_days";

    private static final String PRESET_COMPARISON_BASIS = "同动作历史最大负重（kg；仅已完成、非热身、重量>0 的负重工作组；不跨动作/器械比较）";
    private static final String PR_REPS_BASIS = "同动作历史最多次数（未按重量归一；只用于个人纵向对比，不等于绝对进步）";
    private static final String PR_E1RM_BASIS = "Epley 估计：2–10 次有效工作组；单次实际成功重量按实测；高次数/缺 RIR 不估计";
    private static final String PR_VOLUME_BASIS = "同一会话内该动作负重量之和（kg；仅负重工作组；跨器械不可比）";
    /** 只表示计算方法、不降低数据完整度的标记。 */
    private static final Set<String> NEUTRAL_FLAGS = Set.of(
            QualityFlags.SINGLE_MEASURED,
            QualityFlags.EQUIVALENT_DISABLED);

    private final ExerciseMetaPort metaPort;

    public MetricService() {
        this(CatalogExerciseMetaPort.builtIn());
    }

    public MetricService(ExerciseMetaPort metaPort) {
        this.metaPort = metaPort == null ? CatalogExerciseMetaPort.builtIn() : metaPort;
    }

    public ExerciseMetaPort metaPort() {
        return metaPort;
    }

    // ------------------------------------------------------------------
    // 训练量 volume
    // ------------------------------------------------------------------

    public Metric volume(TrainingPlan plan) {
        return volume(plan, MetricWindow.allHistory());
    }

    /** 计划内全部会话的可比负重吨位（60×10 + 60×8 = 1080 kg）。 */
    public Metric volume(TrainingPlan plan, MetricWindow window) {
        return volume(plan == null ? List.of() : plan.getSessions(), window);
    }

    /** 指定会话集合的可比负重吨位；仅 COMPLETED 会话/组参与。 */
    public Metric volume(Collection<TrainingSession> sessions, MetricWindow window) {
        MetricWindow effective = window == null ? MetricWindow.allHistory() : window;
        TonnageResult result = computeTonnage(sortedCompletedSessions(sessions), effective);
        DataCompleteness completeness = completenessOf(result.flags, result.sets > 0);
        if (result.sets == 0) {
            result.flags.add(QualityFlags.NO_HISTORY);
            return alg01(METRIC_VOLUME_KG, null, "kg", effective, 0,
                    DataCompleteness.INSUFFICIENT, result.flags, List.of());
        }
        return alg01(METRIC_VOLUME_KG, round(result.kg), "kg", effective, result.sets,
                completeness, result.flags, result.sources);
    }

    /** ALG-01 指标统一版本。 */
    private static Metric alg01(String metricId, Double value, String unit, MetricWindow window,
                                int sampleCount, DataCompleteness completeness, Set<String> flags,
                                List<String> sources) {
        return new Metric(metricId, value, unit, window, sampleCount, completeness, flags,
                AlgorithmVersion.ALG_01, sources);
    }

    private record TonnageResult(double kg, int sets, Set<String> flags, List<String> sources) {
    }

    private TonnageResult computeTonnage(List<TrainingSession> sessions, MetricWindow window) {
        double kg = 0;
        int sets = 0;
        Set<String> flags = new TreeSet<>();
        Set<String> exerciseNames = new TreeSet<>();
        Set<String> equipment = new TreeSet<>();
        List<String> sources = new ArrayList<>();
        for (TrainingSession session : sessions) {
            if (!window.contains(session.getDate())) {
                continue;
            }
            int contributedBefore = sets;
            for (TrainingRecord record : session.getRecords()) {
                Exercise exercise = record.getExercise();
                if (exercise == null) {
                    continue;
                }
                ExerciseMeta meta = metaOf(exercise);
                TrackingType tracking = meta.trackingType();
                for (TrainingSet set : record.getSets()) {
                    if (!isCompletedSet(set)) {
                        flags.add(QualityFlags.INCOMPLETE_SET_EXCLUDED);
                        continue;
                    }
                    if (set.isWarmup()) {
                        flags.add(QualityFlags.WARMUP_EXCLUDED);
                        continue;
                    }
                    if (tracking != TrackingType.WEIGHT_REPS) {
                        flags.add(tracking == TrackingType.BODYWEIGHT_REPS
                                ? QualityFlags.BODYWEIGHT_EXCLUDED : QualityFlags.ASSISTED_EXCLUDED);
                        continue;
                    }
                    if (!(set.getWeight() > 0)) {
                        flags.add(QualityFlags.UNKNOWN_WEIGHT);
                        continue;
                    }
                    kg += set.getWeight() * set.getReps();
                    sets++;
                    exerciseNames.add(exercise.getName());
                    if (meta.equipmentKnown()) {
                        equipment.add(meta.equipment());
                    } else {
                        flags.add(QualityFlags.EQUIPMENT_UNKNOWN);
                    }
                }
            }
            if (sets > contributedBefore) {
                sources.add(sessionSourceId(session));
            }
        }
        if (exerciseNames.size() > 1) {
            flags.add(QualityFlags.MIXED_EXERCISES);
        }
        if (equipment.size() > 1) {
            flags.add(QualityFlags.MIXED_EQUIPMENT);
        }
        return new TonnageResult(kg, sets, flags, List.copyOf(sources));
    }

    // ------------------------------------------------------------------
    // e1RM
    // ------------------------------------------------------------------

    public Metric e1rm(TrainingPlan plan, String exerciseName) {
        return e1rm(plan, exerciseName, MetricWindow.unbounded());
    }

    /** 历史最好 e1RM（同动作/同追踪类型/同器械可比历史）；60kg×10 → 80kg。 */
    public Metric e1rm(TrainingPlan plan, String exerciseName, MetricWindow window) {
        MetricWindow effective = window == null ? MetricWindow.unbounded() : window;
        Set<String> flags = new TreeSet<>();
        if (plan == null || exerciseName == null || exerciseName.isBlank()) {
            flags.add(QualityFlags.NO_HISTORY);
            return alg01(METRIC_E1RM_KG, null, "kg", effective, 0, DataCompleteness.INSUFFICIENT, flags, List.of());
        }
        String targetName = exerciseName.trim();
        Exercise targetExercise = plan.getExerciseByName(targetName);
        ExerciseMeta targetMeta = targetExercise == null ? null : metaOf(targetExercise);
        Double best = null;
        int eligible = 0;
        String bestSource = null;
        boolean mismatch = false;
        boolean nonWeighted = false;
        for (TrainingSession session : sortedCompletedSessions(plan.getSessions())) {
            if (!effective.contains(session.getDate())) {
                continue;
            }
            for (TrainingRecord record : session.getRecords()) {
                Exercise exercise = record.getExercise();
                if (exercise == null || !targetName.equals(exercise.getName())) {
                    continue;
                }
                ExerciseMeta recordMeta = metaOf(exercise);
                if (targetMeta == null) {
                    targetMeta = recordMeta;
                }
                if (!targetMeta.comparableWith(recordMeta)) {
                    mismatch = true;
                    continue;
                }
                if (!recordMeta.trackingType().supportsLoadKg()) {
                    nonWeighted = true;
                    continue;
                }
                if (!recordMeta.equipmentKnown()) {
                    flags.add(QualityFlags.EQUIPMENT_UNKNOWN);
                }
                for (TrainingSet set : record.getSets()) {
                    Double value = E1rmCalculator.estimate(set.getWeight(), set.getReps(),
                            isCompletedSet(set), set.isWarmup(), set.getRir(), set.getRpe(),
                            set.isFailed(), flags);
                    if (value == null) {
                        continue;
                    }
                    eligible++;
                    if (best == null || value > best) {
                        best = value;
                        bestSource = sessionSourceId(session);
                    }
                }
            }
        }
        if (mismatch) {
            flags.add(QualityFlags.EQUIPMENT_OR_TRACKING_MISMATCH);
        }
        if (nonWeighted) {
            flags.add(QualityFlags.NOT_WEIGHTED_TRACKING);
        }
        if (best == null) {
            flags.add(QualityFlags.NO_HISTORY);
            return alg01(METRIC_E1RM_KG, null, "kg", effective, 0, DataCompleteness.INSUFFICIENT, flags, List.of());
        }
        List<String> sources = bestSource == null ? List.of() : List.of(bestSource);
        return alg01(METRIC_E1RM_KG, round(best), "kg", effective, eligible,
                completenessOf(flags, true), flags, sources);
    }

    /** 直接对一组训练组估计最好 e1RM（不涉及历史/器械过滤；60kg×10 → 80kg）。 */
    public Metric e1rm(String exerciseName, List<TrainingSet> sets) {
        Set<String> flags = new TreeSet<>();
        MetricWindow window = MetricWindow.unbounded();
        if (sets == null || sets.isEmpty()) {
            flags.add(QualityFlags.NO_HISTORY);
            return alg01(METRIC_E1RM_KG, null, "kg", window, 0, DataCompleteness.INSUFFICIENT, flags, List.of());
        }
        Double best = null;
        int eligible = 0;
        for (TrainingSet set : sets) {
            if (set == null) {
                continue;
            }
            Double value = E1rmCalculator.estimate(set.getWeight(), set.getReps(),
                    isCompletedSet(set), set.isWarmup(), set.getRir(), set.getRpe(),
                    set.isFailed(), flags);
            if (value == null) {
                continue;
            }
            eligible++;
            if (best == null || value > best) {
                best = value;
            }
        }
        if (best == null) {
            flags.add(QualityFlags.NO_HISTORY);
            return alg01(METRIC_E1RM_KG, null, "kg", window, 0, DataCompleteness.INSUFFICIENT, flags, List.of());
        }
        return alg01(METRIC_E1RM_KG, round(best), "kg", window, eligible,
                completenessOf(flags, true), flags, List.of());
    }

    // ------------------------------------------------------------------
    // 个人纪录 prs
    // ------------------------------------------------------------------

    public List<PersonalRecord> prs(TrainingPlan plan) {
        return prs(plan, MetricWindow.allHistory());
    }

    /** 按动作输出四类 PR：最大重量 / 最多次数 / 最高 e1RM / 单次训练量。 */
    public List<PersonalRecord> prs(TrainingPlan plan, MetricWindow window) {
        MetricWindow effective = window == null ? MetricWindow.allHistory() : window;
        if (plan == null) {
            return List.of();
        }
        Map<String, ExerciseStats> stats = new TreeMap<>();
        for (TrainingSession session : sortedCompletedSessions(plan.getSessions())) {
            if (!effective.contains(session.getDate())) {
                continue;
            }
            String sourceId = sessionSourceId(session);
            Map<String, Double> sessionVolume = new LinkedHashMap<>();
            for (TrainingRecord record : session.getRecords()) {
                Exercise exercise = record.getExercise();
                if (exercise == null) {
                    continue;
                }
                ExerciseStats exerciseStats = stats.computeIfAbsent(exercise.getName(),
                        name -> new ExerciseStats(name, metaOf(exercise)));
                double volume = exerciseStats.observe(session.getDate(), sourceId, record);
                sessionVolume.merge(exercise.getName(), volume, Double::sum);
            }
            for (Map.Entry<String, Double> entry : sessionVolume.entrySet()) {
                stats.get(entry.getKey()).observeSessionVolume(session.getDate(), sourceId, entry.getValue());
            }
        }
        List<PersonalRecord> records = new ArrayList<>();
        for (ExerciseStats exerciseStats : stats.values()) {
            records.addAll(exerciseStats.toRecords(effective));
        }
        return List.copyOf(records);
    }

    private static final class ExerciseStats {
        private final String exerciseName;
        private final ExerciseMeta meta;
        private Double maxWeight;
        private LocalDate maxWeightDate;
        private String maxWeightSource;
        private Integer maxReps;
        private LocalDate maxRepsDate;
        private String maxRepsSource;
        private Double bestE1rm;
        private int e1rmSampleCount;
        private LocalDate bestE1rmDate;
        private String bestE1rmSource;
        private final Set<String> e1rmFlags = new TreeSet<>();
        private Double maxSessionVolume;
        private LocalDate maxVolumeDate;
        private String maxVolumeSource;

        private ExerciseStats(String exerciseName, ExerciseMeta meta) {
            this.exerciseName = exerciseName;
            this.meta = meta;
        }

        /** 记录组级表现；返回本记录中计入负重吨位的组量。 */
        private double observe(LocalDate date, String sourceId, TrainingRecord record) {
            double volume = 0;
            for (TrainingSet set : record.getSets()) {
                if (!isCompletedSet(set) || set.isWarmup() || set.getReps() <= 0) {
                    continue;
                }
                if (set.getWeight() > 0) {
                    if (maxWeight == null || set.getWeight() > maxWeight) {
                        maxWeight = set.getWeight();
                        maxWeightDate = date;
                        maxWeightSource = sourceId;
                    }
                    volume += set.getWeight() * set.getReps();
                }
                if (maxReps == null || set.getReps() > maxReps) {
                    maxReps = set.getReps();
                    maxRepsDate = date;
                    maxRepsSource = sourceId;
                }
                Double e1rm = E1rmCalculator.estimate(set.getWeight(), set.getReps(), true, false,
                        set.getRir(), set.getRpe(), set.isFailed(), e1rmFlags);
                if (e1rm != null) {
                    e1rmSampleCount++;
                    if (bestE1rm == null || e1rm > bestE1rm) {
                        bestE1rm = e1rm;
                        bestE1rmDate = date;
                        bestE1rmSource = sourceId;
                    }
                }
            }
            return volume;
        }

        private void observeSessionVolume(LocalDate date, String sourceId, double volume) {
            if (volume <= 0) {
                return;
            }
            if (maxSessionVolume == null || volume > maxSessionVolume) {
                maxSessionVolume = volume;
                maxVolumeDate = date;
                maxVolumeSource = sourceId;
            }
        }

        private List<PersonalRecord> toRecords(MetricWindow effective) {
            List<PersonalRecord> result = new ArrayList<>(4);
            result.add(record(PersonalRecordCategory.MAX_WEIGHT, METRIC_PR_MAX_WEIGHT, "kg",
                    maxWeight, 1, maxWeightDate, maxWeightSource, Set.of(), PRESET_COMPARISON_BASIS, effective));
            result.add(record(PersonalRecordCategory.MAX_REPS, METRIC_PR_MAX_REPS, "reps",
                    maxReps == null ? null : maxReps.doubleValue(), maxReps == null ? 0 : 1,
                    maxRepsDate, maxRepsSource, Set.of(), PR_REPS_BASIS, effective));
            result.add(record(PersonalRecordCategory.MAX_E1RM, METRIC_PR_MAX_E1RM, "kg",
                    bestE1rm, e1rmSampleCount, bestE1rmDate, bestE1rmSource, e1rmFlags, PR_E1RM_BASIS, effective));
            result.add(record(PersonalRecordCategory.SESSION_VOLUME, METRIC_PR_SESSION_VOLUME, "kg",
                    maxSessionVolume, maxSessionVolume == null ? 0 : 1, maxVolumeDate, maxVolumeSource,
                    Set.of(), PR_VOLUME_BASIS, effective));
            return result;
        }

        private PersonalRecord record(PersonalRecordCategory category, String metricId, String unit,
                                      Double value, int sampleCount, LocalDate date, String sourceId,
                                      Set<String> extraFlags, String basis, MetricWindow effective) {
            Set<String> flags = new TreeSet<>(extraFlags);
            flags.addAll(e1rmFlagsFor(category));
            if (value == null) {
                if (!meta.trackingType().supportsLoadKg()) {
                    flags.add(QualityFlags.BODYWEIGHT_EXCLUDED);
                }
                Metric metric = new Metric(metricId, null, unit, effective, 0,
                        DataCompleteness.INSUFFICIENT, flags, AlgorithmVersion.ALG_01, List.of());
                return new PersonalRecord(exerciseName, meta, category, metric, basis);
            }
            MetricWindow window = date == null ? effective : MetricWindow.session(date);
            List<String> sources = sourceId == null ? List.of() : List.of(sourceId);
            Metric metric = new Metric(metricId, round(value), unit, window, sampleCount,
                    completenessOf(flags, true), flags, AlgorithmVersion.ALG_01, sources);
            return new PersonalRecord(exerciseName, meta, category, metric, basis);
        }

        private Set<String> e1rmFlagsFor(PersonalRecordCategory category) {
            return category == PersonalRecordCategory.MAX_E1RM ? e1rmFlags : Set.of();
        }
    }

    // ------------------------------------------------------------------
    // 增肌训练剂量 setDosage
    // ------------------------------------------------------------------

    public SetDosageReport setDosage(TrainingPlan plan) {
        return setDosage(plan, MetricWindow.allHistory());
    }

    public SetDosageReport setDosage(TrainingPlan plan, MetricWindow window) {
        return setDosage(plan, window, AlgorithmVersion.DEFAULT_ALPHA);
    }

    /** 按肌群统计直接组/间接组；等效组 = direct + alpha × secondary。 */
    public SetDosageReport setDosage(TrainingPlan plan, MetricWindow window, double alpha) {
        return setDosage(plan, window, alpha, true);
    }

    /** equivalentEnabled=false 时禁用等效组（equivalentSets=direct），并输出 EQUIVALENT_DISABLED。 */
    public SetDosageReport setDosage(TrainingPlan plan, MetricWindow window, double alpha,
                                     boolean equivalentEnabled) {
        MetricWindow effective = window == null ? MetricWindow.allHistory() : window;
        Set<String> flags = new TreeSet<>();
        Map<MuscleGroup, int[]> direct = new EnumMap<>(MuscleGroup.class);
        Map<MuscleGroup, int[]> indirect = new EnumMap<>(MuscleGroup.class);
        int working = 0;
        int warmup = 0;
        int incomplete = 0;
        int missingRir = 0;
        int unclassified = 0;
        if (plan == null) {
            flags.add(QualityFlags.NO_HISTORY);
            return new SetDosageReport(effective, alpha, equivalentEnabled, List.of(), 0, 0, 0, 0, 0,
                    DataCompleteness.INSUFFICIENT, flags);
        }
        for (TrainingSession session : sortedCompletedSessions(plan.getSessions())) {
            if (!effective.contains(session.getDate())) {
                continue;
            }
            for (TrainingRecord record : session.getRecords()) {
                Exercise exercise = record.getExercise();
                if (exercise == null) {
                    continue;
                }
                boolean catalogKnown = metaPort.find(exercise.getName()).isPresent();
                ExerciseMeta meta = metaOf(exercise);
                for (TrainingSet set : record.getSets()) {
                    if (!isCompletedSet(set)) {
                        incomplete++;
                        flags.add(QualityFlags.INCOMPLETE_SET_EXCLUDED);
                        continue;
                    }
                    if (set.isWarmup()) {
                        warmup++;
                        flags.add(QualityFlags.WARMUP_EXCLUDED);
                        continue;
                    }
                    if (set.getReps() <= 0) {
                        continue;
                    }
                    working++;
                    if (set.getRir() == null && set.getRpe() == null) {
                        missingRir++;
                        flags.add(QualityFlags.RIR_MISSING);
                    }
                    if (!catalogKnown) {
                        flags.add(QualityFlags.MUSCLE_UNKNOWN);
                    }
                    if (!mapDosage(meta, direct, indirect)) {
                        unclassified++;
                        flags.add(QualityFlags.MUSCLE_UNKNOWN);
                    }
                }
            }
        }
        if (!equivalentEnabled) {
            flags.add(QualityFlags.EQUIVALENT_DISABLED);
        }
        List<SetDosageReport.MuscleDosage> muscles = new ArrayList<>();
        for (MuscleGroup muscle : MuscleGroup.values()) {
            int directSets = direct.getOrDefault(muscle, new int[1])[0];
            int indirectSets = indirect.getOrDefault(muscle, new int[1])[0];
            if (directSets == 0 && indirectSets == 0) {
                continue;
            }
            double equivalent = equivalentEnabled ? directSets + alpha * indirectSets : directSets;
            muscles.add(new SetDosageReport.MuscleDosage(muscle, directSets, indirectSets, round(equivalent)));
        }
        if (working == 0) {
            flags.add(QualityFlags.NO_HISTORY);
        }
        return new SetDosageReport(effective, alpha, equivalentEnabled, muscles, working, warmup,
                incomplete, missingRir, unclassified, completenessOf(flags, working > 0), flags);
    }

    /** 把一个已完成工作组映射到主/次肌群；返回是否映射到至少一个肌群。 */
    private static boolean mapDosage(ExerciseMeta meta, Map<MuscleGroup, int[]> direct,
                                     Map<MuscleGroup, int[]> indirect) {
        boolean mapped = false;
        for (MuscleGroup muscle : meta.primaryMuscles()) {
            direct.computeIfAbsent(muscle, key -> new int[1])[0]++;
            mapped = true;
        }
        for (MuscleGroup muscle : meta.secondaryMuscles()) {
            if (!meta.primaryMuscles().contains(muscle)) {
                indirect.computeIfAbsent(muscle, key -> new int[1])[0]++;
                mapped = true;
            }
        }
        return mapped;
    }

    // ------------------------------------------------------------------
    // 频率 frequency
    // ------------------------------------------------------------------

    public FrequencyReport frequency(TrainingPlan plan) {
        return frequency(plan, FrequencyBasis.NATURAL_WEEK, LocalDate.now());
    }

    public FrequencyReport frequency(TrainingPlan plan, FrequencyBasis basis, LocalDate referenceDate) {
        FrequencyBasis effective = basis == null ? FrequencyBasis.NATURAL_WEEK : basis;
        return frequency(plan, effective.windowAt(referenceDate));
    }

    /** 肌群有有效工作组的不同本地日期数；同一天两次训练计 1。 */
    public FrequencyReport frequency(TrainingPlan plan, MetricWindow window) {
        MetricWindow effective = window == null ? MetricWindow.allHistory() : window;
        FrequencyBasis basis = basisOf(effective);
        Set<String> flags = new TreeSet<>();
        Map<MuscleGroup, Set<LocalDate>> datesByMuscle = new EnumMap<>(MuscleGroup.class);
        Set<LocalDate> trainingDates = new TreeSet<>();
        int contributingSessions = 0;
        int excludedSessions = 0;
        if (plan != null) {
            for (TrainingSession session : plan.getSessions()) {
                if (session == null || session.isEmpty()) {
                    continue;
                }
                if (!TrainingSession.STATUS_COMPLETED.equals(session.getStatus())) {
                    excludedSessions++;
                    continue;
                }
                if (!effective.contains(session.getDate())) {
                    continue;
                }
                boolean contributed = false;
                for (TrainingRecord record : session.getRecords()) {
                    Exercise exercise = record.getExercise();
                    if (exercise == null) {
                        continue;
                    }
                    boolean catalogKnown = metaPort.find(exercise.getName()).isPresent();
                    ExerciseMeta meta = metaOf(exercise);
                    for (TrainingSet set : record.getSets()) {
                        if (!isCompletedSet(set)) {
                            flags.add(QualityFlags.INCOMPLETE_SET_EXCLUDED);
                            continue;
                        }
                        if (set.isWarmup()) {
                            flags.add(QualityFlags.WARMUP_EXCLUDED);
                            continue;
                        }
                        if (set.getReps() <= 0) {
                            continue;
                        }
                        trainingDates.add(session.getDate());
                        contributed = true;
                        if (!catalogKnown) {
                            flags.add(QualityFlags.MUSCLE_UNKNOWN);
                        }
                        Set<MuscleGroup> muscles = new LinkedHashSet<>(meta.primaryMuscles());
                        muscles.addAll(meta.secondaryMuscles());
                        if (muscles.isEmpty()) {
                            flags.add(QualityFlags.MUSCLE_UNKNOWN);
                            continue;
                        }
                        for (MuscleGroup muscle : muscles) {
                            datesByMuscle.computeIfAbsent(muscle, key -> new TreeSet<>()).add(session.getDate());
                        }
                    }
                }
                if (contributed) {
                    contributingSessions++;
                }
            }
        }
        if (excludedSessions > 0) {
            flags.add(QualityFlags.SESSION_NOT_COMPLETED);
        }
        if (trainingDates.isEmpty()) {
            flags.add(QualityFlags.NO_HISTORY);
        }
        Map<MuscleGroup, Metric> metrics = new LinkedHashMap<>();
        for (MuscleGroup muscle : MuscleGroup.values()) {
            Set<LocalDate> dates = datesByMuscle.get(muscle);
            if (dates == null || dates.isEmpty()) {
                continue;
            }
            List<String> sources = new ArrayList<>();
            for (LocalDate date : dates) {
                sources.add("date:" + date);
            }
            String metricId = "alg01.frequency.days." + muscle.name().toLowerCase(java.util.Locale.ROOT);
            metrics.put(muscle, new Metric(metricId, (double) dates.size(), "days", effective,
                    dates.size(), completenessOf(flags, true), flags, AlgorithmVersion.ALG_01, sources));
        }
        List<String> trainingSources = new ArrayList<>();
        for (LocalDate date : trainingDates) {
            trainingSources.add("date:" + date);
        }
        Metric trainingDays = trainingDates.isEmpty()
                ? Metric.insufficient(METRIC_FREQUENCY_TOTAL_DAYS, "days", effective, flags)
                : new Metric(METRIC_FREQUENCY_TOTAL_DAYS, (double) trainingDates.size(), "days", effective,
                contributingSessions, completenessOf(flags, true), flags, AlgorithmVersion.ALG_01, trainingSources);
        return new FrequencyReport(effective, basis, trainingDays, metrics);
    }

    private static FrequencyBasis basisOf(MetricWindow window) {
        if (window == null) {
            return FrequencyBasis.NATURAL_WEEK;
        }
        if (MetricWindow.NATURAL_WEEK.equals(window.kind())) {
            return FrequencyBasis.NATURAL_WEEK;
        }
        if (MetricWindow.ROLLING_7D.equals(window.kind()) || window.kind().startsWith("ROLLING_")) {
            return FrequencyBasis.ROLLING_7D;
        }
        return null;
    }

    // ------------------------------------------------------------------
    // 遵从度 compliance
    // ------------------------------------------------------------------

    /** 完成计划组 / 截止目前应完成组；无计划返回 N/A（INSUFFICIENT），不悄悄改分母。 */
    public ComplianceReport compliance(TrainingPlan plan, PlannedSchedule schedule, LocalDate until) {
        LocalDate cutoff = until == null ? LocalDate.now() : until;
        Set<String> flags = new TreeSet<>();
        List<String> notes = new ArrayList<>();
        if (schedule == null || schedule.isEmpty()) {
            flags.add(QualityFlags.NO_PLAN);
            notes.add("无计划：遵从度 N/A，不按 0% 处理。");
            Metric metric = Metric.insufficient(METRIC_COMPLIANCE_RATIO, "ratio", MetricWindow.allHistory(), flags);
            return new ComplianceReport(metric, 0, 0, 0, 0, 0, DataCompleteness.INSUFFICIENT, flags, notes);
        }
        Map<String, Integer> completedSets = new HashMap<>();
        Map<LocalDate, Integer> completedByDate = new HashMap<>();
        int totalCompletedInRange = 0;
        LocalDate earliest = schedule.earliestDate();
        if (plan != null) {
            for (TrainingSession session : plan.getSessions()) {
                if (session == null || session.isEmpty()) {
                    continue;
                }
                if (!TrainingSession.STATUS_COMPLETED.equals(session.getStatus())) {
                    if (!session.getDate().isAfter(cutoff)) {
                        flags.add(QualityFlags.SESSION_NOT_COMPLETED);
                    }
                    continue;
                }
                if (session.getDate().isAfter(cutoff)) {
                    continue;
                }
                for (TrainingRecord record : session.getRecords()) {
                    Exercise exercise = record.getExercise();
                    if (exercise == null) {
                        continue;
                    }
                    int completed = 0;
                    for (TrainingSet set : record.getSets()) {
                        if (isCompletedSet(set) && !set.isWarmup() && set.getReps() > 0) {
                            completed++;
                        }
                    }
                    if (completed > 0) {
                        completedSets.merge(complianceKey(session.getDate(), exercise.getName()), completed, Integer::sum);
                        completedByDate.merge(session.getDate(), completed, Integer::sum);
                        if (earliest == null || !session.getDate().isBefore(earliest)) {
                            totalCompletedInRange += completed;
                        }
                    }
                }
            }
        }
        int duePlannedSets = 0;
        int completedPlannedSets = 0;
        int dueSessions = 0;
        int completedSessions = 0;
        List<PlannedSchedule.ScheduledWorkout> dueWorkouts = new ArrayList<>(schedule.workouts());
        dueWorkouts.sort(Comparator.comparing(PlannedSchedule.ScheduledWorkout::date));
        for (PlannedSchedule.ScheduledWorkout workout : dueWorkouts) {
            if (workout.date().isAfter(cutoff)) {
                continue;
            }
            dueSessions++;
            int sessionCompleted = 0;
            for (PlannedSchedule.PlannedExercise planned : workout.exercises()) {
                duePlannedSets += planned.plannedSets();
                int completed = completedSets.getOrDefault(complianceKey(workout.date(), planned.exerciseName()), 0);
                int matched = Math.min(completed, planned.plannedSets());
                completedPlannedSets += matched;
                sessionCompleted += matched;
                if (matched == 0 && completedByDate.getOrDefault(workout.date(), 0) > 0) {
                    flags.add(QualityFlags.UNMATCHED_PLANNED_EXERCISE);
                }
            }
            if (sessionCompleted > 0) {
                completedSessions++;
            }
        }
        int extraSets = Math.max(0, totalCompletedInRange - completedPlannedSets);
        MetricWindow window = new MetricWindow(MetricWindow.RANGE, earliest, cutoff);
        if (duePlannedSets == 0) {
            flags.add(QualityFlags.NO_DUE_PLANNED_SETS);
            notes.add("截止 " + cutoff + " 没有应完成的计划组：遵从度 N/A。");
            Metric metric = Metric.insufficient(METRIC_COMPLIANCE_RATIO, "ratio", window, flags);
            return new ComplianceReport(metric, 0, completedPlannedSets, extraSets, dueSessions,
                    completedSessions, DataCompleteness.INSUFFICIENT, flags, notes);
        }
        double ratio = (double) completedPlannedSets / duePlannedSets;
        notes.add("分母 = 截止 " + cutoff + " 应完成的计划组 " + duePlannedSets
                + "；额外完成 " + extraSets + " 组单独统计，不改变分母。");
        if (flags.contains(QualityFlags.UNMATCHED_PLANNED_EXERCISE)) {
            notes.add("计划动作名与实际记录未匹配（可能改名或器械不同）：计划组仍计入分母，请核对动作名称。");
        }
        List<String> sources = new ArrayList<>();
        if (plan != null) {
            for (TrainingSession session : sortedCompletedSessions(plan.getSessions())) {
                if (!session.getDate().isAfter(cutoff)
                        && (earliest == null || !session.getDate().isBefore(earliest))) {
                    sources.add(sessionSourceId(session));
                }
            }
        }
        Metric metric = new Metric(METRIC_COMPLIANCE_RATIO, round(ratio), "ratio", window,
                duePlannedSets, completenessOf(flags, true), flags, AlgorithmVersion.ALG_01, sources);
        return new ComplianceReport(metric, duePlannedSets, completedPlannedSets, extraSets,
                dueSessions, completedSessions, completenessOf(flags, true), flags, notes);
    }

    private static String complianceKey(LocalDate date, String exerciseName) {
        return date + "|" + exerciseName;
    }

    // ------------------------------------------------------------------
    // 负荷分量 loadComponents
    // ------------------------------------------------------------------

    public LoadComponents loadComponents(TrainingPlan plan) {
        return loadComponents(plan, plan == null ? List.of() : plan.getSessions());
    }

    /** 分开输出工作组数、可比负重吨位、训练时长×会话 RPE；sRPE 只在真实时长+RPE 时计算。 */
    public LoadComponents loadComponents(TrainingPlan plan, Collection<TrainingSession> sessions) {
        List<TrainingSession> ordered = sortedCompletedSessions(sessions);
        MetricWindow window = windowOf(ordered);
        Set<String> flags = new TreeSet<>();
        int workingSets = 0;
        List<String> workingSources = new ArrayList<>();
        for (TrainingSession session : ordered) {
            int contributed = 0;
            for (TrainingRecord record : session.getRecords()) {
                for (TrainingSet set : record.getSets()) {
                    if (!isCompletedSet(set)) {
                        flags.add(QualityFlags.INCOMPLETE_SET_EXCLUDED);
                        continue;
                    }
                    if (set.isWarmup()) {
                        flags.add(QualityFlags.WARMUP_EXCLUDED);
                        continue;
                    }
                    if (set.getReps() > 0) {
                        workingSets++;
                        contributed++;
                    }
                }
            }
            if (contributed > 0) {
                workingSources.add(sessionSourceId(session));
            }
        }
        Metric workingSetsMetric = workingSets == 0
                ? Metric.insufficient(METRIC_LOAD_WORKING_SETS, "sets", window, flags)
                : new Metric(METRIC_LOAD_WORKING_SETS, (double) workingSets, "sets", window, workingSets,
                completenessOf(flags, true), flags, AlgorithmVersion.ALG_03, workingSources);
        TonnageResult tonnage = computeTonnage(ordered, window);
        Set<String> tonnageFlags = new TreeSet<>(tonnage.flags());
        Metric tonnageMetric = tonnage.sets() == 0
                ? Metric.insufficient(METRIC_LOAD_TONNAGE_KG, "kg", window, tonnageFlags)
                : new Metric(METRIC_LOAD_TONNAGE_KG, round(tonnage.kg()), "kg", window, tonnage.sets(),
                completenessOf(tonnageFlags, true), tonnageFlags, AlgorithmVersion.ALG_03, tonnage.sources());
        double srpe = 0;
        int srpeSessions = 0;
        List<String> srpeSources = new ArrayList<>();
        Set<String> srpeFlags = new TreeSet<>();
        for (TrainingSession session : ordered) {
            Double durationMinutes = SessionTime.durationMinutes(session);
            if (durationMinutes == null) {
                srpeFlags.add(QualityFlags.DURATION_UNKNOWN);
                continue;
            }
            Double rpe = sessionRpe(session);
            if (rpe == null) {
                srpeFlags.add(QualityFlags.SESSION_RPE_MISSING);
                continue;
            }
            srpeFlags.add(QualityFlags.RPE_FROM_RECORD_AVERAGE);
            srpe += durationMinutes * rpe;
            srpeSessions++;
            srpeSources.add(sessionSourceId(session));
        }
        Metric srpeMetric = srpeSessions == 0
                ? Metric.insufficient(METRIC_LOAD_SRPE, "RPE*min", window, srpeFlags)
                : new Metric(METRIC_LOAD_SRPE, round(srpe), "RPE*min", window, srpeSessions,
                completenessOf(srpeFlags, true), srpeFlags, AlgorithmVersion.ALG_03, srpeSources);
        flags.addAll(srpeFlags);
        flags.addAll(tonnageFlags);
        boolean anyValue = workingSetsMetric.value() != null || tonnageMetric.value() != null
                || srpeMetric.value() != null;
        DataCompleteness overall;
        if (!anyValue) {
            overall = DataCompleteness.INSUFFICIENT;
        } else if (workingSetsMetric.value() != null && tonnageMetric.value() != null
                && srpeMetric.value() != null && flags.isEmpty()) {
            overall = DataCompleteness.FULL;
        } else {
            overall = DataCompleteness.PARTIAL;
        }
        return new LoadComponents(workingSetsMetric, tonnageMetric, srpeMetric, window, overall, flags);
    }

    /** 会话 RPE：当前模型无会话级字段，取记录级有效 RPE 均值（显式标记 RPE_FROM_RECORD_AVERAGE）。 */
    static Double sessionRpe(TrainingSession session) {
        if (session == null) {
            return null;
        }
        double sum = 0;
        int count = 0;
        for (TrainingRecord record : session.getRecords()) {
            if (record != null && RpeRules.isRecorded(record.getRpe())) {
                sum += record.getRpe();
                count++;
            }
        }
        return count == 0 ? null : sum / count;
    }

    // ------------------------------------------------------------------
    // 公共小工具
    // ------------------------------------------------------------------

    /** 动作元数据：优先端口（EX-01），否则按现有 Exercise 类型兜底并标未知器械。 */
    public ExerciseMeta metaOf(Exercise exercise) {
        if (exercise == null) {
            return new ExerciseMeta(TrackingType.CUSTOM, "", List.of(), List.of());
        }
        Optional<ExerciseMeta> found = metaPort.find(exercise.getName());
        if (found.isPresent()) {
            return found.get();
        }
        TrackingType tracking = exercise.isWeighted()
                ? TrackingType.WEIGHT_REPS : TrackingType.BODYWEIGHT_REPS;
        return new ExerciseMeta(tracking, "", List.of(exercise.getMuscleGroup()), List.of());
    }

    static boolean isCompletedSet(TrainingSet set) {
        return set != null && TrainingSet.STATE_COMPLETED.equals(set.getState());
    }

    static List<TrainingSession> sortedCompletedSessions(Collection<TrainingSession> sessions) {
        List<TrainingSession> result = new ArrayList<>();
        if (sessions != null) {
            for (TrainingSession session : sessions) {
                if (session == null || session.isEmpty()
                        || !TrainingSession.STATUS_COMPLETED.equals(session.getStatus())) {
                    continue;
                }
                result.add(session);
            }
        }
        result.sort(Comparator.comparing(TrainingSession::getDate)
                .thenComparing(session -> session.getClientId() == null ? "" : session.getClientId()));
        return result;
    }

    static String sessionSourceId(TrainingSession session) {
        String clientId = session.getClientId();
        return "session:" + (clientId == null || clientId.isBlank() ? session.getDate() : clientId);
    }

    static MetricWindow windowOf(List<TrainingSession> sessions) {
        if (sessions == null || sessions.isEmpty()) {
            return MetricWindow.allHistory();
        }
        LocalDate start = sessions.get(0).getDate();
        LocalDate end = sessions.get(sessions.size() - 1).getDate();
        return MetricWindow.range(start, end);
    }

    static DataCompleteness completenessOf(Set<String> flags, boolean hasValue) {
        if (!hasValue) {
            return DataCompleteness.INSUFFICIENT;
        }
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

    static double round(double value) {
        return BigDecimal.valueOf(value).setScale(AlgorithmVersion.ROUNDING_SCALE, RoundingMode.HALF_UP)
                .doubleValue();
    }
}
