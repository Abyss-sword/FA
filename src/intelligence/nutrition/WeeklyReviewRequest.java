package intelligence.nutrition;

import model.BodyMeasurement;
import model.DietEntry;
import model.TrainingSession;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

/**
 * 周报输入（只读投影：训练/饮食/体重/计划快照/历史决策都由调用方从仓储读取后传入）。
 *
 * <p>sessions 应包含窗口前后的完整历史：窗口内数据用于本周统计，
 * 窗口之前的数据只用于计算“本周 PR 的历史最好值”，不会混入本周评分。</p>
 *
 * @param basis             口径（null 按自然周）
 * @param referenceDate     参考日（必填）
 * @param zoneId            时区（null 用系统默认）
 * @param sessions          训练会话（建议传全历史已完成会话）
 * @param dietEntries       饮食条目（建议传窗口前后若干天）
 * @param bodyMeasurements  身体测量（用于体重趋势）
 * @param plannedWorkouts   计划快照（窗口内）
 * @param previousDecisions 历史决策结果
 * @param generatedAt       生成时间（null 用当前时间；测试可固定）
 */
public record WeeklyReviewRequest(ReviewBasis basis, LocalDate referenceDate, ZoneId zoneId,
                                  List<TrainingSession> sessions, List<DietEntry> dietEntries,
                                  List<BodyMeasurement> bodyMeasurements,
                                  List<PlannedWorkoutSnapshot> plannedWorkouts,
                                  List<DecisionRecord> previousDecisions, LocalDateTime generatedAt) {

    public WeeklyReviewRequest {
        if (referenceDate == null) {
            throw new IllegalArgumentException("周报参考日不能为空");
        }
        basis = basis == null ? ReviewBasis.NATURAL_WEEK : basis;
        sessions = sessions == null ? List.of() : List.copyOf(sessions);
        dietEntries = dietEntries == null ? List.of() : List.copyOf(dietEntries);
        bodyMeasurements = bodyMeasurements == null ? List.of() : List.copyOf(bodyMeasurements);
        plannedWorkouts = plannedWorkouts == null ? List.of() : List.copyOf(plannedWorkouts);
        previousDecisions = previousDecisions == null ? List.of() : List.copyOf(previousDecisions);
    }
}
