package application.analysis;

import intelligence.MetricWindow;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Locale;

/**
 * 深度分析统一时间窗（3.0 规范 §3.5）：7/30/90 天、全部历史、自定义。
 *
 * <p>本类只描述“请求的时间窗”，具体起止由 {@link #resolve(LocalDate)} 按查询当天计算：
 * 同一个时间窗值可以跨天复用，也可以进入缓存键（缓存键另含解析后的起止日期）。</p>
 *
 * <p>规范字符串（用于缓存键/导出/查询参数）：
 * {@code 7D / 30D / 90D / ALL / CUSTOM:2026-01-01:2026-01-31}。</p>
 */
public record AnalysisWindow(Kind kind, LocalDate customStart, LocalDate customEnd) {

    /** 时间窗种类。 */
    public enum Kind {
        /** 最近 7 个日历日（含今天）。 */
        LAST_7_DAYS(7, "7D", "analysis.window.last7d"),
        /** 最近 30 个日历日（含今天）。 */
        LAST_30_DAYS(30, "30D", "analysis.window.last30d"),
        /** 最近 90 个日历日（含今天）。 */
        LAST_90_DAYS(90, "90D", "analysis.window.last90d"),
        /** 全部历史（起点无界，终点为查询当天）。 */
        ALL(0, "ALL", "analysis.window.all"),
        /** 自定义起止日期（含两端）。 */
        CUSTOM(0, "CUSTOM", "analysis.window.custom");

        private final int days;
        private final String spec;
        private final String i18nKey;

        Kind(int days, String spec, String i18nKey) {
            this.days = days;
            this.spec = spec;
            this.i18nKey = i18nKey;
        }

        /** 固定天数（ALL/CUSTOM 为 0）。 */
        public int days() {
            return days;
        }

        /** 规范字符串（7D/30D/90D/ALL/CUSTOM）。 */
        public String spec() {
            return spec;
        }

        /** 建议 i18n 键（UI 层补充文案）。 */
        public String i18nKey() {
            return i18nKey;
        }

        static Kind fromDays(int days) {
            return switch (days) {
                case 7 -> LAST_7_DAYS;
                case 30 -> LAST_30_DAYS;
                case 90 -> LAST_90_DAYS;
                default -> CUSTOM;
            };
        }
    }

    public AnalysisWindow {
        if (kind == null) {
            throw new IllegalArgumentException("时间窗种类不能为空");
        }
        if (kind == Kind.CUSTOM) {
            if (customStart == null || customEnd == null) {
                throw new IllegalArgumentException("自定义时间窗必须同时给出起止日期");
            }
            if (customStart.isAfter(customEnd)) {
                throw new IllegalArgumentException("自定义时间窗开始日期不能晚于结束日期：" + customStart + " > " + customEnd);
            }
        } else {
            if (customStart != null || customEnd != null) {
                throw new IllegalArgumentException("只有自定义时间窗可以携带起止日期");
            }
        }
    }

    /** 最近 7 日。 */
    public static AnalysisWindow last7Days() {
        return new AnalysisWindow(Kind.LAST_7_DAYS, null, null);
    }

    /** 最近 30 日（默认视图窗口）。 */
    public static AnalysisWindow last30Days() {
        return new AnalysisWindow(Kind.LAST_30_DAYS, null, null);
    }

    /** 最近 90 日。 */
    public static AnalysisWindow last90Days() {
        return new AnalysisWindow(Kind.LAST_90_DAYS, null, null);
    }

    /** 全部历史。 */
    public static AnalysisWindow all() {
        return new AnalysisWindow(Kind.ALL, null, null);
    }

    /** 自定义区间（含两端）。 */
    public static AnalysisWindow custom(LocalDate start, LocalDate end) {
        return new AnalysisWindow(Kind.CUSTOM, start, end);
    }

    /** 按固定天数构造：只支持 7/30/90，其余天数用 {@link #custom} 显式给出起止，避免“伪相对窗口”。 */
    public static AnalysisWindow forDays(int days) {
        if (days == 7) {
            return last7Days();
        }
        if (days == 30) {
            return last30Days();
        }
        if (days == 90) {
            return last90Days();
        }
        throw new IllegalArgumentException("仅支持 7/30/90 天预设窗口；其他跨度请用 AnalysisWindow.custom(start,end)：" + days);
    }

