package agent.understanding;

import java.time.LocalDate;
import java.util.Locale;
import java.util.Optional;

/** 区分时间区间/事件/比较/未知；未知或歧义不会被强行转成日期参数。 */
public final class TimeIntentParser {

    private TimeIntentParser() {
    }

    public static TimeIntent parse(String text, LocalDate today) {
        if (text == null || text.isBlank() || today == null) {
            return TimeIntent.unknown(false, "");
        }
        String raw = text.trim();
        String lower = raw.toLowerCase(Locale.ROOT);

        if (isComparison(lower)) {
            Optional<TimeRange> range = TimeExpressionParser.parse(raw, today);
            return new TimeIntent(QueryType.COMPARISON, range, !range.isPresent(),
                    range.isPresent() ? "比较查询，当前区间：" + range.get().sourceText()
                            : "比较查询，但未识别对比区间");
        }
        if (isEvent(lower)) {
            return TimeIntent.event("事件查询：不限制为固定窗口");
        }
        Optional<TimeRange> range = TimeExpressionParser.parse(raw, today);
        if (range.isPresent()) {
            return new TimeIntent(QueryType.INTERVAL, range, false, range.get().sourceText());
        }
        if (isAmbiguous(lower)) {
            return TimeIntent.unknown(true, "时间说法歧义，未生成日期参数");
        }
        return TimeIntent.unknown(false, "");
    }

    private static boolean isComparison(String lower) {
        for (String token : new String[]{"比上周", "比上月", "比去年", "比之前", "相比", "对比",
                "多了", "少了", "差异", "涨幅", "降幅", "versus", " vs "}) {
            if (lower.contains(token)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isEvent(String lower) {
        for (String token : new String[]{"上次", "上一次", "最近一次", "最近一回", "last time", "latest"}) {
            if (lower.contains(token)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isAmbiguous(String lower) {
        for (String token : new String[]{"最近", "近期", "之前", "前阵子", "前段时间", "这两天", "最近这段"}) {
            if (lower.contains(token)) {
                return true;
            }
        }
        return false;
    }
}
