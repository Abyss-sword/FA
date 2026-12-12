package agent.understanding;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 中文（含少量英文）时间说法解析器：把"最近 14 天""四到六个月前""上个月"等说法
 * 解析成确定的闭区间 {@link TimeRange}；无法识别时返回 empty，绝不猜测。
 *
 * <p>约定：</p>
 * <ul>
 *   <li>"最近 N 天"为滚动窗口 [today-N+1, today]；"最近 N 周"按 7N 天、"最近 N 个月"按 30N 天折算。</li>
 *   <li>"本周/这周"为自然周（周一起）；"上周"为上一个自然周。</li>
 *   <li>"上个月/去年"为上一个自然月/自然年；"N 个月前"指 N 个月前的那个自然月。</li>
 *   <li>"四到六个月前"固定映射为 [today-180, today-120]，与历史行为兼容。</li>
 *   <li>"未来/接下来/下周"解析为未来窗口；调用方按需忽略。</li>
 * </ul>
 */
public final class TimeExpressionParser {

    private static final Pattern MONTHS_RANGE_AGO = Pattern.compile(
            "(\\d+|[一二两三四五六七八九十]+)\\s*(?:到|至|-|~)\\s*(\\d+|[一二两三四五六七八九十]+)\\s*个?月前");
    private static final Pattern MONTH_AGO = Pattern.compile(
            "(?:最近|近|过去)?\\s*(\\d+|[一二两三四五六七八九十]+)\\s*个?月前");
    private static final Pattern FUTURE_DAYS = Pattern.compile(
            "(?:未来|接下来|之后|以后)\\s*(\\d+|[一二两三四五六七八九十]+|几)\\s*天");
    private static final Pattern FUTURE_WEEKS = Pattern.compile(
            "(?:未来|接下来|之后|以后)\\s*(\\d+|[一二两三四五六七八九十]+)?\\s*(?:周|个?星期)");
    private static final Pattern RECENT_DAYS = Pattern.compile(
            "(?:最近|近|过去|这)\\s*(\\d+|[一二两三四五六七八九十]+)\\s*天"
                    + "|(\\d+|[一二两三四五六七八九十]+)\\s*天(?:以内|之内|内)"
                    + "|last\\s*(\\d+)\\s*days|past\\s*(\\d+)\\s*days");
    private static final Pattern RECENT_WEEKS = Pattern.compile(
            "(?:最近|近|过去)\\s*(\\d+|[一二两三四五六七八九十]+)\\s*(?:周|个?星期)"
                    + "|(\\d+|[一二两三四五六七八九十]+)\\s*周(?:内|以内)?"
                    + "|last\\s*(\\d+)\\s*weeks");
    private static final Pattern RECENT_MONTHS = Pattern.compile(
            "(?:最近|近|过去|这)\\s*(\\d+|[一二两三四五六七八九十]+)\\s*个月"
                    + "|last\\s*(\\d+)\\s*months");
    private static final Pattern ISO_DATE = Pattern.compile("(\\d{4})-(\\d{1,2})-(\\d{1,2})");
    private static final Pattern CN_DATE = Pattern.compile(
            "(?<!\\d)(\\d{1,2})\\s*月\\s*(\\d{1,2})\\s*[日号]");

    private TimeExpressionParser() {
    }

