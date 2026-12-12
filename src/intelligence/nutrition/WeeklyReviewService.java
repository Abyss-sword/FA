package intelligence.nutrition;

import intelligence.DataCompleteness;
import intelligence.E1rmCalculator;
import model.BodyMeasurement;
import model.DietEntry;
import model.Exercise;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * ALG-05 结构化周报（纯计算，不写数据库、不做 UI、不调用 LLM）。
 *
 * <p>纪律：</p>
 * <ul>
 *   <li>窗口默认自然周或明确滚动 7 日，并记录时区；所有统计只取窗口内已完成数据；</li>
 *   <li>PR 只与“窗口之前的真实历史”比较，没有历史基线不算 PR；</li>
 *   <li>饮食只在完整记录日计算平均热量，缺失不插零；</li>
 *   <li>数据不足显式标记，不给出看似精确的数字；</li>
 *   <li>历史建议的处理状态只汇总、不归因：未采纳不等于失败。</li>
 * </ul>
 */
public final class WeeklyReviewService {

    /** 未知肌群键。 */
    public static final String UNKNOWN_MUSCLE = "UNKNOWN";

    /** 计算一周结构化周报。 */
    public WeeklyReview review(WeeklyReviewRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("周报请求不能为空");
        }
        ReviewWindow window = ReviewWindow.resolve(request.basis(), request.referenceDate(), request.zoneId());
        LocalDateTime generatedAt = request.generatedAt() == null ? LocalDateTime.now() : request.generatedAt();
        LinkedHashSet<String> warnings = new LinkedHashSet<>();
        warnings.add(NutritionFlags.WINDOW_ONLY_DATA);
        LinkedHashSet<String> evidenceRefs = new LinkedHashSet<>();

        List<TrainingSession> completedSessions = completedSessions(request.sessions());
        List<TrainingSession> windowSessions = new ArrayList<>();
        for (TrainingSession session : completedSessions) {
            if (window.contains(session.getDate())) {
                windowSessions.add(session);
            }
        }
        windowSessions.sort(Comparator.comparing(TrainingSession::getDate));

        int workingSets = 0;
        double volumeKg = 0.0;
        TreeMap<String, Integer> setsByMuscle = new TreeMap<>();
        for (TrainingSession session : windowSessions) {
            evidenceRefs.add(sessionRef(session));
            for (TrainingRecord record : session.getRecords()) {
                if (record == null) {
                    continue;
                }
                String muscle = muscleOf(record);
                for (TrainingSet set : record.getSets()) {
                    if (!isCompletedWorkingSet(set)) {
                        continue;
                    }
                    workingSets++;
                    volumeKg += set.getWeight() * set.getReps();
                    setsByMuscle.merge(muscle, 1, Integer::sum);
                }
            }
        }

        List<PrEvent> personalRecords = computePrs(completedSessions, window);
        DietWeekSummary diet = summarizeDiet(request.dietEntries(), window, warnings, evidenceRefs);
        WeightTrend weightTrend = analyzeWeight(request.bodyMeasurements(), window.end());
        if (weightTrend == null || weightTrend.weeklySlopeKgPerDay() == null) {
            warnings.add(NutritionFlags.WEIGHT_TREND_INSUFFICIENT);
        }
        if (diet.completeDays() == 0
                || diet.completenessRatio() < NutritionAlgorithmVersion.WEEKLY_REVIEW_DIET_COMPLETENESS_MIN) {
            warnings.add(NutritionFlags.DIET_RECORDS_INSUFFICIENT);
        }

        Integer plannedWorkingSets = null;
        Double plannedCompletionRatio = null;
        int extraWorkingSets = 0;
        int plannedTotal = 0;
        boolean hasPlanned = false;
        for (PlannedWorkoutSnapshot planned : request.plannedWorkouts()) {
            if (planned == null || !window.contains(planned.date())) {
                continue;
            }
            hasPlanned = true;
            plannedTotal += planned.totalWorkingSets();
            evidenceRefs.add("planned:" + planned.date());
        }
        if (!hasPlanned) {
            warnings.add(NutritionFlags.NO_PLANNED_WORKOUTS);
        } else {
            plannedWorkingSets = plannedTotal;
            if (plannedTotal > 0) {
                plannedCompletionRatio = workingSets / (double) plannedTotal;
                extraWorkingSets = Math.max(0, workingSets - plannedTotal);
            } else {
                warnings.add(NutritionFlags.NO_DUE_PLANNED_SETS);
            }
        }

