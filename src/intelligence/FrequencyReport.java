package intelligence;

import model.MuscleGroup;

import java.time.LocalDate;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 训练频率（ALG-01）：肌群有有效工作组（直接或间接）的不同本地日期数；同一天多次训练只计 1。
 *
 * <p>窗口口径（rolling 7d / natural week / 自定义区间）由 {@link MetricWindow#kind()} 标明，
 * 每个肌群的 Metric.sourceIds 保存实际计入的日期（date:yyyy-mm-dd），便于追溯。
 */
public record FrequencyReport(MetricWindow window, FrequencyBasis basis, Metric trainingDays,
                              Map<MuscleGroup, Metric> muscleFrequency) {

    public FrequencyReport {
        muscleFrequency = muscleFrequency == null
                ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(muscleFrequency));
    }

    /** 某肌群在窗口内的不同训练日期数；无数据返回 0（配合完整度阅读）。 */
    public int daysFor(MuscleGroup muscle) {
        Metric metric = muscleFrequency.get(muscle);
        return metric == null || metric.value() == null ? 0 : (int) Math.round(metric.value());
    }

    /** 某肌群实际计入的日期（从 Metric.sourceIds 还原）。 */
    public java.util.List<LocalDate> datesFor(MuscleGroup muscle) {
        Metric metric = muscleFrequency.get(muscle);
        if (metric == null) {
            return java.util.List.of();
        }
        java.util.List<LocalDate> dates = new java.util.ArrayList<>();
        for (String sourceId : metric.sourceIds()) {
            if (sourceId != null && sourceId.startsWith("date:")) {
                try {
                    dates.add(LocalDate.parse(sourceId.substring("date:".length())));
                } catch (RuntimeException ignored) {
                    // 非日期来源 id 忽略，不影响频率值
                }
            }
        }
        return java.util.List.copyOf(dates);
    }
}
