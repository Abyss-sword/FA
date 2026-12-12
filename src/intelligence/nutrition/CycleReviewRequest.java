package intelligence.nutrition;

import model.TrainingSession;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 周期复盘输入：周期区间 + 计划快照 + 真实训练 + 进阶事件。
 *
 * <p>计划快照可由 M2 {@link PlanSnapshotAdapter} 从 prescription_json 读取；
 * 服务本身不访问数据库、不写回任何数据。</p>
 *
 * @param cycleName         周期名称（可空）
 * @param start             周期开始日（含）
 * @param end               周期结束日（含）
 * @param plannedWorkouts   计划快照
 * @param sessions          真实训练会话（只使用已完成会话）
 * @param progressionEvents 外部提供的进阶事件
 * @param generatedAt       生成时间（null 用当前时间）
 */
public record CycleReviewRequest(String cycleName, LocalDate start, LocalDate end,
                                 List<PlannedWorkoutSnapshot> plannedWorkouts,
                                 List<TrainingSession> sessions,
                                 List<ProgressionEvent> progressionEvents, LocalDateTime generatedAt) {

    public CycleReviewRequest {
        if (start == null || end == null) {
            throw new IllegalArgumentException("周期起止日期不能为空");
        }
        if (start.isAfter(end)) {
            throw new IllegalArgumentException("周期开始日期不能晚于结束日期");
        }
        cycleName = cycleName == null || cycleName.isBlank() ? "周期复盘" : cycleName.trim();
        plannedWorkouts = plannedWorkouts == null ? List.of() : List.copyOf(plannedWorkouts);
        sessions = sessions == null ? List.of() : List.copyOf(sessions);
        progressionEvents = progressionEvents == null ? List.of() : List.copyOf(progressionEvents);
    }

    /** 日期是否在周期内。 */
    public boolean contains(LocalDate date) {
        return date != null && !date.isBefore(start) && !date.isAfter(end);
    }
}
