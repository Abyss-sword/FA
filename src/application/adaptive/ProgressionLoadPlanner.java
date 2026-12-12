package application.adaptive;

import intelligence.ComparableSession;
import intelligence.ConfidenceClass;
import intelligence.ExerciseEquipmentResolver;
import intelligence.FeatureService;
import intelligence.PrescriptionInput;
import intelligence.ProgressionDecision;
import intelligence.ProgressionEngine;
import intelligence.ProgressionParameterResolver;
import intelligence.ProgressionRule;
import model.TrainingPlan;
import service.PlannedWorkoutStore;
import util.SimpleJson;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 自适应决策的专业负荷规划：复用 ALG-02 ProgressionEngine/参数解析器，
 * 把“目标动作 + 实际未来日程处方 + 可比历史”变成具体的 from/to 重量与允许调整范围。
 *
 * <p>本类只读，不写训练计划；输出由 AdaptiveDecisionService 写入决策事件，提案再校验范围。</p>
 */
public final class ProgressionLoadPlanner {

    public static final String STATUS_ACTIONABLE = "ACTIONABLE";
    public static final String STATUS_REVIEW_REQUIRED = "REVIEW_REQUIRED";
    public static final String STATUS_INSUFFICIENT = "INSUFFICIENT";
    public static final String STATUS_NO_SCHEDULE = "NO_SCHEDULE";
    public static final String STATUS_NOT_APPLICABLE = "NOT_APPLICABLE";

    /** 一条可执行的负荷建议（重量单位 kg，范围来自引擎步长）。 */
    public record Suggestion(String planName, String workoutUuid, LocalDate workoutDate,
                             long expectedRevision, String exerciseName, int plannedSets,
                             int repMin, int repMax, double fromWeightKg,
                             Double suggestedToWeightKg, Double allowedMinWeightKg,
                             Double allowedMaxWeightKg, double loadStepKg, String status,
                             String engineDecision, String engineVersion,
                             List<String> reasonCodes, List<String> evidenceRefs,
                             String confidence, String detail) {
        public Suggestion {
            planName = planName == null ? "" : planName;
            workoutUuid = workoutUuid == null ? "" : workoutUuid;
            exerciseName = exerciseName == null ? "" : exerciseName;
            status = status == null ? STATUS_INSUFFICIENT : status;
            engineDecision = engineDecision == null ? "" : engineDecision;
            engineVersion = engineVersion == null ? "" : engineVersion;
            reasonCodes = reasonCodes == null ? List.of() : List.copyOf(reasonCodes);
            evidenceRefs = evidenceRefs == null ? List.of() : List.copyOf(evidenceRefs);
            confidence = confidence == null ? ConfidenceLevel.LOW.name() : confidence;
            detail = detail == null ? "" : detail;
        }

        public boolean actionable() {
            return STATUS_ACTIONABLE.equals(status) && suggestedToWeightKg != null
                    && allowedMinWeightKg != null && allowedMaxWeightKg != null;
        }

        public boolean withinAllowedRange(double weightKg) {
            return actionable() && weightKg >= allowedMinWeightKg - 1e-9
                    && weightKg <= allowedMaxWeightKg + 1e-9;
        }

        static Suggestion unavailable(String planName, String exerciseName, String status,
                                      String detail, List<String> reasons) {
            return new Suggestion(planName, "", null, 0, exerciseName, 0, 0, 0, 0, null,
                    null, null, 0, status, "", "", reasons, List.of(),
                    ConfidenceLevel.LOW.name(), detail);
        }
    }

    private final ProgressionEngine engine;
    private final FeatureService features;

    public ProgressionLoadPlanner() {
        this(new ProgressionEngine(), new FeatureService());
    }

    public ProgressionLoadPlanner(ProgressionEngine engine, FeatureService features) {
        this.engine = engine == null ? new ProgressionEngine() : engine;
        this.features = features == null ? new FeatureService() : features;
    }

