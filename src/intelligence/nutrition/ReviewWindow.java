package intelligence.nutrition;

import intelligence.JsonText;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.Objects;

/**
 * 周报窗口：口径 + 起止本地日期 + 时区。
 *
 * <p>时区只用于把 Instant 换算成本地日期；窗口本身以用户本地日历日为准，
 * 保证“自然周/滚动 7 日”的边界与用户感知一致。</p>
 *
 * @param basis  统计口径
 * @param start  窗口首日（含）
 * @param end    窗口末日（含）
 * @param zoneId 用户时区
 * @param label  口径标签（人类可读）
 */
public record ReviewWindow(ReviewBasis basis, LocalDate start, LocalDate end, ZoneId zoneId, String label) {

    /** 窗口固定长度（天）。 */
    public static final int LENGTH_DAYS = NutritionAlgorithmVersion.REVIEW_WINDOW_DAYS;

    public ReviewWindow {
        if (basis == null) {
            throw new IllegalArgumentException("周报口径不能为空");
        }
        if (start == null || end == null) {
            throw new IllegalArgumentException("周报窗口起止日期不能为空");
        }
        if (start.isAfter(end)) {
            throw new IllegalArgumentException("周报窗口起始日期不能晚于结束日期");
        }
        zoneId = zoneId == null ? ZoneId.systemDefault() : zoneId;
        label = label == null || label.isBlank() ? defaultLabel(basis, start, end) : label.trim();
    }

    /** 按本地日期解析窗口。 */
    public static ReviewWindow resolve(ReviewBasis basis, LocalDate referenceDate, ZoneId zoneId) {
        if (referenceDate == null) {
            throw new IllegalArgumentException("周报参考日不能为空");
        }
        ZoneId zone = zoneId == null ? ZoneId.systemDefault() : zoneId;
        return switch (basis) {
            case NATURAL_WEEK -> {
                LocalDate monday = referenceDate.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
                yield new ReviewWindow(basis, monday, monday.plusDays(LENGTH_DAYS - 1L), zone,
                        defaultLabel(basis, monday, monday.plusDays(LENGTH_DAYS - 1L)));
            }
            case ROLLING_7D -> {
                LocalDate start = referenceDate.minusDays(LENGTH_DAYS - 1L);
                yield new ReviewWindow(basis, start, referenceDate, zone,
                        defaultLabel(basis, start, referenceDate));
            }
        };
    }

    /** 按时刻 + 时区解析窗口（先把 Instant 换算成用户本地日期）。 */
    public static ReviewWindow resolveInstant(ReviewBasis basis, Instant referenceInstant, ZoneId zoneId) {
        Objects.requireNonNull(referenceInstant, "周报参考时刻不能为空");
        ZoneId zone = zoneId == null ? ZoneId.systemDefault() : zoneId;
        return resolve(basis, referenceInstant.atZone(zone).toLocalDate(), zone);
    }

    /** 窗口天数。 */
    public int days() {
        return (int) ChronoUnit.DAYS.between(start, end) + 1;
    }

    /** 日期是否落在窗口内（含边界）。 */
    public boolean contains(LocalDate date) {
        return date != null && !date.isBefore(start) && !date.isAfter(end);
    }

    /** 序列化为 JSON。 */
    public String toJson() {
        return JsonText.object()
                .string("basis", basis.name())
                .string("start", start.toString())
                .string("end", end.toString())
                .string("zoneId", zoneId.getId())
                .string("label", label)
                .build();
    }

    private static String defaultLabel(ReviewBasis basis, LocalDate start, LocalDate end) {
        return basis == ReviewBasis.NATURAL_WEEK
                ? "自然周 " + start + " 至 " + end
                : "滚动7日 " + start + " 至 " + end;
    }
}
