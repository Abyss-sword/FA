package intelligence;

import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * 可比历史特征（ALG-02 输入）：最近 1–3 次有效记录 + 个人基线（中位数）+ e1RM 趋势 + 数据充分性。
 *
 * <p>数据不足时基线与趋势的 value 为 null（INSUFFICIENT），绝不返回 0；调用方应展示
 * “数据不足”而不是“持平/下降”。
 */
public record FeatureSnapshot(String exerciseName, ExerciseMeta meta, int comparableSessionCount,
                              List<ComparableSession> recentSessions, Metric baselineWeightKg,
                              Metric baselineE1rmKg, Metric trendE1rmKgPerWeek,
                              DataCompleteness completeness, Set<String> qualityFlags) {

    public FeatureSnapshot {
        if (exerciseName == null || exerciseName.isBlank()) {
            throw new IllegalArgumentException("动作名称不能为空");
        }
        meta = meta == null ? new ExerciseMeta(TrackingType.CUSTOM, "", List.of(), List.of()) : meta;
        recentSessions = recentSessions == null ? List.of() : List.copyOf(recentSessions);
        comparableSessionCount = Math.max(0, comparableSessionCount);
        completeness = completeness == null ? DataCompleteness.INSUFFICIENT : completeness;
        qualityFlags = qualityFlags == null || qualityFlags.isEmpty()
                ? Set.of() : Collections.unmodifiableSet(new TreeSet<>(qualityFlags));
    }

    /** 是否有足够可比会话（>= 3）支撑基线/趋势。 */
    public boolean hasSufficientHistory() {
        return completeness != DataCompleteness.INSUFFICIENT && comparableSessionCount >= 3;
    }
}