    /** 生成建议；无目标动作/无未来日程/历史不足/引擎要求复查时返回不可执行状态。 */
    public Suggestion plan(TrainingPlan plan, List<PlannedWorkoutStore.ScheduledWorkout> schedule,
                           GoalState goal, LocalDate at) {
        if (plan == null || goal == null) {
            return Suggestion.unavailable(plan == null ? "" : plan.getName(), "",
                    STATUS_INSUFFICIENT, "计划/目标缺失", List.of("MISSING_PLAN_OR_GOAL"));
        }
        String exerciseName = goal.targetScope() == null ? "" : goal.targetScope().trim();
        if (exerciseName.isBlank()) {
            return Suggestion.unavailable(plan.getName(), exerciseName, STATUS_NOT_APPLICABLE,
                    "目标没有绑定具体动作，无法生成动作负荷处方", List.of("TARGET_SCOPE_MISSING"));
        }
        LocalDate today = at == null ? LocalDate.now() : at;
        PlannedWorkoutStore.ScheduledWorkout workout = nextWorkout(schedule, plan, exerciseName, today);
        if (workout == null) {
            return Suggestion.unavailable(plan.getName(), exerciseName, STATUS_NO_SCHEDULE,
                    "未来日程中没有目标动作 " + exerciseName + "，先安排日程再生成负荷建议",
                    List.of("NO_SCHEDULED_WORKOUT"));
        }
        ExerciseValues exercise = resolveExercise(workout, exerciseName);
        if (exercise == null || exercise.weightKg() <= 0 || exercise.sets() <= 0 || exercise.reps() <= 0) {
            return new Suggestion(plan.getName(), workout.uuid(), workout.date(), workout.revision(),
                    exerciseName, exercise == null ? 0 : exercise.sets(),
                    exercise == null ? 0 : exercise.reps(), exercise == null ? 0 : exercise.reps(),
                    0, null, null, null, 0, STATUS_INSUFFICIENT,
                    "INSUFFICIENT_PRESCRIPTION", "",
                    List.of("PLANNED_LOAD_MISSING"), List.of("planned:" + workout.uuid()),
                    ConfidenceLevel.LOW.name(), "日程动作缺少可用重量/组数/次数");
        }
        List<ComparableSession> history = features.comparableHistory(plan, exerciseName);
        List<ComparableSession> recent = features.recentSessions(history, 2);
        Double targetRir = exercise.rpe() > 0 && exercise.rpe() <= 10 ? 10 - exercise.rpe() : null;
        boolean historyHasRir = history.stream().anyMatch(session -> session.workingSets().stream()
                .anyMatch(set -> set.rir() != null));
        ExerciseEquipmentResolver.EquipmentProfile equipment =
                ExerciseEquipmentResolver.resolve(exerciseName);
        Map<String, Object> constraints = constraints(goal);
        String experience = text(constraints, "experience", "INTERMEDIATE");
        String trainingGoal = text(constraints, "trainingGoal", goal.goalType());
        String cyclePhase = text(constraints, "cyclePhase", "");
        ProgressionParameterResolver.Parameters parameters = ProgressionParameterResolver.resolve(
                experience, trainingGoal, cyclePhase.isBlank() ? null : cyclePhase,
                equipment.equipment(), equipment.minimumIncrementKg(), targetRir,
                exercise.weightKg(), 2.5, ProgressionRule.DOUBLE_PROGRESSION, false,
                historyHasRir, recent.size());
        PrescriptionInput prescription = new PrescriptionInput(exercise.sets(), exercise.reps(),
                exercise.reps(), exercise.weightKg(), targetRir, parameters.loadStepKg(),
                parameters.rule(), parameters.requireRir(), parameters.loadStepKg());
        ProgressionDecision decision = engine.decide(prescription, recent);
        List<String> reasons = new ArrayList<>(decision.reasonCodes());
        List<String> evidence = new ArrayList<>(decision.evidenceRefs());
        evidence.add("planned:" + workout.uuid());
        for (String ref : goalEvidence(goal)) {
            if (!evidence.contains(ref)) evidence.add(ref);
        }
        String engineVersion = decision.algorithmVersion();
        if (decision.decision() == ProgressionDecision.Decision.PROPOSE_INCREASE
                && decision.suggestedLoadKg() != null
                && decision.suggestedLoadKg() > exercise.weightKg()) {
            double step = equipment.minimumIncrementKg() != null
                    && equipment.minimumIncrementKg() > 0
                    ? equipment.minimumIncrementKg()
                    : (parameters.loadStepKg() > 0 ? parameters.loadStepKg() : 2.5);
            double rawTarget = decision.suggestedLoadKg();
            // 只允许器械最小增量整数倍；四舍五入到最近合法档，避免“引擎值+2.5”的无依据上限。
            double rawUnits = (rawTarget - exercise.weightKg()) / step;
            // 不允许取整后超过引擎推荐幅度：加重向下取整，减重向上取整（幅度更小）。
            double units = rawTarget >= exercise.weightKg()
                    ? Math.floor(rawUnits + 1e-9) : Math.ceil(rawUnits - 1e-9);
            double target = round(exercise.weightKg() + units * step);
            if (Math.abs(target - rawTarget) > 1e-6) {
                reasons.add("EQUIPMENT_INCREMENT_ROUNDED");
            }
            if (target <= exercise.weightKg() + 1e-9) {
                return new Suggestion(plan.getName(), workout.uuid(), workout.date(),
                        workout.revision(), exerciseName, exercise.sets(), exercise.reps(),
                        exercise.reps(), exercise.weightKg(), null, null, null, round(step),
                        STATUS_REVIEW_REQUIRED, decision.decision().name(), engineVersion, reasons,
                        evidence, confidenceName(decision.confidenceClass()),
                        "引擎建议经器械增量取整后不高于当前重量，需人工复查");
            }
            // 专业依据：推荐值只作上限；允许用户下调一个器械最小增量作为受约束备选。
            double min = round(Math.max(0, target - step));
            double max = round(target);
            String confidence = confidenceName(decision.confidenceClass());
            return new Suggestion(plan.getName(), workout.uuid(), workout.date(), workout.revision(),
                    exerciseName, exercise.sets(), exercise.reps(), exercise.reps(),
                    exercise.weightKg(), target, min, max, round(step), STATUS_ACTIONABLE,
                    decision.decision().name(), engineVersion, reasons, evidence, confidence,
                    "引擎建议加重到 " + target + " kg（允许范围 " + min + "–" + max + " kg）");
        }
        String status = decision.decision() == ProgressionDecision.Decision.INSUFFICIENT
                ? STATUS_INSUFFICIENT : STATUS_REVIEW_REQUIRED;
        String detail = switch (decision.decision()) {
            case HOLD_AND_PROGRESS_REPS -> "引擎建议先推进次数/保持重量，不生成加重提案";
            case PROPOSE_REVIEW_OR_DECREASE -> "引擎要求复查负荷/恢复，不自动生成加重提案";
            case REVIEW_REQUIRED -> "引擎要求人工复查，不自动生成提案";
            default -> "数据不足，无法生成可执行负荷建议";
        };
        return new Suggestion(plan.getName(), workout.uuid(), workout.date(), workout.revision(),
                exerciseName, exercise.sets(), exercise.reps(), exercise.reps(), exercise.weightKg(),
                null, null, null, round(parameters.loadStepKg()), status,
                decision.decision().name(), engineVersion, reasons, evidence,
                confidenceName(decision.confidenceClass()), detail);
    }

