package application.analysis;

/**
 * 来源覆盖度：本次结果实际读取/使用的来源记录数量，便于 UI 显示“基于多少条记录”和审计。
 *
 * <p>计数只统计落在所选时间窗（及计划版本过滤）内的记录；无法归属时间窗的记录不计入。
 * 记录数为 0 时视图必须返回 INSUFFICIENT，而不是空趋势或用 0 补齐。</p>
 */
public record AnalysisSourceCoverage(int bodyMeasurements, int trainingSessions, int trainingSets,
                                     int plannedWorkouts, int planVersions, int cycles,
                                     int recommendations, int proposals) {

    public AnalysisSourceCoverage {
        bodyMeasurements = Math.max(0, bodyMeasurements);
        trainingSessions = Math.max(0, trainingSessions);
        trainingSets = Math.max(0, trainingSets);
        plannedWorkouts = Math.max(0, plannedWorkouts);
        planVersions = Math.max(0, planVersions);
        cycles = Math.max(0, cycles);
        recommendations = Math.max(0, recommendations);
        proposals = Math.max(0, proposals);
    }

    /** 空覆盖度。 */
    public static AnalysisSourceCoverage empty() {
        return new AnalysisSourceCoverage(0, 0, 0, 0, 0, 0, 0, 0);
    }

    /** 来源记录总数。 */
    public int totalSources() {
        return bodyMeasurements + trainingSessions + trainingSets + plannedWorkouts
                + planVersions + cycles + recommendations + proposals;
    }

    /** 是否没有任何来源记录。 */
    public boolean isEmpty() {
        return totalSources() == 0;
    }

    /** 人类可读摘要（中文；导出/日志用）。 */
    public String describe() {
        return "身体测量 " + bodyMeasurements + " 条；训练会话 " + trainingSessions + " 次；训练组 "
                + trainingSets + " 组；计划日程 " + plannedWorkouts + " 条；计划版本 " + planVersions
                + " 个；周期 " + cycles + " 个；建议 " + recommendations + " 条；提案 " + proposals + " 个";
    }
}
