package agent.understanding;

import java.time.LocalDate;

/** 把共享时间语义落到模型实际发出的时间参数上；不改工具选择与过滤器。 */
public final class ToolArgumentResolver {

    private ToolArgumentResolver() {
    }

    public static String normalize(String tool, String originalArgs, QueryUnderstanding q,
                                   LocalDate today, LocalDate grantFrom) {
        if (tool == null || q == null) {
            return originalArgs;
        }
        String name = tool.trim();
        if ("training_history".equals(name)) {
            if (q.queryType() == QueryType.EVENT || q.hasDateRange()) {
                return QueryArgs.merge("training_history",
                        QueryArgs.trainingHistory(q, today, grantFrom), originalArgs);
            }
        } else if ("diet_summary".equals(name) && q.hasDateRange()) {
            return QueryArgs.merge("diet_summary", QueryArgs.diet(q, today), originalArgs);
        } else if ("body_metrics".equals(name) && q.hasDateRange()) {
            return QueryArgs.merge("body_metrics", QueryArgs.body(q, today), originalArgs);
        }
        return originalArgs;
    }
}
