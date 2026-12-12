package agent.understanding;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 必调工具策略：把"这类问题至少要查哪些只读工具"从模型自由选择里收回来。
 *
 * <p>只用于在线/Pi 的完成前检查，不伪造结果、不改工具实现；工具仍需通过网关授权。
 * 未命中语义时不强制任何工具。</p>
 */
public final class RequiredToolPolicy {

    public record RequiredTool(String name, String argsJson) {
    }

    private RequiredToolPolicy() {
    }

    public static List<RequiredTool> required(QueryUnderstanding q, String message, LocalDate today) {
        if (q == null && (message == null || message.isBlank())) {
            return List.of();
        }
        String text = message == null ? "" : message.toLowerCase(Locale.ROOT);
        LocalDate day = today == null ? LocalDate.now() : today;
        Set<String> names = new LinkedHashSet<>();
        if (q != null && q.has(Intent.TODAY_SUMMARY)) names.add("today_summary");
        if (contains(text, "今天", "今日", "状态")) names.add("today_summary");
        if (q != null && q.has(Intent.WEEKLY_REVIEW)) names.add("weekly_review");
        if (contains(text, "本周", "这周", "上周", "最近一周", "周报", "恢复", "休息", "疲劳", "负荷")) {
            names.add("weekly_review");
        }
        if (q != null && q.has(Intent.DIET)) names.add("diet_summary");
        if (contains(text, "饮食", "热量", "蛋白", "tdee", "营养", "完整")) names.add("diet_summary");
        if (contains(text, "tdee", "热量", "营养目标", "宏量")) names.add("nutrition_targets");
        if (q != null && q.has(Intent.BODY) && q.hasDateRange()) names.add("body_metrics");
        if ((q != null && q.has(Intent.SCHEDULE)) || contains(text, "日程", "安排", "提案", "调整")) {
            names.add("schedule_query");
        }
        List<RequiredTool> tools = new ArrayList<>();
        for (String name : names) {
            tools.add(new RequiredTool(name, argsFor(name, q, text, day)));
        }
        return List.copyOf(tools);
    }

    private static String argsFor(String tool, QueryUnderstanding q, String text, LocalDate today) {
        return switch (tool) {
            case "weekly_review" -> "{\"basis\":\""
                    + (contains(text, "本周", "这周") ? "NATURAL_WEEK" : "ROLLING_7D") + "\"}";
            case "diet_summary" -> q != null && q.hasDateRange() ? QueryArgs.diet(q, today) : "{}";
            case "body_metrics" -> q != null && q.hasDateRange() ? QueryArgs.body(q, today) : "{}";
            case "schedule_query" -> "{\"from\":\"" + today + "\",\"to\":\""
                    + today.plusDays(30) + "\"}";
            default -> "{}";
        };
    }

    private static boolean contains(String text, String... tokens) {
        for (String token : tokens) {
            if (text.contains(token.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }
}