        List<DecisionRecord> decisions = sortedDecisions(request.previousDecisions(), window.end());
        DecisionSummary decisionSummary = DecisionSummary.of(decisions);
        if (decisionSummary.isEmpty()) {
            warnings.add(NutritionFlags.NO_DECISION_HISTORY);
        } else {
            for (DecisionRecord decision : decisions) {
                evidenceRefs.add("decision:" + decision.date() + ":" + decision.type());
            }
        }

        List<WeeklySuggestion> suggestions = buildSuggestions(window, windowSessions, workingSets,
                plannedWorkingSets, plannedCompletionRatio, diet, weightTrend, decisionSummary);

        DataCompleteness completeness = completenessOf(windowSessions.size(), diet, weightTrend, plannedWorkingSets);
        List<String> refs = capEvidence(evidenceRefs);
        Double weekVolumeKg = windowSessions.isEmpty() ? null : volumeKg;
        return new WeeklyReview(window, windowSessions.size(), workingSets, weekVolumeKg,
                plannedWorkingSets, plannedCompletionRatio, extraWorkingSets, setsByMuscle,
                personalRecords.size(), personalRecords, diet, weightTrend, suggestions, decisions,
                decisionSummary, generatedAt, NutritionAlgorithmVersion.ALG_05, completeness,
                List.copyOf(warnings), refs, NutritionFlags.NON_ATTRIBUTION_NOTE);
    }

    // ------------------------------------------------------------------
    // 训练与 PR
    // ------------------------------------------------------------------

    private static List<TrainingSession> completedSessions(List<TrainingSession> sessions) {
        List<TrainingSession> result = new ArrayList<>();
        if (sessions == null) {
            return result;
        }
        for (TrainingSession session : sessions) {
            if (session != null && TrainingSession.STATUS_COMPLETED.equals(session.getStatus())) {
                result.add(session);
            }
        }
        result.sort(Comparator.comparing(TrainingSession::getDate));
        return result;
    }

    private static boolean isCompletedWorkingSet(TrainingSet set) {
        return set != null
                && TrainingSet.STATE_COMPLETED.equals(set.getState())
                && !set.isWarmup();
    }

    private static String exerciseName(TrainingRecord record) {
        Exercise exercise = record.getExercise();
        if (exercise == null || exercise.getName() == null || exercise.getName().isBlank()) {
            return null;
        }
        return exercise.getName().trim();
    }

    private static String muscleOf(TrainingRecord record) {
        Exercise exercise = record.getExercise();
        if (exercise == null || exercise.getMuscleGroup() == null) {
            return UNKNOWN_MUSCLE;
        }
        return exercise.getMuscleGroup().name();
    }

    /** 本周 PR：只与窗口之前的真实历史比较；没有历史最好值不算 PR。 */
    private static List<PrEvent> computePrs(List<TrainingSession> sessions, ReviewWindow window) {
        TreeMap<String, Double> priorWeight = new TreeMap<>();
        TreeMap<String, Double> priorE1rm = new TreeMap<>();
        for (TrainingSession session : sessions) {
            if (!session.getDate().isBefore(window.start())) {
                continue;
            }
            for (TrainingRecord record : session.getRecords()) {
                String name = exerciseName(record);
                if (name == null) {
                    continue;
                }
                for (TrainingSet set : record.getSets()) {
                    if (!isCompletedWorkingSet(set)) {
                        continue;
                    }
                    if (set.getWeight() > 0 && !set.isFailed()) {
                        priorWeight.merge(name, set.getWeight(), Math::max);
                    }
                    Double e1rm = E1rmCalculator.estimate(set.getWeight(), set.getReps(), true, false,
                            set.getRir(), set.getRpe(), set.isFailed(), null);
                    if (e1rm != null) {
                        priorE1rm.merge(name, e1rm, Math::max);
                    }
                }
            }
        }
        TreeMap<String, PrEvent> events = new TreeMap<>();
        for (TrainingSession session : sessions) {
            if (!window.contains(session.getDate())) {
                continue;
            }
            for (TrainingRecord record : session.getRecords()) {
                String name = exerciseName(record);
                if (name == null) {
                    continue;
                }
                Double bestWeight = null;
                Double bestE1rm = null;
                for (TrainingSet set : record.getSets()) {
                    if (!isCompletedWorkingSet(set)) {
                        continue;
                    }
                    if (set.getWeight() > 0 && !set.isFailed()
                            && (bestWeight == null || set.getWeight() > bestWeight)) {
                        bestWeight = set.getWeight();
                    }
                    Double e1rm = E1rmCalculator.estimate(set.getWeight(), set.getReps(), true, false,
                            set.getRir(), set.getRpe(), set.isFailed(), null);
                    if (e1rm != null && (bestE1rm == null || e1rm > bestE1rm)) {
                        bestE1rm = e1rm;
                    }
                }
                String sourceId = sessionRef(session);
                Double priorWeightBest = priorWeight.get(name);
                if (bestWeight != null && priorWeightBest != null && bestWeight > priorWeightBest + 1e-9) {
                    events.put(name + "|W", new PrEvent(name, PrEvent.CATEGORY_WEIGHT, bestWeight,
                            priorWeightBest, sourceId));
                }
                Double priorE1rmBest = priorE1rm.get(name);
                if (bestE1rm != null && priorE1rmBest != null && bestE1rm > priorE1rmBest + 1e-9) {
                    events.put(name + "|E", new PrEvent(name, PrEvent.CATEGORY_E1RM, bestE1rm,
                            priorE1rmBest, sourceId));
                }
            }
        }
        return List.copyOf(events.values());
    }

    // ------------------------------------------------------------------
    // 饮食与体重
    // ------------------------------------------------------------------

    private static DietWeekSummary summarizeDiet(List<DietEntry> entries, ReviewWindow window,
                                                 Set<String> warnings, Set<String> evidenceRefs) {
        TreeMap<LocalDate, List<DietEntry>> byDate = new TreeMap<>();
        boolean legacyCompleteness = false;
        if (entries != null) {
            for (DietEntry entry : entries) {
                if (entry == null || !window.contains(entry.date())) {
                    continue;
                }
                byDate.computeIfAbsent(entry.date(), key -> new ArrayList<>()).add(entry);
                evidenceRefs.add("diet:" + entry.date());
                if (entry.completeness() == null) {
                    legacyCompleteness = true;
                }
            }
        }
        int completeDays = 0;
        double completeCalories = 0.0;
        for (List<DietEntry> dayEntries : byDate.values()) {
            boolean complete = true;
            for (DietEntry entry : dayEntries) {
                if (!DietEntry.COMPLETE.equals(entry.completeness())) {
                    complete = false;
                    break;
                }
            }
            if (complete) {
                completeDays++;
                for (DietEntry entry : dayEntries) {
                    completeCalories += entry.calories();
                }
            }
        }
        if (legacyCompleteness) {
            warnings.add(NutritionFlags.DIET_LEGACY_COMPLETENESS_UNKNOWN);
        }
        int recordedDays = byDate.size();
        double ratio = window.days() == 0 ? 0.0 : completeDays / (double) window.days();
        Double meanCalories = completeDays > 0 ? completeCalories / completeDays : null;
        return new DietWeekSummary(window.days(), recordedDays, completeDays,
                recordedDays - completeDays, ratio, meanCalories);
    }

    private static WeightTrend analyzeWeight(List<BodyMeasurement> measurements, LocalDate asOf) {
        List<WeightSample> samples = new ArrayList<>();
        if (measurements != null) {
            LocalDate from = asOf.minusDays(27);
            for (BodyMeasurement measurement : measurements) {
                if (measurement == null || measurement.getDate() == null || measurement.getWeight() == null) {
                    continue;
                }
                if (measurement.getDate().isBefore(from) || measurement.getDate().isAfter(asOf)) {
                    continue;
                }
                samples.add(new WeightSample(measurement.getDate(), measurement.getWeight()));
            }
        }
        return WeightSmoother.analyze(samples, asOf, WeightSmoothing.MEDIAN_7D);
    }

    // ------------------------------------------------------------------
    // 决策与建议
    // ------------------------------------------------------------------

    private static List<DecisionRecord> sortedDecisions(List<DecisionRecord> decisions, LocalDate windowEnd) {
        List<DecisionRecord> result = new ArrayList<>();
        if (decisions != null) {
            for (DecisionRecord decision : decisions) {
                if (decision != null && !decision.date().isAfter(windowEnd)) {
                    result.add(decision);
                }
            }
        }
        result.sort(Comparator.comparing(DecisionRecord::date).reversed()
                .thenComparing(DecisionRecord::type));
        return List.copyOf(result);
    }

    private static List<WeeklySuggestion> buildSuggestions(ReviewWindow window,
                                                           List<TrainingSession> windowSessions,
                                                           int workingSets, Integer plannedWorkingSets,
                                                           Double plannedCompletionRatio, DietWeekSummary diet,
                                                           WeightTrend weightTrend, DecisionSummary decisions) {
        List<WeeklySuggestion> suggestions = new ArrayList<>();
        if (diet.completenessRatio() < NutritionAlgorithmVersion.WEEKLY_REVIEW_DIET_COMPLETENESS_MIN) {
            suggestions.add(new WeeklySuggestion(NutritionFlags.SUGGESTION_DIET_RECORDING_INCOMPLETE,
                    String.format(Locale.ROOT,
                            "本周饮食完整记录 %d/%d 天（%.0f%%），营养分析暂不据此调整。",
                            diet.completeDays(), window.days(), diet.completenessRatio() * 100.0),
                    List.of()));
        }
        if (plannedCompletionRatio != null
                && plannedCompletionRatio < NutritionAlgorithmVersion.WEEKLY_REVIEW_PLAN_COMPLETION_LOW) {
            List<String> refs = new ArrayList<>();
            for (TrainingSession session : windowSessions) {
                refs.add(sessionRef(session));
            }
            suggestions.add(new WeeklySuggestion(NutritionFlags.SUGGESTION_PLANNED_COMPLETION_LOW,
                    String.format(Locale.ROOT,
                            "本周完成计划工作组 %d/%d（%.0f%%），可检查训练安排；未完成不代表失败。",
                            workingSets, plannedWorkingSets, plannedCompletionRatio * 100.0),
                    refs));
        }
        if (weightTrend == null || weightTrend.weeklySlopeKgPerDay() == null) {
            int samples = weightTrend == null ? 0 : weightTrend.weeklyWindowSampleCount();
            suggestions.add(new WeeklySuggestion(NutritionFlags.SUGGESTION_WEIGHT_SAMPLES_INSUFFICIENT,
                    String.format(Locale.ROOT,
                            "本周体重有效记录 %d 次（少于 %d 次），暂不显示周趋势。",
                            samples, NutritionAlgorithmVersion.MIN_WEIGHT_SAMPLES_FOR_WEEKLY_TREND),
                    weightTrend == null ? List.of() : weightTrend.sourceIds()));
        }
        int openDecisions = decisions.deferred() + decisions.pending();
        if (openDecisions > 0) {
            suggestions.add(new WeeklySuggestion(NutritionFlags.SUGGESTION_DECISIONS_PENDING,
                    String.format(Locale.ROOT,
                            "有 %d 条建议仍待处理（稍后/未决定），处理前不对训练结果作归因。",
                            openDecisions), List.of()));
        }
        if (windowSessions.isEmpty()) {
            suggestions.add(new WeeklySuggestion(NutritionFlags.SUGGESTION_NO_SESSIONS_RECORDED,
                    "本周没有已完成的训练记录（仅陈述事实，不推断原因）。", List.of()));
        }
        return suggestions;
    }

    private static DataCompleteness completenessOf(int sessionCount, DietWeekSummary diet,
                                                   WeightTrend weightTrend, Integer plannedWorkingSets) {
        boolean noData = sessionCount == 0 && diet.recordedDays() == 0
                && (weightTrend == null || weightTrend.dataCompleteness() == DataCompleteness.INSUFFICIENT);
        if (noData) {
            return DataCompleteness.INSUFFICIENT;
        }
        boolean full = sessionCount >= NutritionAlgorithmVersion.WEEKLY_REVIEW_MIN_SESSIONS_FOR_FULL
                && diet.completenessRatio() >= NutritionAlgorithmVersion.WEEKLY_REVIEW_DIET_COMPLETENESS_MIN
                && weightTrend != null && weightTrend.dataCompleteness() == DataCompleteness.FULL
                && plannedWorkingSets != null && plannedWorkingSets > 0;
        return full ? DataCompleteness.FULL : DataCompleteness.PARTIAL;
    }

    private static String sessionRef(TrainingSession session) {
        String uuid = session.getUuid();
        return "session:" + (uuid == null || uuid.isBlank() ? session.getDate().toString() : uuid);
    }

    private static List<String> capEvidence(Set<String> refs) {
        List<String> result = new ArrayList<>(refs);
        if (result.size() <= NutritionAlgorithmVersion.MAX_EVIDENCE_REFS) {
            return List.copyOf(result);
        }
        return List.copyOf(result.subList(0, NutritionAlgorithmVersion.MAX_EVIDENCE_REFS));
    }
}
