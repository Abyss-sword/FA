package service;

import model.Exercise;
import model.TrainingPlan;
import model.TrainingSet;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * 把用户已经编辑好的训练计划排到日期上。
 * 只生成训练日程，不增删计划里的动作，也不改计划组数据。
 */
public final class PlanScheduleBuilder {

    private PlanScheduleBuilder() {
    }

    /** 按计划动作顺序轮流分到连续日期。没有动作时返回空列表。 */
    public static List<PlannedWorkoutStore.PlannedWorkout> fromPlan(TrainingPlan plan, int days, LocalDate start) {
        List<PlannedWorkoutStore.PlannedWorkout> workouts = new ArrayList<>();
        if (plan == null || plan.getExercises().isEmpty()) {
            return workouts;
        }
        int dayCount = Math.max(1, Math.min(6, days));
        LocalDate first = start == null ? LocalDate.now().plusDays(1) : start;
        List<List<Exercise>> buckets = new ArrayList<>();
        for (int i = 0; i < dayCount; i++) {
            buckets.add(new ArrayList<>());
        }
        List<Exercise> exercises = plan.getExercises();
        for (int i = 0; i < exercises.size(); i++) {
            buckets.get(i % dayCount).add(exercises.get(i));
        }
        for (int day = 0; day < dayCount; day++) {
            if (buckets.get(day).isEmpty()) {
                continue;
            }
            List<PlannedWorkoutStore.PlannedExercise> planned = new ArrayList<>();
            for (Exercise exercise : buckets.get(day)) {
                planned.add(toPlannedExercise(plan, exercise));
            }
            workouts.add(new PlannedWorkoutStore.PlannedWorkout(first.plusDays(day), "", "DAY", planned));
        }
        return workouts;
    }

    /**
     * 只保留训练计划里已有的动作。AI 写出的未知动作不会进入日程，也不会回写计划。
     */
    public static List<PlannedWorkoutStore.PlannedWorkout> keepKnownExercises(
            TrainingPlan plan, List<PlannedWorkoutStore.PlannedWorkout> custom) {
        List<PlannedWorkoutStore.PlannedWorkout> kept = new ArrayList<>();
        if (plan == null || custom == null) {
            return kept;
        }
        for (PlannedWorkoutStore.PlannedWorkout workout : custom) {
            if (workout == null || workout.exercises() == null) {
                continue;
            }
            List<PlannedWorkoutStore.PlannedExercise> exercises = new ArrayList<>();
            for (PlannedWorkoutStore.PlannedExercise exercise : workout.exercises()) {
                if (exercise != null && plan.getExerciseByName(exercise.name()) != null) {
                    exercises.add(exercise);
                }
            }
            if (!exercises.isEmpty() && workout.date() != null) {
                kept.add(new PlannedWorkoutStore.PlannedWorkout(
                        workout.date(), workout.name(), workout.focus(), exercises));
            }
        }
        return kept;
    }

    private static PlannedWorkoutStore.PlannedExercise toPlannedExercise(TrainingPlan plan, Exercise exercise) {
        List<TrainingSet> sets = plan.getPlannedSets(exercise.getName());
        List<TrainingSet> working = new ArrayList<>();
        for (TrainingSet set : sets) {
            if (!set.isWarmup() && !set.isFailed() && set.getReps() > 0) {
                working.add(set);
            }
        }
        if (working.isEmpty()) {
            return new PlannedWorkoutStore.PlannedExercise(exercise.getName(), 3, 8, 8, 0);
        }
        TrainingSet sample = working.get(0);
        double rpe = sample.getRpe() != null ? sample.getRpe() : 8;
        return new PlannedWorkoutStore.PlannedExercise(
                exercise.getName(), working.size(), sample.getReps(), rpe, sample.getWeight());
    }
}
