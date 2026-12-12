package intelligence.nutrition;

import intelligence.DataCompleteness;
import intelligence.E1rmCalculator;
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
import java.util.TreeSet;

/**
 * ALG-05 周期复盘（纯计算）：比较计划快照与真实表现，列出差异与进阶事件。
 *
 * <p>非归因纪律：计划未执行、组数不同、计划外训练都只描述事实；
 * 数据不足时显式标记，不把“未记录”推断为“没练”或“失败”。</p>
 */
public final class CycleReviewService {

    /** 计算周期复盘。 */
    public CycleReview review(CycleReviewRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("周期复盘请求不能为空");
        }
        LocalDate start = request.start();
        LocalDate end = request.end();
        LocalDateTime generatedAt = request.generatedAt() == null ? LocalDateTime.now() : request.generatedAt();
        LinkedHashSet<String> warnings = new LinkedHashSet<>();
        LinkedHashSet<String> evidenceRefs = new LinkedHashSet<>();
        List<String> differences = new ArrayList<>();

        List<PlannedWorkoutSnapshot> planned = new ArrayList<>();
        for (PlannedWorkoutSnapshot workout : request.plannedWorkouts()) {
            if (workout != null && request.contains(workout.date())) {
                planned.add(workout);
                evidenceRefs.add("planned:" + workout.date());
            }
        }
        planned.sort(Comparator.comparing(PlannedWorkoutSnapshot::date));

        List<TrainingSession> performed = new ArrayList<>();
        for (TrainingSession session : request.sessions()) {
            if (session != null && TrainingSession.STATUS_COMPLETED.equals(session.getStatus())
                    && request.contains(session.getDate())) {
                performed.add(session);
                evidenceRefs.add(sessionRef(session));
            }
        }
        performed.sort(Comparator.comparing(TrainingSession::getDate));
        Map<LocalDate, List<TrainingSession>> performedByDate = new TreeMap<>();
        for (TrainingSession session : performed) {
            performedByDate.computeIfAbsent(session.getDate(), key -> new ArrayList<>()).add(session);
        }

        int plannedWorkingSets = 0;
        int actualWorkingSets = 0;
        List<CycleReview.WorkoutComparison> comparisons = new ArrayList<>();
        Set<LocalDate> plannedDates = new TreeSet<>();
        boolean anyPlannedNotPerformed = false;
        for (PlannedWorkoutSnapshot workout : planned) {
            plannedDates.add(workout.date());
            plannedWorkingSets += workout.totalWorkingSets();
            List<TrainingSession> daySessions = performedByDate.getOrDefault(workout.date(), List.of());
            boolean performedFlag = !daySessions.isEmpty();
            Map<String, ActualAggregate> actualByExercise = aggregateExercises(daySessions);
            int dayActualSets = 0;
            for (ActualAggregate aggregate : actualByExercise.values()) {
                dayActualSets += aggregate.sets;
            }
            actualWorkingSets += dayActualSets;
            List<String> workoutFlags = new ArrayList<>();
            if (!performedFlag) {
                anyPlannedNotPerformed = true;
                workoutFlags.add(NutritionFlags.PLANNED_WORKOUT_NOT_PERFORMED);
                differences.add(workout.date() + " 未记录对应训练（计划："
                        + (workout.name().isBlank() ? "未命名" : workout.name())
                        + "）；未执行不等于失败，可能因日程调整。");
            }
            List<CycleReview.ExerciseComparison> exerciseComparisons = new ArrayList<>();
            for (PlannedExerciseSnapshot plannedExercise : workout.exercises()) {
                ActualAggregate actual = actualByExercise.remove(plannedExercise.exerciseName());
                int actualSets = actual == null ? 0 : actual.sets;
                Double actualTop = actual == null ? null : actual.topWeightKg;
                Double actualVolume = actual == null ? null : actual.volumeKg;
                Double plannedVolume = plannedVolume(plannedExercise);
                String note = "";
                if (actualSets == 0) {
                    workoutFlags.add(NutritionFlags.PLANNED_EXERCISE_NOT_PERFORMED);
                    note = "未记录该动作（不推断原因）";
                } else if (actualSets != plannedExercise.workingSets()) {
                    workoutFlags.add(NutritionFlags.SET_COUNT_DIFFERS_FROM_PLAN);
                    note = "实际组数与计划不同（额外组/未完成组都按事实记录）";
                    differences.add(workout.date() + " " + plannedExercise.exerciseName()
                            + "：计划 " + plannedExercise.workingSets() + " 组 / 实际 " + actualSets + " 组");
                }
                exerciseComparisons.add(new CycleReview.ExerciseComparison(plannedExercise.exerciseName(),
                        plannedExercise.workingSets(), actualSets, plannedExercise.weightKg(), actualTop,
                        plannedVolume, actualVolume, note));
            }
            for (Map.Entry<String, ActualAggregate> extra : actualByExercise.entrySet()) {
                exerciseComparisons.add(new CycleReview.ExerciseComparison(extra.getKey(), null,
                        extra.getValue().sets, null, extra.getValue().topWeightKg, null,
                        extra.getValue().volumeKg, "计划外动作"));
            }
            if (performedFlag && dayActualSets == 0) {
                differences.add(workout.date() + " 有训练记录但没有完成工作组（计划："
                        + (workout.name().isBlank() ? "未命名" : workout.name()) + "）");
            }
            comparisons.add(new CycleReview.WorkoutComparison(workout.date(), workout.name(), performedFlag,
                    workout.totalWorkingSets(), dayActualSets, exerciseComparisons, workoutFlags));
        }

