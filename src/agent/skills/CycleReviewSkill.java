package agent.skills;

import agent.AgentTools;
import application.analysis.core.AnalysisDataset;
import application.analysis.core.UnifiedAnalysisService;
import application.DomainError;
import intelligence.nutrition.CycleReview;
import intelligence.nutrition.CycleReviewRequest;
import intelligence.nutrition.CycleReviewService;
import intelligence.nutrition.PlanSnapshotAdapter;
import intelligence.nutrition.PlannedWorkoutSnapshot;
import model.TrainingPlan;
import service.PlannedWorkoutStore;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 周期复盘 Skill：复用 M3 ALG-05 CycleReviewService；不把未采纳建议归因失败。 */
public final class CycleReviewSkill implements FitnessSkill {

    @Override public String id() { return "cycle_review"; }

    @Override public String version() { return "FA-SKILL-CYCLE-1"; }

    @Override
    public SkillResult run(SkillContext context, Map<String, Object> args) {
        LocalDate end = dateArg(args, "end", LocalDate.now());
        LocalDate start = dateArg(args, "start", end.minusDays(27));
        TrainingPlan plan = new AgentTools().loadPlan(context.planName(), true);
        if (plan == null) {
            String data = "{\"available\":false,\"reason\":\"NO_PLAN\"}";
            return new SkillResult(id(), version(), data, List.of(), "M3-ALG-05", "INSUFFICIENT");
        }
        List<PlannedWorkoutSnapshot> snapshots = new ArrayList<>();
        for (PlannedWorkoutStore.ScheduledWorkout workout : PlannedWorkoutStore.loadScheduled(plan.getName())) {
            if (workout == null || workout.date() == null || workout.date().isBefore(start)
                    || workout.date().isAfter(end) || workout.prescriptionJson() == null
                    || workout.prescriptionJson().isBlank()) {
                continue;
            }
            try {
                snapshots.add(PlanSnapshotAdapter.fromPrescriptionJson(workout.prescriptionJson(),
                        workout.date()));
            } catch (DomainError invalid) {
                // 处方损坏时跳过，不猜测计划
            }
        }
        AnalysisDataset dataset = new UnifiedAnalysisService().dataset(plan);
        CycleReview review = new CycleReviewService().review(new CycleReviewRequest(
                plan.getName(), start, end, snapshots, dataset.effectivePlan(plan).getSessions(),
                List.of(), LocalDateTime.now()));
        return new SkillResult(id(), version(), review.toJson(), review.evidenceRefs(),
                review.algorithmVersion(), review.dataCompleteness().name());
    }

    private static LocalDate dateArg(Map<String, Object> args, String key, LocalDate fallback) {
        Object value = args.get(key);
        if (value instanceof String text && !text.isBlank()) {
            try {
                return LocalDate.parse(text);
            } catch (RuntimeException ignored) {
                return fallback;
            }
        }
        return fallback;
    }
}