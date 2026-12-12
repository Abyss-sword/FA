package agent.understanding;

import java.time.LocalDate;
import java.util.Objects;

/**
 * 解析后的时间区间（闭区间，from/to 均非空）。
 *
 * <p>时间语义独立于业务调用：解析器只负责把用户说法变成确定日期区间，是否使用、
 * 如何使用由调用方决定；无法识别时返回 {@link java.util.Optional#empty()}，不猜。</p>
 *
 * @param from       起始日期（含）
 * @param to         结束日期（含）
 * @param kind       语义类别，便于调用方区分"滚动窗口/自然周/自然月"
 * @param sourceText 命中的原始说法（审计与测试用）
 */
public record TimeRange(LocalDate from, LocalDate to, Kind kind, String sourceText) {

    /** 时间语义类别。 */
    public enum Kind {
        /** 今天。 */
        TODAY,
        /** 昨天/前天等单日。 */
        YESTERDAY,
        /** 滚动 N 天。 */
        DAYS,
        /** 自然周（周一为起点）。 */
        WEEKS,
        /** 滚动 N 个月（按 30 天折算）。 */
        MONTHS,
        /** 上一个自然周。 */
        LAST_WEEK,
        /** 上一个自然月。 */
        LAST_MONTH,
        /** 上一个自然年。 */
        LAST_YEAR,
        /** N 到 M 个月前的固定回看窗口。 */
        MONTHS_AGO,
        /** 明确日期（ISO 或中文月日）。 */
        SINGLE_DATE,
        /** 未来窗口（下周/未来 N 天）。 */
        FUTURE
    }

    public TimeRange {
        Objects.requireNonNull(from, "from 不能为空");
        Objects.requireNonNull(to, "to 不能为空");
        if (from.isAfter(to)) {
            throw new IllegalArgumentException("时间区间起点不能晚于终点");
        }
        kind = kind == null ? Kind.DAYS : kind;
        sourceText = sourceText == null ? "" : sourceText.trim();
    }

    /** 闭区间天数。 */
    public int daysInclusive() {
        return (int) (to.toEpochDay() - from.toEpochDay()) + 1;
    }

    public boolean contains(LocalDate date) {
        return date != null && !date.isBefore(from) && !date.isAfter(to);
    }
}
