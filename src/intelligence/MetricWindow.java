package intelligence;

import util.SimpleJson;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.TemporalAdjusters;
import java.util.Map;

/**
 * 指标窗口：把统计口径（全部历史/区间/滚动7日/自然周/单次）随指标一起输出，避免 UI 自行猜测。
 *
 * <p>start/end 可空：空表示该侧无界；自然周按 ISO 周一至周日；滚动窗口按本地日历日计算。
 */
public record MetricWindow(String kind, LocalDate start, LocalDate end) {

    public static final String ALL_HISTORY = "ALL_HISTORY";
    public static final String UNBOUNDED = "UNBOUNDED";
    public static final String RANGE = "RANGE";
    public static final String ROLLING_7D = "ROLLING_7D";
    public static final String NATURAL_WEEK = "NATURAL_WEEK";
    public static final String SESSION = "SESSION";

    public MetricWindow {
        kind = (kind == null || kind.isBlank()) ? ALL_HISTORY : kind.trim();
        if (start != null && end != null && start.isAfter(end)) {
            LocalDate swap = start;
            start = end;
            end = swap;
        }
    }

    public static MetricWindow allHistory() {
        return new MetricWindow(ALL_HISTORY, null, null);
    }

    /** 历史合计但未给具体边界（如 e1RM 全历史最好值）。 */
    public static MetricWindow unbounded() {
        return new MetricWindow(UNBOUNDED, null, null);
    }

    public static MetricWindow range(LocalDate start, LocalDate end) {
        return new MetricWindow(RANGE, start, end);
    }

    /** 以 end 为终点、含 end 的 7 个日历日。 */
    public static MetricWindow rolling7d(LocalDate end) {
        LocalDate reference = end == null ? LocalDate.now() : end;
        return new MetricWindow(ROLLING_7D, reference.minusDays(6), reference);
    }

    /** 任意天数的滚动窗口；7 日使用标准 kind ROLLING_7D。 */
    public static MetricWindow rollingDays(LocalDate end, int days) {
        int effective = Math.max(1, days);
        LocalDate reference = end == null ? LocalDate.now() : end;
        String kind = effective == 7 ? ROLLING_7D : "ROLLING_" + effective + "D";
        return new MetricWindow(kind, reference.minusDays(effective - 1), reference);
    }

    /** 包含 day 的 ISO 自然周（周一至周日）。 */
    public static MetricWindow naturalWeek(LocalDate day) {
        LocalDate reference = day == null ? LocalDate.now() : day;
        LocalDate monday = reference.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        return new MetricWindow(NATURAL_WEEK, monday, monday.plusDays(6));
    }

    public static MetricWindow session(LocalDate date) {
        return new MetricWindow(SESSION, date, date);
    }

    /** 日期是否落在窗口内；无界侧不限制。 */
    public boolean contains(LocalDate date) {
        if (date == null) {
            return false;
        }
        if (start != null && date.isBefore(start)) {
            return false;
        }
        return end == null || !date.isAfter(end);
    }

    /** 是否是全部历史口径。 */
    public boolean isAllHistory() {
        return ALL_HISTORY.equals(kind) || UNBOUNDED.equals(kind);
    }

    /** 人类可读口径（中文；仅用于解释/证据，不参与计算）。 */
    public String label() {
        String rangeText = start == null && end == null ? "" : (start == null ? ".." + end : end == null ? start + ".." : start + " 至 " + end);
        return switch (kind) {
            case ALL_HISTORY -> "全部历史";
            case UNBOUNDED -> "历史合计";
            case SESSION -> rangeText + " 单次训练";
            case ROLLING_7D -> rangeText + "（滚动7日）";
            case NATURAL_WEEK -> rangeText + "（自然周）";
            case RANGE -> rangeText;
            default -> rollingLabel(rangeText);
        };
    }

    private String rollingLabel(String rangeText) {
        if (kind.startsWith("ROLLING_") && kind.endsWith("D")) {
            String days = kind.substring("ROLLING_".length(), kind.length() - 1);
            if (!days.isEmpty()) {
                return rangeText + "（滚动" + days + "日）";
            }
        }
        return rangeText.isEmpty() ? kind : kind + " " + rangeText;
    }

    /** 序列化为 JSON 对象。 */
    public String toJson() {
        return JsonText.object()
                .string("kind", kind)
                .string("start", start == null ? null : start.toString())
                .string("end", end == null ? null : end.toString())
                .string("label", label())
                .build();
    }

    /** 从 JSON（对象或纯字符串 kind）还原；null 返回 null。 */
    public static MetricWindow fromJson(Object raw) {
        if (raw == null) {
            return null;
        }
        if (raw instanceof String text) {
            return new MetricWindow(text, null, null);
        }
        Map<String, Object> map = SimpleJson.asObject(raw);
        return new MetricWindow(SimpleJson.string(map, "kind"),
                parseDate(SimpleJson.string(map, "start")),
                parseDate(SimpleJson.string(map, "end")));
    }

    private static LocalDate parseDate(String text) {
        if (text == null || text.isBlank() || "null".equalsIgnoreCase(text)) {
            return null;
        }
        try {
            return LocalDate.parse(text.trim());
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }
}