    private static PlannedWorkoutStore.ScheduledWorkout nextWorkout(
            List<PlannedWorkoutStore.ScheduledWorkout> schedule, TrainingPlan plan,
            String exerciseName, LocalDate today) {
        List<PlannedWorkoutStore.ScheduledWorkout> source = schedule;
        if (source == null || source.isEmpty()) {
            try {
                source = PlannedWorkoutStore.loadScheduled(plan.getName());
            } catch (RuntimeException e) {
                source = List.of();
            }
        }
        return source.stream()
                .filter(workout -> workout.date() != null && !workout.date().isBefore(today))
                .filter(workout -> resolveExercise(workout, exerciseName) != null)
                .sorted(Comparator.comparing(PlannedWorkoutStore.ScheduledWorkout::date)
                        .thenComparing(PlannedWorkoutStore.ScheduledWorkout::uuid))
                .findFirst().orElse(null);
    }

    private record ExerciseValues(int sets, int reps, double rpe, double weightKg) {
    }

    /** 优先读 planned_workout_exercise 镜像；cycle 生成的只有 prescription_json 的日程走 ProposalService 只读回退。 */
    private static ExerciseValues resolveExercise(PlannedWorkoutStore.ScheduledWorkout workout,
                                                  String exerciseName) {
        if (workout == null) return null;
        if (workout.exercises() != null) {
            for (PlannedWorkoutStore.PlannedExercise exercise : workout.exercises()) {
                if (exercise != null && exercise.name() != null
                        && exercise.name().trim().equalsIgnoreCase(exerciseName)) {
                    return new ExerciseValues(exercise.sets(), exercise.reps(), exercise.rpe(),
                            exercise.weight());
                }
            }
        }
        if (workout.uuid() == null || workout.uuid().isBlank()) return null;
        try {
            var choice = new application.ProposalService().workout(workout.uuid()).orElse(null);
            if (choice == null) return null;
            for (application.ProposalService.ExerciseChoice exercise : choice.exercises()) {
                if (exercise.exerciseName() != null
                        && exercise.exerciseName().trim().equalsIgnoreCase(exerciseName)) {
                    return new ExerciseValues(exercise.plannedSets(), exercise.reps(), 0,
                            exercise.currentWeightKg());
                }
            }
        } catch (RuntimeException ignored) {
        }
        return null;
    }

    private static Map<String, Object> constraints(GoalState goal) {
        try {
            return SimpleJson.asObject(SimpleJson.parse(goal.constraintsJson()));
        } catch (RuntimeException e) {
            return Map.of();
        }
    }

    private static List<String> goalEvidence(GoalState goal) {
        if (goal == null || goal.constraintsJson() == null) return List.of();
        try {
            Map<String, Object> map = SimpleJson.asObject(SimpleJson.parse(goal.constraintsJson()));
            List<String> refs = new ArrayList<>();
            for (Object item : SimpleJson.asArray(map.get("evidenceRefs"))) {
                if (item != null && !String.valueOf(item).isBlank()) refs.add(String.valueOf(item));
            }
            return refs;
        } catch (RuntimeException e) {
            return List.of();
        }
    }

    private static String text(Map<String, Object> map, String key, String fallback) {
        String value = SimpleJson.string(map, key);
        if (value == null || value.isBlank()) return fallback == null ? "" : fallback;
        return value.trim();
    }

    private static String confidenceName(ConfidenceClass value) {
        if (value == null) return ConfidenceLevel.LOW.name();
        return switch (value) {
            case MODERATE -> ConfidenceLevel.MODERATE.name();
            default -> ConfidenceLevel.LOW.name();
        };
    }

    private static double round(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
