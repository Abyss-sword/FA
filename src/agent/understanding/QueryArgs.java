package agent.understanding;

import intelligence.JsonText;
import util.SimpleJson;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 统一的工具参数构造与合并：所有运行时用同一套时间语义，不再各自硬编码窗口。
 *
 * <p>未知/歧义时不生成日期参数；事件查询用授权允许的最早日期作为回看下界 + limit=1；
 * 比较查询返回"上一对比窗口 + 当前窗口"的合并范围，调用方可按日期拆分。</p>
 *
 * <p>{@link #merge} 只覆盖时间键，保留模型合法的 limit/planName/metric 等筛选条件。</p>
 */
public final class QueryArgs {

    /** 一个比较查询的两个窗口。 */
    public record ComparisonWindows(TimeRange current, TimeRange previous) {
    }

    private QueryArgs() {
    }

    public static String trainingHistory(QueryUnderstanding q, LocalDate today) {
        return trainingHistory(q, today, null);
    }

    public static String trainingHistory(QueryUnderstanding q, LocalDate today,
                                         LocalDate earliestAllowed) {
        LocalDate reference = today == null ? LocalDate.now() : today;
        if (q != null && q.queryType() == QueryType.EVENT) {
            LocalDate from = earliestAllowed != null ? earliestAllowed : reference.minusDays(180);
            return JsonText.object().string("from", from.toString())
                    .string("to", reference.toString()).number("limit", 1).build();
        }
        if (q != null && q.hasDateRange()) {
            TimeRange range = q.timeRange().get();
            if (q.queryType() == QueryType.COMPARISON) {
                ComparisonWindows windows = comparisonWindows(q);
                if (windows != null) {
                    return JsonText.object().string("from", windows.previous().from().toString())
                            .string("to", range.to().toString()).number("limit", 50).build();
                }
            }
            return JsonText.object().string("from", range.from().toString())
                    .string("to", range.to().toString()).build();
        }
        return JsonText.object().number("limit", 20).build();
    }

    public static String diet(QueryUnderstanding q, LocalDate today) {
        return rangeArgs(q, true);
    }

    public static String body(QueryUnderstanding q, LocalDate today) {
        return rangeArgs(q, false);
    }

    private static String rangeArgs(QueryUnderstanding q, boolean diet) {
        if (q == null || !q.hasDateRange()) {
            return "{}";
        }
        TimeRange range = q.timeRange().get();
        if (q.queryType() == QueryType.COMPARISON) {
            ComparisonWindows windows = comparisonWindows(q);
            if (windows != null) {
                return JsonText.object().string("from", windows.previous().from().toString())
                        .string("to", range.to().toString()).build();
            }
        }
        return JsonText.object().string("from", range.from().toString())
                .string("to", range.to().toString()).build();
    }

    /** 比较窗口：当前区间 + 等长的前一区间；非比较/无区间返回 null。 */
    public static ComparisonWindows comparisonWindows(QueryUnderstanding q) {
        if (q == null || q.queryType() != QueryType.COMPARISON || !q.hasDateRange()) {
            return null;
        }
        TimeRange current = q.timeRange().get();
        int days = Math.max(1, current.daysInclusive());
        TimeRange previous = new TimeRange(current.from().minusDays(days),
                current.to().minusDays(days), current.kind(), current.sourceText());
        return new ComparisonWindows(current, previous);
    }

    /**
     * 合并 canonical 时间参数与模型原始参数：canonical 的时间键优先，其它合法筛选保留。
     * 只保留工具白名单内的键，避免把无关参数带给工具。
     */
    public static String merge(String tool, String canonicalJson, String originalJson) {
        if (originalJson == null || originalJson.isBlank()) {
            return canonicalJson == null ? "{}" : canonicalJson;
        }
        try {
            Map<String, Object> canonical = SimpleJson.asObject(SimpleJson.parse(
                    canonicalJson == null || canonicalJson.isBlank() ? "{}" : canonicalJson));
            Map<String, Object> original = SimpleJson.asObject(SimpleJson.parse(originalJson));
            Map<String, Object> merged = new LinkedHashMap<>();
            for (String key : allowedKeys(tool)) {
                if (original.containsKey(key)) {
                    merged.put(key, original.get(key));
                }
            }
            merged.putAll(canonical);
            return write(merged);
        } catch (RuntimeException invalid) {
            return canonicalJson == null ? "{}" : canonicalJson;
        }
    }

    private static Set<String> allowedKeys(String tool) {
        if ("training_history".equals(tool)) {
            return Set.of("from", "to", "limit", "planName");
        }
        if ("diet_summary".equals(tool) || "body_metrics".equals(tool)) {
            return Set.of("from", "to");
        }
        return Set.of();
    }

    private static String write(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof String text) {
            return JsonText.quote(text);
        }
        if (value instanceof Number || value instanceof Boolean) {
            return String.valueOf(value);
        }
        if (value instanceof Map<?, ?> map) {
            StringBuilder sb = new StringBuilder("{");
            boolean first = true;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!first) sb.append(',');
                first = false;
                sb.append(JsonText.quote(String.valueOf(entry.getKey()))).append(':')
                        .append(write(entry.getValue()));
            }
            return sb.append('}').toString();
        }
        if (value instanceof List<?> list) {
            List<String> items = new ArrayList<>();
            for (Object item : list) items.add(write(item));
            return "[" + String.join(",", items) + "]";
        }
        return JsonText.quote(String.valueOf(value));
    }

    /** 动作分析窗口：事件/未知用默认 28 天；明确过去区间按区间天数。 */
    public static int analysisWindowDays(QueryUnderstanding q, int fallback) {
        if (q != null && q.hasDateRange()) {
            TimeRange range = q.timeRange().get();
            if (range.kind() != TimeRange.Kind.FUTURE) {
                return Math.max(1, Math.min(365, range.daysInclusive()));
            }
        }
        return fallback;
    }

    /** 供上下文/回答展示的语义摘要；未知明确写未知。 */
    public static String describe(QueryUnderstanding q) {
        if (q == null) {
            return "未知";
        }
        String type = switch (q.queryType()) {
            case INTERVAL -> "时间区间";
            case EVENT -> "事件查询";
            case COMPARISON -> "比较查询";
            case UNKNOWN -> q.ambiguous() ? "时间语义未知（有歧义）" : "时间语义未知";
        };
        if (q.timeRange().isPresent() && q.hasDateRange()) {
            TimeRange range = q.timeRange().get();
            return type + "：" + range.from() + " 至 " + range.to() + "（" + range.daysInclusive() + " 天）";
        }
        return type;
    }
}