        Set<LocalDate> unplannedDates = new TreeSet<>(performedByDate.keySet());
        unplannedDates.removeAll(plannedDates);
        if (!unplannedDates.isEmpty()) {
            warnings.add(NutritionFlags.UNPLANNED_WORKOUT_PRESENT);
            for (LocalDate date : unplannedDates) {
                List<TrainingSession> sessions = performedByDate.get(date);
                String title = sessions.isEmpty() || sessions.get(0).getTitle().isBlank()
                        ? "未命名训练" : sessions.get(0).getTitle();
                differences.add(date + " 计划外训练：" + title + "（按事实记录，不作为违约）");
            }
        }

        List<ProgressionEvent> progressionEvents = new ArrayList<>();
        for (ProgressionEvent event : request.progressionEvents()) {
            if (event != null && request.contains(event.date())) {
                progressionEvents.add(event);
            }
        }
        progressionEvents.addAll(derivedProgression(performed));
        progressionEvents.sort(Comparator.comparing(ProgressionEvent::date)
                .thenComparing(ProgressionEvent::exerciseName));

        if (planned.isEmpty()) {
            warnings.add(NutritionFlags.NO_PLAN_SNAPSHOTS);
        }
        if (performed.isEmpty()) {
            warnings.add(NutritionFlags.NO_PERFORMED_SESSIONS);
        }
        if (anyPlannedNotPerformed) {
            warnings.add(NutritionFlags.PLANNED_WORKOUT_NOT_PERFORMED);
        }
        for (CycleReview.WorkoutComparison comparison : comparisons) {
            for (String flag : comparison.flags()) {
                if (NutritionFlags.SET_COUNT_DIFFERS_FROM_PLAN.equals(flag)
                        || NutritionFlags.PLANNED_EXERCISE_NOT_PERFORMED.equals(flag)) {
                    warnings.add(flag);
                }
            }
        }

