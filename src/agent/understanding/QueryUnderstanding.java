package agent.understanding;

import model.TrainingPlan;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * 一句话的结构化理解结果：意图集合 + 时间语义 + 目标动作 + 歧义/备注。
 *
 * <p>语义理解与执行解耦：这里只给出"用户说了什么"，不调用工具、不写数据。</p>
 */
public record QueryUnderstanding(Set<Intent> intents, QueryType queryType,
                                 Optional<TimeRange> timeRange, boolean ambiguous,
                                 String exerciseName, List<String> notes) {

    public QueryUnderstanding {
        intents = intents == null ? Set.of() : Set.copyOf(intents);
        queryType = queryType == null ? QueryType.UNKNOWN : queryType;
        timeRange = timeRange == null ? Optional.empty() : timeRange;
        exerciseName = exerciseName == null || exerciseName.isBlank() ? null : exerciseName.trim();
        notes = notes == null ? List.of() : List.copyOf(notes);
    }

    public boolean has(Intent intent) {
        return intent != null && intents.contains(intent);
    }

    /** 解析用户消息；{@code today} 为 null 时使用当前日期。 */
    public static QueryUnderstanding analyze(String message, TrainingPlan plan, LocalDate today) {
        String text = message == null ? "" : message;
        LocalDate reference = today == null ? LocalDate.now() : today;
        TimeIntent time = TimeIntentParser.parse(text, reference);
        List<String> notes = new java.util.ArrayList<>();
        if (!time.note().isBlank()) {
            notes.add(time.note());
        }
        if (time.type() == QueryType.UNKNOWN && time.ambiguous()) {
            notes.add("语义歧义：不生成日期参数");
        }
        return new QueryUnderstanding(IntentClassifier.classify(text), time.type(), time.range(),
                time.ambiguous(), ExerciseEntityExtractor.extract(plan, text), notes);
    }

    /** 时间区间天数；只有明确的区间/比较区间才返回，事件与未知返回 fallback。 */
    public int windowDaysOrDefault(int fallback) {
        if ((queryType == QueryType.INTERVAL || queryType == QueryType.COMPARISON)
                && timeRange.isPresent()) {
            int days = timeRange.get().daysInclusive();
            return days > 0 ? days : fallback;
        }
        return fallback;
    }

    /** 是否带有可用于构造日期参数的明确区间。 */
    public boolean hasDateRange() {
        return (queryType == QueryType.INTERVAL || queryType == QueryType.COMPARISON)
                && timeRange.isPresent();
    }
}
