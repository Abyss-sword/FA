package agent.skills;

import agent.AgentTools;
import application.analysis.core.AnalysisDataset;
import application.analysis.core.UnifiedAnalysisService;
import intelligence.DataCompleteness;
import intelligence.JsonText;
import model.TrainingPlan;
import model.TrainingSession;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 训练规划 Skill（只读建议）：依据现有计划与近 28 天完成情况给结构建议，不写计划。 */
public final class TrainingPlanningSkill implements FitnessSkill {

    @Override public String id() { return "training_planning"; }

    @Override public String version() { return "FA-SKILL-PLAN-1"; }

    @Override
    public SkillResult run(SkillContext context, Map<String, Object> args) {
        int requestedDays = intArg(args, "daysPerWeek", 3);
        requestedDays = Math.max(2, Math.min(6, requestedDays));
        String planName = context.planName();
        TrainingPlan plan = new AgentTools().loadPlan(planName, true);
        if (plan == null) {
            String data = JsonText.object()
                    .bool("available", false)
                    .string("reason", "NO_PLAN")
                    .string("note", "没有训练计划时不能生成虚构排程；请先创建/导入计划")
                    .build();
            return new SkillResult(id(), version(), data, List.of(), "FA-SKILL-PLAN-1",
                    DataCompleteness.INSUFFICIENT.name());
        }
        LocalDate since = LocalDate.now().minusDays(27);
        AnalysisDataset dataset = new UnifiedAnalysisService().dataset(plan)
                .window(since, LocalDate.now());
        int recentSessions = dataset.counts().effectiveSessions();
        int workingSets = dataset.counts().effectiveWorkingSets();
        List<String> evidence = dataset.sets().stream().filter(AnalysisDataset.SetInfo::effective)
                .limit(50).map(AnalysisDataset.SetInfo::id).toList();
        List<String> exercises = new ArrayList<>();
        for (var exercise : plan.getExercises()) {
            exercises.add(exercise.getName());
        }
        int suggestedDays = Math.min(requestedDays, Math.max(1, exercises.size()));
        String data = JsonText.object()
                .bool("available", true)
                .string("planName", plan.getName())
                .number("exerciseCount", exercises.size())
                .strings("exercises", exercises)
                .number("recentSessions28d", recentSessions)
                .number("recentWorkingSets28d", workingSets)
                .number("requestedDaysPerWeek", requestedDays)
                .number("suggestedDaysPerWeek", suggestedDays)
                .string("note", "只读规划建议；不写计划/日程，实际排程需用户确认的提案")
                .build();
        DataCompleteness completeness = plan.getExercises().isEmpty()
                ? DataCompleteness.INSUFFICIENT : DataCompleteness.PARTIAL;
        return new SkillResult(id(), version(), data, evidence, "FA-SKILL-PLAN-1",
                completeness.name());
    }

    private static int intArg(Map<String, Object> args, String key, int fallback) {
        Object value = args.get(key);
        return value instanceof Number number ? number.intValue() : fallback;
    }
}