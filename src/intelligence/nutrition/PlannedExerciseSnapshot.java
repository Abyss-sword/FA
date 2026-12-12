package intelligence.nutrition;

/**
 * 计划动作快照（只读投影）：来自 M2 计划版本/日程处方 JSON，不写回数据库。
 *
 * @param exerciseName 动作名称
 * @param workingSets  计划工作组数（不含热身）
 * @param reps         示例处方次数（可为空，处方可能是次数区间）
 * @param weightKg     示例处方重量（kg，可为空）
 */
public record PlannedExerciseSnapshot(String exerciseName, int workingSets, Integer reps, Double weightKg) {

    public PlannedExerciseSnapshot {
        if (exerciseName == null || exerciseName.isBlank()) {
            throw new IllegalArgumentException("计划动作名称不能为空");
        }
        if (workingSets < 0) {
            throw new IllegalArgumentException("计划工作组数不能为负数");
        }
        if (reps != null && reps < 0) {
            throw new IllegalArgumentException("计划次数不能为负数");
        }
        if (weightKg != null && (!Double.isFinite(weightKg) || weightKg < 0)) {
            throw new IllegalArgumentException("计划重量必须是非负有限数或 null");
        }
        exerciseName = exerciseName.trim();
    }
}