        Integer plannedSetsOrNull = planned.isEmpty() ? null : plannedWorkingSets;
        Double completionRatio = plannedWorkingSets > 0 ? actualWorkingSets / (double) plannedWorkingSets : null;
        DataCompleteness completeness;
        if (planned.isEmpty() && performed.isEmpty()) {
            completeness = DataCompleteness.INSUFFICIENT;
        } else if (planned.isEmpty() || performed.isEmpty()) {
            completeness = DataCompleteness.PARTIAL;
        } else {
            completeness = anyPlannedNotPerformed ? DataCompleteness.PARTIAL : DataCompleteness.FULL;
        }
        return new CycleReview(request.cycleName(), start, end, planned.size(),
                performedByDate.size(), unplannedDates.size(), plannedSetsOrNull, actualWorkingSets,
                completionRatio, comparisons, progressionEvents, differences,
                NutritionFlags.NON_ATTRIBUTION_NOTE, generatedAt, NutritionAlgorithmVersion.ALG_05,
                completeness, List.copyOf(warnings), capEvidence(evidenceRefs));
    }

    private static Map<String, ActualAggregate> aggregateExercises(List<TrainingSession> sessions) {
        Map<String, ActualAggregate> result = new TreeMap<>();
        for (TrainingSession session : sessions) {
            for (TrainingRecord record : session.getRecords()) {
                if (record == null) {
                    continue;
                }
                Exercise exercise = record.getExercise();
                if (exercise == null || exercise.getName() == null || exercise.getName().isBlank()) {
                    continue;
                }
                String name = exercise.getName().trim();
                ActualAggregate aggregate = result.computeIfAbsent(name, key -> new ActualAggregate());
                for (TrainingSet set : record.getSets()) {
                    if (set == null || !TrainingSet.STATE_COMPLETED.equals(set.getState()) || set.isWarmup()) {
                        continue;
                    }
                    aggregate.sets++;
                    aggregate.volumeKg += set.getWeight() * set.getReps();
                    if (set.getWeight() > 0
                            && (aggregate.topWeightKg == null || set.getWeight() > aggregate.topWeightKg)) {
                        aggregate.topWeightKg = set.getWeight();
                    }
                }
            }
        }
        result.values().removeIf(aggregate -> aggregate.sets == 0);
        return result;
    }

    private static Double plannedVolume(PlannedExerciseSnapshot exercise) {
        if (exercise.weightKg() == null || exercise.reps() == null) {
            return null;
        }
        return exercise.weightKg() * exercise.reps() * exercise.workingSets();
    }

    /** 从周期内真实表现推导进阶事件：同一动作最早 vs 最晚的 e1RM。 */
    private static List<ProgressionEvent> derivedProgression(List<TrainingSession> sessions) {
        Map<String, TreeMap<LocalDate, Double>> bestByExerciseDate = new TreeMap<>();
        for (TrainingSession session : sessions) {
            for (TrainingRecord record : session.getRecords()) {
                if (record == null) {
                    continue;
                }
                Exercise exercise = record.getExercise();
                if (exercise == null || exercise.getName() == null || exercise.getName().isBlank()) {
                    continue;
                }
                String name = exercise.getName().trim();
                TreeMap<LocalDate, Double> byDate = bestByExerciseDate.computeIfAbsent(name,
                        key -> new TreeMap<>());
                for (TrainingSet set : record.getSets()) {
                    if (set == null || !TrainingSet.STATE_COMPLETED.equals(set.getState()) || set.isWarmup()) {
                        continue;
                    }
                    Double e1rm = E1rmCalculator.estimate(set.getWeight(), set.getReps(), true, false,
                            set.getRir(), set.getRpe(), set.isFailed(), null);
                    if (e1rm != null) {
                        byDate.merge(session.getDate(), e1rm, Math::max);
                    }
                }
            }
        }
        List<ProgressionEvent> events = new ArrayList<>();
        for (Map.Entry<String, TreeMap<LocalDate, Double>> entry : bestByExerciseDate.entrySet()) {
            TreeMap<LocalDate, Double> byDate = entry.getValue();
            if (byDate.size() < 2) {
                continue;
            }
            double first = byDate.firstEntry().getValue();
            double last = byDate.lastEntry().getValue();
            double delta = last - first;
            String kind;
            if (delta >= NutritionAlgorithmVersion.CYCLE_E1RM_EVENT_DELTA_KG) {
                kind = ProgressionEvent.KIND_ADVANCE;
            } else if (delta <= -NutritionAlgorithmVersion.CYCLE_E1RM_EVENT_DELTA_KG) {
                kind = ProgressionEvent.KIND_DECLINE;
            } else {
                kind = ProgressionEvent.KIND_HOLD;
            }
            String description = String.format(Locale.ROOT,
                    "周期内 e1RM %.1f → %.1f kg（%+.1f kg）；仅为观察，不归因于具体计划改动",
                    first, last, delta);
            events.add(new ProgressionEvent(byDate.lastKey(), entry.getKey(), kind, description,
                    ProgressionEvent.ORIGIN_DERIVED));
        }
        return events;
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

    /** 单动作聚合（工作组数/吨位/最大重量）。 */
    private static final class ActualAggregate {
        private int sets;
        private double volumeKg;
        private Double topWeightKg;
    }
}