    /**
     * 解析时间窗：接受 7/30/90、7D/30D/90D、ALL、ALL_HISTORY、全部历史、
     * CUSTOM:start:end 或 start..end（ISO 日期）。
     *
     * @throws IllegalArgumentException 无法解析或日期非法时抛出
     */
    public static AnalysisWindow parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("时间窗不能为空；可用值：7D/30D/90D/ALL/CUSTOM:start:end");
        }
        String text = raw.trim();
        String upper = text.toUpperCase(Locale.ROOT);
        switch (upper) {
            case "7", "7D", "7天", "LAST_7", "LAST_7_DAYS", "LAST7DAYS":
                return last7Days();
            case "30", "30D", "30天", "LAST_30", "LAST_30_DAYS", "LAST30DAYS":
                return last30Days();
            case "90", "90D", "90天", "LAST_90", "LAST_90_DAYS", "LAST90DAYS":
                return last90Days();
            case "ALL", "ALL_HISTORY", "全部", "全部历史":
                return all();
            default:
                return parseCustom(text, upper);
        }
    }

    private static AnalysisWindow parseCustom(String text, String upper) {
        String body = null;
        if (upper.startsWith("CUSTOM:")) {
            body = text.substring("CUSTOM:".length());
        } else if (upper.startsWith("CUSTOM ")) {
            body = text.substring("CUSTOM ".length());
        } else if (text.contains("..")) {
            body = text;
        }
        if (body == null) {
            throw new IllegalArgumentException("无法解析时间窗：" + text + "；可用值：7D/30D/90D/ALL/CUSTOM:start:end");
        }
        String startText;
        String endText;
        if (body.contains("..")) {
            int index = body.indexOf("..");
            startText = body.substring(0, index).trim();
            endText = body.substring(index + 2).trim();
        } else if (body.contains(":")) {
            String[] parts = body.split(":", -1);
            if (parts.length != 2) {
                throw new IllegalArgumentException("自定义时间窗格式应为 CUSTOM:start:end：" + text);
            }
            startText = parts[0].trim();
            endText = parts[1].trim();
        } else {
            throw new IllegalArgumentException("自定义时间窗格式应为 CUSTOM:start:end：" + text);
        }
        try {
            return custom(LocalDate.parse(startText), LocalDate.parse(endText));
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("自定义时间窗日期必须是 ISO yyyy-MM-dd：" + text, e);
        }
    }

    /** 规范字符串（缓存键/导出用）。 */
    public String spec() {
        if (kind == Kind.CUSTOM) {
            return "CUSTOM:" + customStart + ":" + customEnd;
        }
        return kind.spec();
    }

    /** 建议 i18n 键（UI 层补充文案）。 */
    public String i18nKey() {
        return kind.i18nKey();
    }

    /** 按查询当天解析为具体起止日期；ALL 的起点为 null（无界）。 */
    public Resolved resolve(LocalDate today) {
        if (today == null) {
            throw new IllegalArgumentException("解析时间窗需要查询当天日期");
        }
        return switch (kind) {
            case LAST_7_DAYS -> new Resolved(kind, spec(), today.minusDays(6), today, false);
            case LAST_30_DAYS -> new Resolved(kind, spec(), today.minusDays(29), today, false);
            case LAST_90_DAYS -> new Resolved(kind, spec(), today.minusDays(89), today, false);
            case ALL -> new Resolved(kind, spec(), null, today, true);
            case CUSTOM -> new Resolved(kind, spec(), customStart, customEnd, false);
        };
    }

    @Override
    public String toString() {
        return spec();
    }

    /**
     * 解析后的具体时间窗：start 可空表示无下界；end 为含端日期。
     *
     * <p>所有 view builder 只通过本类型判断“某天是否在窗口内”，避免每个视图各自处理相对窗口。</p>
     */
    public record Resolved(Kind kind, String spec, LocalDate start, LocalDate end, boolean allHistory) {

        public Resolved {
            if (kind == null || spec == null || spec.isBlank()) {
                throw new IllegalArgumentException("解析后的时间窗缺少 kind/spec");
            }
            if (end == null) {
                throw new IllegalArgumentException("解析后的时间窗必须有结束日期");
            }
            if (start != null && start.isAfter(end)) {
                throw new IllegalArgumentException("解析后的时间窗开始日期晚于结束日期");
            }
        }

        /** 日期是否在窗口内（含两端；start 为 null 表示无下界）。 */
        public boolean contains(LocalDate date) {
            if (date == null) {
                return false;
            }
            if (start != null && date.isBefore(start)) {
                return false;
            }
            return !date.isAfter(end);
        }

        /** 窗口起始（null 时返回 fallback）。 */
        public LocalDate startOr(LocalDate fallback) {
            return start == null ? fallback : start;
        }

        /** 窗口日历天数（含两端；ALL 时按实际数据边界，调用方需传实际起点）。 */
        public long days(LocalDate actualStart) {
            LocalDate effective = start == null ? actualStart : start;
            return effective == null ? 0 : java.time.temporal.ChronoUnit.DAYS.between(effective, end) + 1;
        }

        /** 转成 M2 的 MetricWindow（只用于复用 MetricService/FeatureService 的计算口径）。 */
        public MetricWindow metricWindow() {
            return new MetricWindow(MetricWindow.RANGE, start, end);
        }

        /** 人类可读口径（中文；仅用于解释/导出，不参与计算）。 */
        public String label() {
            return switch (kind) {
                case LAST_7_DAYS -> "最近 7 天（" + start + " 至 " + end + "）";
                case LAST_30_DAYS -> "最近 30 天（" + start + " 至 " + end + "）";
                case LAST_90_DAYS -> "最近 90 天（" + start + " 至 " + end + "）";
                case ALL -> "全部历史（截至 " + end + "）";
                case CUSTOM -> "自定义（" + start + " 至 " + end + "）";
            };
        }
    }
}
