package intelligence;

import java.time.LocalDate;

/**
 * 频率统计口径：滚动 7 日或自然周；口径必须随指标一起输出（MetricWindow.kind）。
 */
public enum FrequencyBasis {
    /** 以参考日为终点、向前 7 个日历日（含参考日）。 */
    ROLLING_7D("滚动7日"),
    /** ISO 自然周（周一至周日）。 */
    NATURAL_WEEK("自然周");

    private final String description;

    FrequencyBasis(String description) {
        this.description = description;
    }

    public String getDescription() {
        return description;
    }

    /** 以参考日生成对应窗口。 */
    public MetricWindow windowAt(LocalDate referenceDate) {
        LocalDate reference = referenceDate == null ? LocalDate.now() : referenceDate;
        return this == ROLLING_7D ? MetricWindow.rolling7d(reference) : MetricWindow.naturalWeek(reference);
    }
}