    /** 解析一段用户说法；无法识别返回 empty。 */
    public static Optional<TimeRange> parse(String text, LocalDate today) {
        if (text == null || text.isBlank() || today == null) {
            return Optional.empty();
        }
        String raw = text.trim();
        String lower = raw.toLowerCase(Locale.ROOT);

        Optional<TimeRange> monthsAgo = parseMonthsAgo(raw, today);
        if (monthsAgo.isPresent()) {
            return monthsAgo;
        }
        Optional<TimeRange> future = parseFuture(raw, lower, today);
        if (future.isPresent()) {
            return future;
        }
        if (lower.contains("今天") || lower.contains("今日") || lower.contains("today")) {
            return of(today, today, TimeRange.Kind.TODAY, "今天");
        }
        if (lower.contains("昨天") || lower.contains("昨日") || lower.contains("yesterday")) {
            return of(today.minusDays(1), today.minusDays(1), TimeRange.Kind.YESTERDAY, "昨天");
        }
        if (lower.contains("前天")) {
            return of(today.minusDays(2), today.minusDays(2), TimeRange.Kind.YESTERDAY, "前天");
        }
        Matcher days = RECENT_DAYS.matcher(raw);
        if (days.find()) {
            int n = firstNumber(days);
            if (n > 0) {
                return of(today.minusDays(n - 1L), today, TimeRange.Kind.DAYS, "最近 " + n + " 天");
            }
        }
        if (containsAny(lower, "本周", "这周", "这一周", "这个星期", "this week")) {
            LocalDate monday = today.with(DayOfWeek.MONDAY);
            return of(monday, today, TimeRange.Kind.WEEKS, "本周");
        }
        if (containsAny(lower, "上周", "上星期", "上个星期", "last week")) {
            LocalDate lastMonday = today.with(DayOfWeek.MONDAY).minusWeeks(1);
            return of(lastMonday, lastMonday.plusDays(6), TimeRange.Kind.LAST_WEEK, "上周");
        }
        Matcher weeks = RECENT_WEEKS.matcher(raw);
        if (weeks.find()) {
            int n = firstNumber(weeks);
            if (n > 0) {
                return of(today.minusDays(7L * n - 1L), today, TimeRange.Kind.WEEKS, "最近 " + n + " 周");
            }
        }
        if (containsAny(lower, "上个月", "上月", "last month")) {
            LocalDate base = today.minusMonths(1);
            return of(base.withDayOfMonth(1), base.withDayOfMonth(base.lengthOfMonth()),
                    TimeRange.Kind.LAST_MONTH, "上个月");
        }
        Matcher months = RECENT_MONTHS.matcher(raw);
        if (months.find()) {
            int n = firstNumber(months);
            if (n > 0) {
                return of(today.minusDays(30L * n - 1L), today, TimeRange.Kind.MONTHS, "最近 " + n + " 个月");
            }
        }
        if (containsAny(lower, "去年", "last year")) {
            int year = today.getYear() - 1;
            return of(LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31),
                    TimeRange.Kind.LAST_YEAR, "去年");
        }
        if (containsAny(lower, "最近一次", "上次", "上一次", "最近一回", "last time")) {
            return of(today.minusDays(6), today, TimeRange.Kind.DAYS, "最近一次（近 7 天）");
        }
        Matcher iso = ISO_DATE.matcher(raw);
        if (iso.find()) {
            try {
                LocalDate date = LocalDate.of(Integer.parseInt(iso.group(1)),
                        Integer.parseInt(iso.group(2)), Integer.parseInt(iso.group(3)));
                return of(date, date, TimeRange.Kind.SINGLE_DATE, iso.group());
            } catch (DateTimeParseException | NumberFormatException invalid) {
                return Optional.empty();
            }
        }
        Matcher cn = CN_DATE.matcher(raw);
        if (cn.find()) {
            try {
                LocalDate date = LocalDate.of(today.getYear(),
                        Integer.parseInt(cn.group(1)), Integer.parseInt(cn.group(2)));
                return of(date, date, TimeRange.Kind.SINGLE_DATE, cn.group());
            } catch (DateTimeParseException | NumberFormatException invalid) {
                return Optional.empty();
            }
        }
        return Optional.empty();
    }

    private static Optional<TimeRange> parseMonthsAgo(String raw, LocalDate today) {
        Matcher range = MONTHS_RANGE_AGO.matcher(raw);
        if (range.find()) {
            int low = chineseNumber(range.group(1));
            int high = chineseNumber(range.group(2));
            if (low > 0 && high >= low) {
                return of(today.minusDays(high * 30L), today.minusDays(low * 30L),
                        TimeRange.Kind.MONTHS_AGO, range.group());
            }
        }
        Matcher single = MONTH_AGO.matcher(raw);
        if (single.find()) {
            int n = chineseNumber(single.group(1));
            if (n > 0) {
                LocalDate base = today.minusMonths(n);
                return of(base.withDayOfMonth(1), base.withDayOfMonth(base.lengthOfMonth()),
                        TimeRange.Kind.LAST_MONTH, single.group());
            }
        }
        return Optional.empty();
    }

    private static Optional<TimeRange> parseFuture(String raw, String lower, LocalDate today) {
        if (containsAny(lower, "下周", "下个星期")) {
            LocalDate nextMonday = today.with(DayOfWeek.MONDAY).plusWeeks(1);
            return of(nextMonday, nextMonday.plusDays(6), TimeRange.Kind.FUTURE, "下周");
        }
        Matcher days = FUTURE_DAYS.matcher(raw);
        if (days.find()) {
            int n = chineseNumber(days.group(1));
            if (n > 0) {
                return of(today.plusDays(1), today.plusDays(n), TimeRange.Kind.FUTURE, days.group());
            }
        }
        Matcher weeks = FUTURE_WEEKS.matcher(raw);
        if (weeks.find()) {
            int n = weeks.group(1) == null ? 1 : chineseNumber(weeks.group(1));
            if (n > 0) {
                return of(today.plusDays(1), today.plusDays(7L * n), TimeRange.Kind.FUTURE, weeks.group());
            }
        }
        if (containsAny(lower, "接下来几天", "未来几天", "这几天")) {
            return of(today.plusDays(1), today.plusDays(7), TimeRange.Kind.FUTURE, "接下来几天");
        }
        return Optional.empty();
    }

    private static int firstNumber(Matcher matcher) {
        for (int i = 1; i <= matcher.groupCount(); i++) {
            String value = matcher.group(i);
            if (value != null && !value.isBlank()) {
                return chineseNumber(value);
            }
        }
        return -1;
    }

    /** 支持阿拉伯数字与 1–99 的常见中文数字；不认识返回 -1。 */
    static int chineseNumber(String raw) {
        if (raw == null || raw.isBlank()) {
            return -1;
        }
        String value = raw.trim();
        if (value.matches("\\d+")) {
            try {
                return Integer.parseInt(value);
            } catch (NumberFormatException invalid) {
                return -1;
            }
        }
        if ("几".equals(value)) {
            return 3;
        }
        int ten = value.indexOf('十');
        if (ten < 0) {
            return digit(value);
        }
        int high = ten == 0 ? 1 : digit(value.substring(0, ten));
        String tail = value.substring(ten + 1);
        int low = tail.isEmpty() ? 0 : digit(tail);
        if (high < 0 || low < 0) {
            return -1;
        }
        return high * 10 + low;
    }

    private static int digit(String value) {
        return switch (value) {
            case "一" -> 1;
            case "二", "两" -> 2;
            case "三" -> 3;
            case "四" -> 4;
            case "五" -> 5;
            case "六" -> 6;
            case "七" -> 7;
            case "八" -> 8;
            case "九" -> 9;
            case "零" -> 0;
            default -> -1;
        };
    }

    private static boolean containsAny(String text, String... patterns) {
        for (String pattern : patterns) {
            if (text.contains(pattern)) {
                return true;
            }
        }
        return false;
    }

    private static Optional<TimeRange> of(LocalDate from, LocalDate to, TimeRange.Kind kind, String source) {
        return Optional.of(new TimeRange(from, to, kind, source));
    }
}
