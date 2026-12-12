package agent.skills;

import agent.AgentTools;
import application.analysis.core.AnalysisDataset;
import application.analysis.core.AnalysisTask;
import application.analysis.core.ProfessionalSufficiency;
import application.analysis.core.UnifiedAnalysisService;
import intelligence.ComparableSession;
import intelligence.DataCompleteness;
import intelligence.JsonText;
import intelligence.PrescriptionInput;
import intelligence.ProgressionDecision;
import intelligence.ProgressionEngine;
import intelligence.SetOutcome;
import intelligence.TrackingType;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 渐进超负荷 Skill：复用 ALG-02 ProgressionEngine，只给建议，不写日程。 */
public final class ProgressiveOverloadSkill implements FitnessSkill {

    @Override public String id() { return "progressive_overload"; }

    @Override public String version() { return "FA-SKILL-PROGRESSION-1"; }

    @Override
    public SkillResult run(SkillContext context, Map<String, Object> args) {
        String exerciseName = string(args, "exerciseName");
        if (exerciseName == null || exerciseName.isBlank()) {
            throw new IllegalArgumentException("progressive_overload 需要 exerciseName");
        }
        int sets = Math.max(1, Math.min(10, intArg(args, "sets", 3)));
        int repMin = Math.max(1, Math.min(30, intArg(args, "repMin", 8)));
        int repMax = Math.max(repMin, Math.min(30, intArg(args, "repMax", 12)));
        Double targetLoad = doubleArg(args, "targetLoadKg");
        Double targetRir = doubleArg(args, "targetRir");
        double requestedStepKg = doubleArgOr(args, "stepKg", 2.5);
        boolean explicitStep = doubleArg(args, "stepKg") != null;
        TrainingPlan plan = new AgentTools().loadPlan(context.planName(), true);
        if (plan == null) {
            String data = JsonText.object().bool("available", false)
                    .string("reason", "NO_PLAN").build();
            return new SkillResult(id(), version(), data, List.of(), "ALG-02",
                    DataCompleteness.INSUFFICIENT.name());
        }
        AnalysisDataset dataset = new UnifiedAnalysisService().dataset(plan);
        List<ComparableSession> history = new ArrayList<>();
        List<String> evidence = new ArrayList<>();
        Map<String, List<AnalysisDataset.SetInfo>> bySession = new LinkedHashMap<>();
        for (AnalysisDataset.SetInfo set : dataset.sets()) {
            if (set.effective() && exerciseName.equals(set.exerciseName())) {
                bySession.computeIfAbsent(set.sessionId(), key -> new ArrayList<>()).add(set);
            }
        }
        for (AnalysisDataset.SessionInfo session : dataset.sessions()) {
            List<AnalysisDataset.SetInfo> sessionSets = bySession.get(session.id());
            if (sessionSets == null || sessionSets.isEmpty()) {
                continue;
            }
            List<SetOutcome> outcomes = new ArrayList<>();
            for (AnalysisDataset.SetInfo set : sessionSets) {
                outcomes.add(SetOutcome.completed(set.weightKg(), set.reps(), set.rir(), set.rawRpe()));
                evidence.add(set.id());
            }
            history.add(new ComparableSession(session.date(), exerciseName,
                    TrackingType.WEIGHT_REPS, "", outcomes, session.id(), true));
        }
        String profileExperience = null;
        String profileGoal = null;
        String profileTrainingGoal = null;
        try {
            application.profile.FitnessProfile profile = application.profile.FitnessProfileStore.load();
            if (profile != null) {
                profileExperience = profile.experience();
                profileTrainingGoal = profile.trainingGoal() == null
                        ? null : profile.trainingGoal().name();
                if (profile.nutrition() != null && profile.nutrition().goal() != null) {
                    profileGoal = profile.nutrition().goal().name();
                }
            }
        } catch (RuntimeException ignored) {
            // 档案缺失时按默认参数给出建议
        }
        boolean historyHasRir = history.stream().anyMatch(session -> session.workingSets().stream()
                .anyMatch(set -> set.rir() != null));
        var equipmentProfile = intelligence.ExerciseEquipmentResolver.resolve(exerciseName);
        intelligence.ProgressionParameterResolver.Parameters personalized =
                intelligence.ProgressionParameterResolver.resolve(profileExperience,
                        profileTrainingGoal, null, equipmentProfile.equipment(),
                        equipmentProfile.minimumIncrementKg(), targetRir,
                        targetLoad == null ? 0 : targetLoad, requestedStepKg,
                        intelligence.ProgressionRule.DOUBLE_PROGRESSION, false,
                        historyHasRir, history.size());
        double stepKg = explicitStep
                ? Math.max(0.25, Math.min(20, requestedStepKg)) : personalized.loadStepKg();
        PrescriptionInput prescription = new PrescriptionInput(sets, repMin, repMax, targetLoad,
                targetRir, stepKg, personalized.rule(), personalized.requireRir(), stepKg,
                TrackingType.WEIGHT_REPS.name(), "");
        ProgressionDecision decision = new ProgressionEngine().decide(prescription, history);
        String data = JsonText.object()
                .bool("available", true)
                .string("exerciseName", exerciseName)
                .number("historySessions", history.size())
                .field("decision", decision.toJson())
                .string("note", "只给进阶建议；写日程需用户确认的提案")
                .build();
        var sufficiency = ProfessionalSufficiency.forExercise(dataset, exerciseName,
                AnalysisTask.EXERCISE_PROGRESS);
        return new SkillResult(id(), version(), data, evidence, decision.algorithmVersion(),
                sufficiency.sufficient() ? DataCompleteness.PARTIAL.name()
                        : DataCompleteness.INSUFFICIENT.name());
    }

    private static String string(Map<String, Object> args, String key) {
        Object value = args.get(key);
        return value instanceof String text ? text : null;
    }

    private static int intArg(Map<String, Object> args, String key, int fallback) {
        Object value = args.get(key);
        return value instanceof Number number ? number.intValue() : fallback;
    }

    private static Double doubleArg(Map<String, Object> args, String key) {
        Object value = args.get(key);
        return value instanceof Number number ? number.doubleValue() : null;
    }

    private static double doubleArgOr(Map<String, Object> args, String key, double fallback) {
        Double value = doubleArg(args, key);
        return value == null ? fallback : value;
    }
}