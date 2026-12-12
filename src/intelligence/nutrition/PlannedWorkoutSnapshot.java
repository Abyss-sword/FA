package intelligence.nutrition;

import java.time.LocalDate;
import java.util.List;

/**
 * 计划训练日快照（周期复盘/周报的只读计划侧）。
 *
 * <p>可由 M2 {@code PlanSnapshotCodec.decodeWorkout(prescriptionJson)} 或
 * {@code PlannedWorkoutStore} 的日程处方投影得到；本类不访问数据库。</p>
 *
 * @param date          计划日期
 * @param name          训练日名称（可空）
 * @param planVersionId 计划版本 ID（可空）
 * @param exercises     动作处方列表
 */
public record PlannedWorkoutSnapshot(LocalDate date, String name, String planVersionId,
                                     List<PlannedExerciseSnapshot> exercises) {

    public PlannedWorkoutSnapshot {
        if (date == null) {
            throw new IllegalArgumentException("计划日期不能为空");
        }
        name = name == null ? "" : name.trim();
        planVersionId = planVersionId == null || planVersionId.isBlank() ? null : planVersionId.trim();
        exercises = exercises == null ? List.of() : List.copyOf(exercises);
    }

    /** 计划工作组总数（不含热身）。 */
    public int totalWorkingSets() {
        int total = 0;
        for (PlannedExerciseSnapshot exercise : exercises) {
            total += exercise.workingSets();
        }
        return total;
    }
}
