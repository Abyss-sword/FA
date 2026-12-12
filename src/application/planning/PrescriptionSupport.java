package application.planning;

import application.DomainError;
import service.PlannedWorkoutStore;
import service.PlannedWorkoutStore.PlannedExercise;

import java.util.ArrayList;
import java.util.List;

/**
 * 日程处方读取/兼容转换的小工具（仅供 application.planning 内部使用）。
 *
 * <p>v8 之前的 planned_workout 只有旧列（name/focus）与 planned_workout_exercise 单组样本，
 * 没有 prescription_json。本类负责：</p>
 * <ul>
 *   <li>优先解码 prescription_json；没有时用旧列重建一个「动作名 + 组数」的最小处方，
 *       以便复制周/应用新版本可以继续工作；</li>
 *   <li>把完整处方压成旧表镜像（单组样本）写回 planned_workout_exercise，保持旧页面可用。</li>
 * </ul>
 *
 * <p>旧列只有单组样本，重建时按组数复制同一组值；样本 RPE/重量为 0（旧约定：未记录）时
 * 重建为 null，避免把未知当成真实 0。完整保真只以 prescription_json 为准。</p>
 */
final class PrescriptionSupport {

    private PrescriptionSupport() {
    }

    /** 取日程的处方：有快照读快照，否则用旧列重建。 */
    static PlanSnapshotCodec.WorkoutPrescription of(PlannedWorkoutStore.ScheduledWorkout workout) {
        if (workout == null) {
            throw new DomainError(DomainError.Code.INVALID, "训练日程不能为空");
        }
        if (workout.prescriptionJson() != null && !workout.prescriptionJson().isBlank()) {
            PlanSnapshotCodec.WorkoutPrescription decoded =
                    PlanSnapshotCodec.decodeWorkout(workout.prescriptionJson());
            return new PlanSnapshotCodec.WorkoutPrescription(
                    decoded.planVersionId() != null ? decoded.planVersionId() : workout.planVersionId(),
                    decoded.planName() != null ? decoded.planName() : workout.planName(),
                    decoded.name() != null ? decoded.name() : workout.name(),
                    decoded.focus() != null ? decoded.focus() : workout.focus(),
                    decoded.progressionRule(),
                    decoded.exercises());
        }
        return fromLegacy(workout);
    }

    /** 用旧列/旧动作表重建最小处方（只有动作名与组数，完整字段未知）。 */
    static PlanSnapshotCodec.WorkoutPrescription fromLegacy(PlannedWorkoutStore.ScheduledWorkout workout) {
        List<PlanSnapshotCodec.ExercisePrescription> exercises = new ArrayList<>();
        for (PlannedExercise legacy : workout.exercises()) {
            List<PlanSnapshotCodec.SetPrescription> sets = new ArrayList<>();
            int count = Math.max(0, legacy.sets());
            for (int i = 0; i < count; i++) {
                sets.add(new PlanSnapshotCodec.SetPrescription(
                        legacy.weight() == 0 ? null : legacy.weight(),
                        legacy.reps() <= 0 ? null : legacy.reps(),
                        legacy.rpe() == 0 ? null : legacy.rpe(),
                        null, null, null, null));
            }
            exercises.add(new PlanSnapshotCodec.ExercisePrescription(legacy.name(), null, null, sets));
        }
        return new PlanSnapshotCodec.WorkoutPrescription(workout.planVersionId(), workout.planName(),
                workout.name(), workout.focus(), null, exercises);
    }

    /**
     * 把完整处方压成旧表镜像：一个动作一行，组数=组数，次数/RPE/重量取第一个工作组样本。
     *
     * <p>旧表本来就只有单组样本（历史表示），完整数据仍在 prescription_json。</p>
     */
    static List<PlannedExercise> legacyExercises(List<PlanSnapshotCodec.ExercisePrescription> exercises) {
        List<PlannedExercise> legacy = new ArrayList<>();
        if (exercises == null) {
            return legacy;
        }
        for (PlanSnapshotCodec.ExercisePrescription exercise : exercises) {
            PlanSnapshotCodec.SetPrescription sample = firstWorkingSet(exercise.plannedSets());
            int reps = sample != null && sample.reps() != null ? sample.reps() : 0;
            double rpe = sample != null && sample.rpe() != null ? sample.rpe() : 0;
            double weight = sample != null && sample.weightKg() != null ? sample.weightKg() : 0;
            legacy.add(new PlannedExercise(exercise.name(), exercise.plannedSets().size(), reps, rpe, weight));
        }
        return legacy;
    }

    /** 选旧表镜像的样本组：优先非热身且次数有效的工作组，否则第一组。 */
    private static PlanSnapshotCodec.SetPrescription firstWorkingSet(
            List<PlanSnapshotCodec.SetPrescription> sets) {
        if (sets == null || sets.isEmpty()) {
            return null;
        }
        for (PlanSnapshotCodec.SetPrescription set : sets) {
            if (!Boolean.TRUE.equals(set.warmup()) && set.reps() != null && set.reps() > 0) {
                return set;
            }
        }
        return sets.get(0);
    }
}
