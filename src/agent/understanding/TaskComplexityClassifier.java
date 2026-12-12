package agent.understanding;

/** 规则化任务复杂度分类：只依据结构化理解，不依赖模型。 */
public final class TaskComplexityClassifier {

    private TaskComplexityClassifier() {
    }

    public static TaskComplexity classify(QueryUnderstanding q) {
        if (q == null) {
            return TaskComplexity.SIMPLE;
        }
        int score = 0;
        if (q.intents().size() >= 2) score++;
        if (q.intents().size() >= 4) score++;
        if (q.queryType() == QueryType.COMPARISON) score += 2;
        if (q.ambiguous()) score++;
        if (q.has(Intent.SKILL) || q.has(Intent.PROPOSAL)) score++;
        if (q.has(Intent.ANALYSIS)) score++;
        if (q.hasDateRange() && q.timeRange().get().daysInclusive() >= 7) score++;
        if (score >= 3) {
            return TaskComplexity.COMPLEX;
        }
        return score >= 1 ? TaskComplexity.STANDARD : TaskComplexity.SIMPLE;
    }
}
