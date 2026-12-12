package agent.understanding;

import java.util.Optional;

/**
 * 时间语义的完整理解结果：类型 + 可选区间 + 歧义标记。
 *
 * <p>EVENT 类型刻意不携带固定区间：`上次训练` 是事件，不是"最近 7 天"；
 * 由调用方用足够宽的回看窗口 + limit 取最近记录，且受授权范围约束。</p>
 */
public record TimeIntent(QueryType type, Optional<TimeRange> range, boolean ambiguous, String note) {

    public TimeIntent {
        type = type == null ? QueryType.UNKNOWN : type;
        range = range == null ? Optional.empty() : range;
        note = note == null ? "" : note.trim();
    }

    public static TimeIntent unknown(boolean ambiguous, String note) {
        return new TimeIntent(QueryType.UNKNOWN, Optional.empty(), ambiguous, note);
    }

    public static TimeIntent event(String note) {
        return new TimeIntent(QueryType.EVENT, Optional.empty(), false, note);
    }

    public boolean hasRange() {
        return range.isPresent();
    }
}
