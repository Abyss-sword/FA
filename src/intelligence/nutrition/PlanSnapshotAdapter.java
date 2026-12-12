package intelligence.nutrition;

import application.planning.PlanSnapshotCodec;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * M2 计划快照的只读适配器：把 {@code planned_workout.prescription_json} 解码成
 * 周报/周期复盘使用的 {@link PlannedWorkoutSnapshot}。
 *
 * <p>使用 M2 {@link PlanSnapshotCodec#decodeWorkout(String)}（纯静态解析，不访问数据库），
 * 调用方可以从 {@code PlannedWorkoutStore} 取得 prescription_json 后传入。</p>
 *
 * <p>解码规则：只统计非热身处方组；重量取处方中非热身组的最大重量（可为 null），
 * 次数取第一个非空处方的次数（处方可能是区间，单值仅作示例）。</p>
 */
public final class PlanSnapshotAdapter {

    private PlanSnapshotAdapter() {
    }

    /**
     * 从单日处方 JSON 构建计划快照。
     *
     * @param prescriptionJson planned_workout.prescription_json（不能为空）
     * @param date             该日程日期（不能为空）
     * @return 计划快照（动作列表顺序保持处方顺序）
     * @throws application.DomainError 处方 JSON 结构非法
     */
    public static PlannedWorkoutSnapshot fromPrescriptionJson(String prescriptionJson, LocalDate date) {
        if (date == null) {
            throw new IllegalArgumentException("计划快照日期不能为空");
        }
        PlanSnapshotCodec.WorkoutPrescription prescription =
                PlanSnapshotCodec.decodeWorkout(prescriptionJson);
        String name = prescription.name() != null && !prescription.name().isBlank()
                ? prescription.name() : prescription.planName();
        List<PlannedExerciseSnapshot> exercises = new ArrayList<>();
        if (prescription.exercises() != null) {
            for (PlanSnapshotCodec.ExercisePrescription exercise : prescription.exercises()) {
                if (exercise == null) {
                    continue;
                }
                int workingSets = 0;
                Double topWeight = null;
                Integer reps = null;
                if (exercise.plannedSets() != null) {
                    for (PlanSnapshotCodec.SetPrescription set : exercise.plannedSets()) {
                        if (set == null || Boolean.TRUE.equals(set.warmup())) {
                            continue;
                        }
                        workingSets++;
                        if (set.weightKg() != null && (topWeight == null || set.weightKg() > topWeight)) {
                            topWeight = set.weightKg();
                        }
                        if (reps == null && set.reps() != null) {
                            reps = set.reps();
                        }
                    }
                }
                exercises.add(new PlannedExerciseSnapshot(exercise.name(), workingSets, reps, topWeight));
            }
        }
        return new PlannedWorkoutSnapshot(date, name, prescription.planVersionId(), exercises);
    }
}
