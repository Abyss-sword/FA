package intelligence;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * 计划日程的只读快照（TR-01 将来的计划版本/日程快照的最小输入）。
 *
 * <p>遵从度计算只读该快照：应完成组数来自计划本身，不从实际训练反推，避免“悄悄改分母”。
 */
public record PlannedSchedule(List<ScheduledWorkout> workouts) {

    public PlannedSchedule {
        List<ScheduledWorkout> cleaned = new ArrayList<>();
        if (workouts != null) {
            for (ScheduledWorkout workout : workouts) {
                if (workout != null) {
                    cleaned.add(workout);
                }
            }
        }
        workouts = List.copyOf(cleaned);
    }

    public static PlannedSchedule empty() {
        return new PlannedSchedule(List.of());
    }

    public static PlannedSchedule of(ScheduledWorkout... workouts) {
        return new PlannedSchedule(workouts == null ? List.of() : List.of(workouts));
    }

    public boolean isEmpty() {
        return workouts.isEmpty();
    }

    /** 最早的计划日期；没有计划返回 null。 */
    public LocalDate earliestDate() {
        LocalDate earliest = null;
        for (ScheduledWorkout workout : workouts) {
            if (earliest == null || workout.date().isBefore(earliest)) {
                earliest = workout.date();
            }
        }
        return earliest;
    }

    /** 全部计划组数（含未来）。 */
    public int totalPlannedSets() {
        int total = 0;
        for (ScheduledWorkout workout : workouts) {
            total += workout.plannedSets();
        }
        return total;
    }

    /** 单个训练日计划。 */
    public record ScheduledWorkout(LocalDate date, List<PlannedExercise> exercises) {
        public ScheduledWorkout {
            if (date == null) {
                throw new IllegalArgumentException("计划日期不能为空");
            }
            List<PlannedExercise> cleaned = new ArrayList<>();
            if (exercises != null) {
                for (PlannedExercise exercise : exercises) {
                    if (exercise != null) {
                        cleaned.add(exercise);
                    }
                }
            }
            exercises = List.copyOf(cleaned);
        }

        public static ScheduledWorkout of(LocalDate date, PlannedExercise... exercises) {
            return new ScheduledWorkout(date, exercises == null ? List.of() : List.of(exercises));
        }

        public int plannedSets() {
            int total = 0;
            for (PlannedExercise exercise : exercises) {
                total += exercise.plannedSets();
            }
            return total;
        }
    }

    /** 单个计划动作（组数）。 */
    public record PlannedExercise(String exerciseName, int plannedSets) {
        public PlannedExercise {
            if (exerciseName == null || exerciseName.isBlank()) {
                throw new IllegalArgumentException("计划动作名称不能为空");
            }
            exerciseName = exerciseName.trim();
            plannedSets = Math.max(0, plannedSets);
        }
    }
}
