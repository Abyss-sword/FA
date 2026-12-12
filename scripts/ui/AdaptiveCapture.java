import application.ProposalService;
import application.adaptive.AdaptiveDecisionService;
import application.adaptive.AdaptivePolicy;
import application.adaptive.AdaptiveTaskRun;
import application.adaptive.DecisionBasis;
import application.adaptive.DecisionEvent;
import application.adaptive.GoalProgress;
import application.adaptive.GoalState;
import application.adaptive.OutcomeEvaluation;
import application.adaptive.OutcomePlan;
import application.adaptive.PersonalBaseline;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.image.PixelReader;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.Region;
import javafx.stage.Stage;
import model.Exercise;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import service.FatigueEstimator;
import service.InjuryRiskAnalyzer;
import service.IntensityCalculator;
import service.PlanScoringService;
import service.PlannedWorkoutStore;
import service.ProgressAnalyzer;
import service.TrainingSuggestionEngine;
import service.VolumeCalculator;
import storage.AdaptiveDecisionStorage;
import storage.Database;
import storage.DatabaseTrainingPlanStorage;
import storage.MemoryTrainingPlanStorage;
import storage.ProposalStorage;
import storage.TrainingSessionStorage;
import ui.MainView;
import util.LanguageManager;
import util.UIStyleManager;
import util.UiScale;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * E 流截图取证：真实 JavaFX 工具包 + 软件渲染 + 临时数据目录，覆盖四主题×中英×1440、
 * 1024 单列与关键交互。合成 adaptive_goal / personal_baseline / decision_event /
 * outcome_evaluation / adaptive_policy / planned_workout 数据；每张图做非空白校验。
 *
 * <p>必须由 Run-AdaptiveCapture.ps1 运行：数据目录指向 target 下的临时目录，不触碰真实数据。</p>
 */
public class AdaptiveCapture {

    private static final List<Runnable> steps = new ArrayList<>();
    private static final List<String> rows = new ArrayList<>();
    private static final UIStyleManager styles = UIStyleManager.getInstance();
    private static Path out;
    private static TrainingPlan plan;
    private static MainView view;
    private static Scene scene;
    private static Stage stage;
    private static GoalState goal;
    private static int total;
    private static int okCount;
    private static int blank;
    private static int failed;
    private static volatile String current = "startup";

    public static void main(String[] args) throws Exception {
        out = Path.of(args[0]);
        Files.createDirectories(out);
        Thread watchdog = new Thread(() -> {
            try {
                Thread.sleep(15 * 60 * 1000L);
            } catch (InterruptedException interrupted) {
                return;
            }
            System.out.println("CAPTURE_TIMEOUT at " + current);
            System.exit(3);
        }, "adaptive-capture-watchdog");
        watchdog.setDaemon(true);
        watchdog.start();

        seedData();
        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        Platform.startup(latch::countDown);
        Platform.setImplicitExit(false);
        latch.await();
        Platform.runLater(() -> {
            try {
                buildView();
                runStep(0);
            } catch (Throwable failure) {
                failure.printStackTrace();
                System.out.println("FAILED=startup\t" + failure);
                System.exit(2);
            }
        });
    }

    // ------------------------------------------------------------------
    // 数据
    // ------------------------------------------------------------------

    private static void seedData() throws Exception {
        Database.initialize();
        plan = new MemoryTrainingPlanStorage().getDemoPlan();
        new DatabaseTrainingPlanStorage().savePlanDefinition(plan);
        seedSessions(plan);
        seedAdaptive();
    }

    private static void seedSessions(TrainingPlan trainingPlan) {
        Exercise bench = trainingPlan.getExerciseByName("卧推");
        if (bench == null) {
            return;
        }
        LocalDate today = LocalDate.now();
        int[][] data = {{3, 92_5, 5}, {7, 90, 5}, {12, 95, 3}};
        for (int[] item : data) {
            TrainingSession session = new TrainingSession(today.minusDays(item[0]));
            TrainingSet set = new TrainingSet(item[1] / 10.0, item[2]);
            set.setState(TrainingSet.STATE_COMPLETED);
            session.addRecord(new TrainingRecord(bench, List.of(set), 8.0, 0));
            trainingPlan.addSession(session);
            try {
                new TrainingSessionStorage().saveSession(trainingPlan, session);
            } catch (RuntimeException ignored) {
            }
        }
    }

    private static void seedAdaptive() {
        String profile = Database.DEFAULT_PROFILE_ID;
        Instant nowInstant = Instant.now();
        String now = nowInstant.toString();
        LocalDate today = LocalDate.now();
        AdaptiveDecisionService service = new AdaptiveDecisionService();
        AdaptiveDecisionStorage storage = new AdaptiveDecisionStorage();
        goal = new GoalState("goal:capture", profile, "STRENGTH", "strength_e1rm_kg",
                "UP", "卧推", 112.0, 8, "{}", 1, "MODERATE", "ACTIVE", 2, now, now,
                "kg", null, null, 2.0, "IN_PROGRESS", null);
        service.saveGoal(goal);
        service.saveBaseline(new PersonalBaseline("baseline:capture", profile, "卧推",
                "strength_e1rm_kg", 96.0, "kg", today.minusWeeks(6).toString(),
                today.toString(), 6, 14, "ANALYSIS_DATASET", "3.3", "PARTIAL",
                List.of("SMALL_SAMPLE"), today.plusDays(20).toString(),
                List.of("SET:set-bench-0925", "SESSION:session-1"), now, goal.id(), 2,
                "dataset:capture@2026-11-28"));
        AdaptivePolicy policy = service.defaultPolicy(profile, "STRENGTH");
        service.savePolicy(policy);
        String policyParams = "{\"version\":\"3.3\",\"maxChangePerCycle\":0.05,\"minCooldownDays\":7,\"requiredConfidence\":\"MODERATE\",\"evaluationWindowDays\":28}";
        DecisionBasis draftBasis = new DecisionBasis("strength_e1rm_kg", 108.0, "kg",
                "2026-10-21 ~ 2026-12-02", 96.0, "dataset:capture@2026-11-28", "MODERATE",
                "e1RM 108 kg vs baseline 96 kg; trend toward target 112 kg; compliance 2/3.",
                List.of("SET:set-bench-0925", "SESSION:session-1", "EXERCISE:bench"), 2,
                policyParams, "UP");
        DecisionBasis previousBasis = new DecisionBasis("strength_e1rm_kg", 104.0, "kg",
                "2026-10-12 ~ 2026-11-24", 96.0, "dataset:capture@2026-11-24", "PARTIAL",
                "e1RM 104 kg; review after the previous adjustment window.",
                List.of("SET:set-bench-0905", "SESSION:session-3"), 2, policyParams, "UP");
        String draftId = "decision:draft";
        String proposeId = "decision:propose";
        String holdId = "decision:hold";
        String waitId = "decision:wait";
        String outcomeId = "decision:outcome";
        storage.appendDecision(new DecisionEvent(draftId, profile, goal.id(), "baseline:capture",
                List.of(), "PROPOSE_CHANGE", "{}",
                List.of("TREND_TOWARD_GOAL", "STAGNATION_JUSTIFIES_CHANGE"), "3.3",
                "3.3-HARDENING", "SYSTEM", null, 2,
                nowInstant.minus(20, ChronoUnit.MINUTES).toString(), draftBasis));
        storage.appendDecision(new DecisionEvent(proposeId, profile, goal.id(), "baseline:capture",
                List.of(), "PROPOSE_CHANGE", "{}",
                List.of("TREND_TOWARD_GOAL"), "3.3", "3.3-HARDENING", "SYSTEM", null, 2,
                nowInstant.minus(2, ChronoUnit.HOURS).toString(), draftBasis));
        storage.appendDecision(new DecisionEvent(holdId, profile, goal.id(), "baseline:capture",
                List.of(), "HOLD", "{}", List.of("WITHIN_MAINTAIN_BAND"), "3.3",
                "3.3-HARDENING", "SYSTEM", null, 2,
                nowInstant.minus(6, ChronoUnit.HOURS).toString(), draftBasis));
        storage.appendDecision(new DecisionEvent(waitId, profile, goal.id(), "baseline:capture",
                List.of(), "WAIT", "{}", List.of("COOLDOWN_ACTIVE"), "3.3",
                "3.3-HARDENING", "SYSTEM", null, 2,
                nowInstant.minus(1, ChronoUnit.DAYS).toString(), draftBasis));
        storage.appendDecision(new DecisionEvent(outcomeId, profile, goal.id(), "baseline:capture",
                List.of(), "PROPOSE_CHANGE", "{}",
                List.of("TREND_TOWARD_GOAL"), "3.3", "3.3-HARDENING", "SYSTEM", null, 2,
                nowInstant.minus(10, ChronoUnit.DAYS).toString(), previousBasis));

        List<PlannedWorkoutStore.PlannedExercise> upper = List.of(
                new PlannedWorkoutStore.PlannedExercise("卧推", 3, 8, 8.0, 100),
                new PlannedWorkoutStore.PlannedExercise("划船", 3, 10, 8.0, 60));
        List<PlannedWorkoutStore.PlannedExercise> lower = List.of(
                new PlannedWorkoutStore.PlannedExercise("深蹲", 3, 5, 8.0, 120),
                new PlannedWorkoutStore.PlannedExercise("卧推", 3, 8, 8.0, 100));
        PlannedWorkoutStore.save(plan.getName(), List.of(
                new PlannedWorkoutStore.PlannedWorkout(today.plusDays(2), "上肢推", "push", upper),
                new PlannedWorkoutStore.PlannedWorkout(today.plusDays(4), "下肢", "legs", lower),
                new PlannedWorkoutStore.PlannedWorkout(today.plusDays(6), "上肢推", "push", upper)));
        List<ProposalService.WorkoutChoice> workouts =
                new ProposalService().upcomingWorkouts(today, 10);
        seedDraftSuggestion(plan.getName(), workouts);
        seedAwaitingProposal(proposeId, workouts, draftBasis, policy);
        seedAppliedAndReversal(outcomeId, workouts);
        seedOutcomes(proposeId, outcomeId, now, today);
        seedTaskRuns(storage, profile, now);
        try {
            List<PlannedWorkoutStore.ScheduledWorkout> schedule =
                    PlannedWorkoutStore.loadScheduled(plan.getName());
            GoalProgress progress = service.progress(goal, plan, schedule, today);
            System.out.println("SEED_PROGRESS available=" + progress.observationAvailable()
                    + " current=" + progress.currentValue() + " unit=" + progress.metricUnit()
                    + " window=" + progress.currentWindow());
        } catch (RuntimeException failure) {
            System.out.println("SEED_PROGRESS_ERROR " + failure);
        }
    }


    /** 为首屏/表单种下引擎建议，避免 UI 手工输入任意重量。 */
    private static void seedDraftSuggestion(String planName, List<ProposalService.WorkoutChoice> workouts) {
        if (workouts == null || workouts.isEmpty()) {
            return;
        }
        ProposalService.WorkoutChoice workout = workouts.get(0);
        ProposalService.ExerciseChoice exercise = workout.exercises().stream()
                .filter(item -> "卧推".equals(item.exerciseName())).findFirst().orElse(null);
        if (exercise == null) {
            return;
        }
        String json = "{\"planName\":\"" + planName + "\",\"workoutUuid\":\""
                + workout.workoutUuid() + "\",\"expectedRevision\":" + workout.revision()
                + ",\"exerciseName\":\"卧推\",\"fromWeightKg\":" + exercise.currentWeightKg()
                + ",\"suggestedToWeightKg\":" + (exercise.currentWeightKg() + 2.5)
                + ",\"allowedMinWeightKg\":" + exercise.currentWeightKg()
                + ",\"allowedMaxWeightKg\":" + (exercise.currentWeightKg() + 5)
                + ",\"loadStepKg\":2.5,\"engineDecision\":\"PROPOSE_INCREASE\","
                + "\"engineVersion\":\"ALG-02\",\"confidence\":\"MODERATE\","
                + "\"status\":\"ACTIONABLE\",\"reasonCodes\":[\"STAGNATION_JUSTIFIES_CHANGE\"],"
                + "\"evidenceRefs\":[\"SET:set-bench-0925\"]}";
        String proposed = "{\"action\":\"PROPOSE_CHANGE\",\"planName\":\"" + planName
                + "\",\"loadSuggestion\":" + json + "}";
        Database.inTransaction(connection -> {
            try (java.sql.PreparedStatement ps = connection.prepareStatement(
                    "UPDATE decision_event SET proposed_change_json=? WHERE id='decision:draft'")) {
                ps.setString(1, proposed);
                ps.executeUpdate();
            }
            return null;
        }, "更新截图决策建议失败");
    }

    private static void seedAwaitingProposal(String decisionId,
                                              List<ProposalService.WorkoutChoice> workouts,
                                              DecisionBasis basis, AdaptivePolicy policy) {
        ProposalService proposals = new ProposalService();
        for (ProposalService.WorkoutChoice workout : workouts) {
            for (ProposalService.ExerciseChoice exercise : workout.exercises()) {
                if (!"卧推".equals(exercise.exerciseName())) {
                    continue;
                }
                double to = exercise.currentWeightKg() * 1.025;
                try {
                    ProposalService.ScheduleAdjustment adjustment =
                            new ProposalService.ScheduleAdjustment(workout.workoutUuid(),
                                    exercise.exerciseName(), exercise.currentWeightKg(), to,
                                    workout.revision(), decisionId);
                    ProposalService.ProposalBasis proposalBasis = new ProposalService.ProposalBasis(
                            decisionId, goal.id(), goal.revision(), basis.evidenceRefs(),
                            policy.version(), basis.rationale(), "ADAPTIVE_DECISION", null);
                    proposals.createScheduleWeightAdjustment(adjustment, proposalBasis);
                    return;
                } catch (RuntimeException failure) {
                    System.out.println("SEED_PROPOSAL_FALLBACK " + failure.getMessage());
                    seedStoredProposal(workout, exercise, decisionId, exercise.currentWeightKg(), to,
                            ProposalStorage.STATE_AWAITING, ProposalService.ORIGIN_ADAPTIVE_DECISION,
                            null, basis.evidenceRefs(), policy.version());
                    return;
                }
            }
        }
    }

    private static void seedAppliedAndReversal(String decisionId,
                                               List<ProposalService.WorkoutChoice> workouts) {
        ProposalService.WorkoutChoice workout = workouts.isEmpty() ? null : workouts.get(0);
        if (workout == null) {
            return;
        }
        ProposalService.ExerciseChoice exercise = null;
        for (ProposalService.ExerciseChoice candidate : workout.exercises()) {
            if ("卧推".equals(candidate.exerciseName())) {
                exercise = candidate;
                break;
            }
        }
        if (exercise == null) {
            return;
        }
        String evidence = "[\"SET:set-bench-0905\",\"SESSION:session-3\"]";
        String appliedId = seedStoredProposal(workout, exercise, decisionId, 100.0, 105.0,
                ProposalStorage.STATE_APPLIED, ProposalService.ORIGIN_ADAPTIVE_DECISION, null,
                List.of("SET:set-bench-0905"), "3.3");
        String reversalPayload = new ProposalService.ScheduleAdjustment(workout.workoutUuid(),
                exercise.exerciseName(), 105.0, 100.0, workout.revision() + 1, decisionId).toJson();
        new ProposalStorage().save(new ProposalStorage.StoredProposal("proposal:reversal",
                Database.DEFAULT_PROFILE_ID, ProposalService.KIND_SCHEDULE_WEIGHT, reversalPayload,
                ProposalStorage.sha256(reversalPayload), (long) (workout.revision() + 1),
                ProposalStorage.STATE_AWAITING,
                Instant.now().minus(1, ChronoUnit.DAYS).toString(), null, null, null, null,
                decisionId, goal.id(), goal.revision(), evidence, "3.3",
                ProposalService.ORIGIN_REVERSAL, appliedId));
    }

    private static String seedStoredProposal(ProposalService.WorkoutChoice workout,
                                           ProposalService.ExerciseChoice exercise,
                                           String decisionId, double from, double to, String state,
                                           String origin, String parentId, List<String> evidence,
                                           String policyVersion) {
        String payload = new ProposalService.ScheduleAdjustment(workout.workoutUuid(),
                exercise.exerciseName(), from, to, workout.revision(), decisionId).toJson();
        String evidenceJson = toJsonArray(evidence);
        String proposalId = ProposalStorage.STATE_APPLIED.equals(state)
                ? "proposal:applied"
                : "proposal:" + state.toLowerCase(Locale.ROOT) + ":" + decisionId;
        new ProposalStorage().save(new ProposalStorage.StoredProposal(
                proposalId,
                Database.DEFAULT_PROFILE_ID, ProposalService.KIND_SCHEDULE_WEIGHT, payload,
                ProposalStorage.sha256(payload), (long) workout.revision(), state,
                Instant.now().minus(2, ChronoUnit.DAYS).toString(),
                ProposalStorage.STATE_APPLIED.equals(state)
                        ? Instant.now().minus(2, ChronoUnit.DAYS).toString() : null,
                ProposalStorage.STATE_APPLIED.equals(state) ? "planned_workout" : null,
                ProposalStorage.STATE_APPLIED.equals(state) ? workout.workoutUuid() : null,
                null, decisionId, goal.id(), goal.revision(), evidenceJson, policyVersion,
                origin, parentId));
        return proposalId;
    }

    private static void seedOutcomes(String proposeId, String outcomeId, String now, LocalDate today) {
        OutcomePlan waiting = new OutcomePlan(2, 112.0, null, null, 2.0, 96.0,
                "dataset:capture@2026-11-28", OutcomePlan.EXECUTION_UNKNOWN,
                today.toString(), today.plusDays(28).toString(), null,
                List.of("SET:set-bench-0925", "SESSION:session-1"), "3.3");
        new AdaptiveDecisionStorage().saveOutcome(new OutcomeEvaluation("outcome:waiting",
                Database.DEFAULT_PROFILE_ID, proposeId, goal.id(), "strength_e1rm_kg", "UP", 4.0,
                today.toString(), today.plusDays(28).toString(), null, null,
                OutcomeEvaluation.WAITING, List.of(), "INSUFFICIENT",
                "Waiting for the observation window; no early conclusion.",
                List.of("WAITING_FOR_WINDOW", "EXECUTION_EVIDENCE_REQUIRED"), now, waiting));
        OutcomePlan met = new OutcomePlan(2, 112.0, null, null, 2.0, 96.0,
                "dataset:capture@2026-11-30", OutcomePlan.EXECUTION_APPLIED,
                today.minusDays(10).toString(), today.minusDays(2).toString(),
                today.minusDays(2).toString(),
                List.of("SET:set-bench-0905", "SESSION:session-3"), "3.3");
        new AdaptiveDecisionStorage().saveOutcome(new OutcomeEvaluation("outcome:met",
                Database.DEFAULT_PROFILE_ID, outcomeId, goal.id(), "strength_e1rm_kg", "UP", 4.0,
                today.minusDays(10).toString(), today.minusDays(2).toString(), 113.0,
                today.minusDays(2).toString(), OutcomeEvaluation.MET, List.of(), "FULL",
                "Observed 113 kg vs expected 112 kg; minimum meaningful change satisfied.",
                List.of("CAUSAL_ATTRIBUTION_REQUIRES_CONFOUNDER_CHECK"), now, met));
    }

    private static void seedTaskRuns(AdaptiveDecisionStorage storage, String profile, String now) {
        for (String key : List.of(AdaptiveLifecycleTaskKeys.BASELINE, AdaptiveLifecycleTaskKeys.OUTCOME,
                AdaptiveLifecycleTaskKeys.PROGRESS)) {
            storage.saveTaskRun(new AdaptiveTaskRun(key, profile, AdaptiveTaskRun.SUCCESS, 1,
                    now, now, now, null, "{\"detail\":\"seeded\"}"));
        }
    }

    private static final class AdaptiveLifecycleTaskKeys {
        static final String BASELINE = "baseline_refresh";
        static final String OUTCOME = "outcome_due";
        static final String PROGRESS = "goal_progress_refresh";
    }

    private static String toJsonArray(List<String> values) {
        StringBuilder builder = new StringBuilder("[");
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                builder.append(',');
            }
            builder.append('\"').append(values.get(i)).append('\"');
        }
        return builder.append(']').toString();
    }

    // ------------------------------------------------------------------
    // 界面与截图步骤
    // ------------------------------------------------------------------

    private static void buildView() {
        VolumeCalculator volume = new VolumeCalculator();
        IntensityCalculator intensity = new IntensityCalculator();
        FatigueEstimator fatigue = new FatigueEstimator();
        InjuryRiskAnalyzer risk = new InjuryRiskAnalyzer(volume, intensity, fatigue);
        ProgressAnalyzer progress = new ProgressAnalyzer(intensity, fatigue);
        PlanScoringService scoring = new PlanScoringService(volume, intensity, fatigue, risk);
        TrainingSuggestionEngine suggestion = new TrainingSuggestionEngine(volume, intensity,
                fatigue, progress);
        view = new MainView(plan, scoring, progress, fatigue, suggestion, risk);
        scene = new Scene(view, 1440, 900);
        stage = new Stage();
        stage.setScene(scene);
        stage.setTitle("AdaptiveCapture");
        stage.setWidth(1440);
        stage.setHeight(900);
        stage.show();
        styles.setMainScene(scene);
        steps.add(() -> sleep(1200));
        steps.add(() -> showAdaptive());
        steps.add(() -> sleep(800));

        String[][] languages = {{"zh", "CHINESE"}, {"en", "ENGLISH"}};
        String[][] themes = {{"day", "DAY_MODE"}, {"night", "NIGHT_MODE"},
                {"cool", "COOL_TONE"}, {"warm", "WARM_TONE"}};
        for (String[] language : languages) {
            steps.add(() -> LanguageManager.getInstance().setCurrentLanguage(
                    LanguageManager.Language.valueOf(language[1])));
            steps.add(() -> sleep(400));
            for (String[] theme : themes) {
                steps.add(() -> styles.setCurrentStyle(UIStyleManager.UIStyle.valueOf(theme[1])));
                steps.add(() -> UiScale.applyWithScale(scene, 100));
                steps.add(() -> resizeTo(1440, 900));
                steps.add(() -> showAdaptive());
                steps.add(() -> sleep(700));
                steps.add(AdaptiveCapture::scrollToTop);
                steps.add(() -> capture(language[0], theme[0], "1440x900", "adaptive", true, "two"));
            }
        }

        steps.add(() -> LanguageManager.getInstance().setCurrentLanguage(
                LanguageManager.Language.CHINESE));
        steps.add(() -> styles.setCurrentStyle(UIStyleManager.UIStyle.DAY_MODE));
        steps.add(() -> UiScale.applyWithScale(scene, 100));
        steps.add(() -> resizeTo(1024, 768));
        steps.add(() -> showAdaptive());
        steps.add(() -> sleep(700));
        steps.add(AdaptiveCapture::scrollToTop);
        steps.add(() -> capture("zh", "day", "1024x768", "adaptive-narrow", false, "single"));
        steps.add(() -> LanguageManager.getInstance().setCurrentLanguage(
                LanguageManager.Language.ENGLISH));
        steps.add(() -> styles.setCurrentStyle(UIStyleManager.UIStyle.NIGHT_MODE));
        steps.add(() -> sleep(500));
        steps.add(AdaptiveCapture::scrollToTop);
        steps.add(() -> capture("en", "night", "1024x768", "adaptive-narrow", false, "single"));

        steps.add(() -> LanguageManager.getInstance().setCurrentLanguage(
                LanguageManager.Language.CHINESE));
        steps.add(() -> styles.setCurrentStyle(UIStyleManager.UIStyle.DAY_MODE));
        steps.add(() -> resizeTo(1440, 900));
        steps.add(() -> showAdaptive());
        steps.add(() -> sleep(600));
        steps.add(() -> selectDecision("decision:hold"));
        steps.add(() -> scrollTo("#adaptive-decisions"));
        steps.add(() -> capture("zh", "day", "1440x900", "decision-selected", false, "two"));
        steps.add(() -> selectDecision("decision:draft"));
        steps.add(() -> setProposalTarget("102.5"));
        steps.add(() -> scrollTo("#adaptive-proposal-card"));
        steps.add(() -> capture("zh", "day", "1440x900", "proposal-compare", false, "two"));
        steps.add(() -> selectDecision("decision:propose"));
        steps.add(() -> scrollTo("#adaptive-proposal-card"));
        steps.add(() -> capture("zh", "day", "1440x900", "proposal-status", false, "two"));
        steps.add(() -> selectDecision("decision:outcome"));
        steps.add(() -> scrollTo("#adaptive-proposal-card"));
        steps.add(() -> capture("zh", "day", "1440x900", "proposal-reversal", false, "two"));
        steps.add(() -> scrollTo("#adaptive-outcome-card"));
        steps.add(() -> capture("zh", "day", "1440x900", "outcome-evaluation", false, "two"));
        steps.add(() -> scrollToTop());
        steps.add(stage::close);
    }

    private static void runStep(int index) {
        if (index >= steps.size()) {
            finish();
            return;
        }
        try {
            steps.get(index).run();
        } catch (Throwable failure) {
            failed++;
            rows.add("FAILED\t" + current + "\t" + failure);
            System.out.println("FAILED=" + current + "\t" + failure);
            failure.printStackTrace();
        }
        Platform.runLater(() -> runStep(index + 1));
    }

    private static void showAdaptive() {
        view.showPage("coach");
        view.showSubPage("adaptive");
    }

    private static void selectDecision(String decisionId) {
        for (Node node : scene.getRoot().lookupAll(".adaptive-decision-row")) {
            if (decisionId.equals(node.getUserData())) {
                ((Button) node).fire();
                scene.getRoot().applyCss();
                scene.getRoot().layout();
                sleep(300);
                return;
            }
        }
        throw new IllegalStateException("decision row not found: " + decisionId);
    }

    private static void setProposalTarget(String value) {
        Node node = scene.getRoot().lookup("#adaptive-proposal-target");
        if (!(node instanceof TextField field)) {
            throw new IllegalStateException("proposal target field not found");
        }
        field.setText(value);
        scene.getRoot().applyCss();
        scene.getRoot().layout();
        sleep(300);
    }

    private static void resizeTo(double width, double height) {
        if (stage == null || stage.getScene() == null) {
            return;
        }
        stage.setWidth(width);
        stage.setHeight(height);
        Parent root = stage.getScene().getRoot();
        root.resize(width, height);
        root.applyCss();
        root.layout();
        root.requestLayout();
        root.layout();
    }

    private static ScrollPane scrollAncestor(Node node) {
        Node cursor = node == null ? null : node.getParent();
        while (cursor != null) {
            if (cursor instanceof ScrollPane scrollPane) {
                return scrollPane;
            }
            cursor = cursor.getParent();
        }
        return null;
    }

    private static void scrollTo(String selector) {
        Node target = scene.getRoot().lookup(selector);
        if (target == null) {
            throw new IllegalStateException("scroll target not found: " + selector);
        }
        ScrollPane scrollPane = scrollAncestor(target);
        if (scrollPane == null || scrollPane.getContent() == null) {
            return;
        }
        Node content = scrollPane.getContent();
        javafx.geometry.Bounds targetScene = target.localToScene(target.getBoundsInLocal());
        javafx.geometry.Bounds targetContent = content.sceneToLocal(targetScene);
        double contentHeight = content.getLayoutBounds().getHeight();
        double viewportHeight = scrollPane.getViewportBounds().getHeight();
        double scrollable = Math.max(1, contentHeight - viewportHeight);
        double value = Math.max(0, Math.min(1, (targetContent.getMinY() - 40) / scrollable));
        scrollPane.setVvalue(value);
        scene.getRoot().applyCss();
        scene.getRoot().layout();
        sleep(300);
    }

    private static void scrollToTop() {
        for (Node node : scene.getRoot().lookupAll(".scroll-pane")) {
            if (node instanceof ScrollPane scrollPane) {
                scrollPane.setVvalue(0);
                scrollPane.setHvalue(0);
            }
        }
        scene.getRoot().applyCss();
        scene.getRoot().layout();
    }

    private static void capture(String language, String theme, String size, String shot,
                                boolean strict, String expectedLayout) {
        current = language + "/" + theme + "/" + size + "/" + shot;
        String file = language + "-" + theme + "-" + size + "-" + shot + ".png";
        long start = System.currentTimeMillis();
        try {
            Parent root = scene.getRoot();
            root.applyCss();
            root.layout();
            WritableImage image = root.snapshot(null, null);
            BufferedImage buffered = toBuffered(image);
            String note = analyze(buffered, strict);
            save(buffered, out.resolve(file));
            String layout = layoutLabel();
            boolean layoutOk = expectedLayout == null || expectedLayout.equals(layout);
            if (!layoutOk) {
                failed++;
                rows.add("FAILED\t" + language + "\t" + theme + "\t" + size + "\t" + shot
                        + "\tlayout=" + layout + " expected=" + expectedLayout);
                System.out.println("FAILED=" + file + " layout=" + layout + " expected="
                        + expectedLayout);
            }
            boolean blankImage = note.startsWith("BLANK");
            if (blankImage) {
                blank++;
            }
            String status = blankImage ? "BLANK" : !layoutOk ? "FAILED" : "OK";
            if ("OK".equals(status)) {
                okCount++;
            }
            long ms = System.currentTimeMillis() - start;
            rows.add(String.format(Locale.ROOT, "%s\t%s\t%s\t%s\t%s\t%s\t%s\t%dms",
                    status, language, theme, size, shot, layout, note, ms));
            if ("OK".equals(status)) {
                System.out.println("SNAP=OK\t" + file + "\t" + layout + "\t" + note);
            } else if (blankImage) {
                System.out.println("SNAP=BLANK\t" + file + "\t" + layout + "\t" + note);
            } else {
                System.out.println("SNAP=FAILED\t" + file + "\t" + layout + "\t" + note);
            }
            total++;
        } catch (Throwable failure) {
            failed++;
            rows.add("FAILED\t" + current + "\t" + failure);
            System.out.println("FAILED=" + file + "\t" + failure);
            failure.printStackTrace();
        }
    }

    private static String layoutLabel() {
        Node goalCard = scene.getRoot().lookup("#adaptive-goal-card");
        Node decisionCard = scene.getRoot().lookup("#adaptive-decisions");
        if (goalCard == null || decisionCard == null) {
            return "unknown";
        }
        double goalX = goalCard.localToScene(goalCard.getBoundsInLocal()).getMinX();
        double decisionX = decisionCard.localToScene(decisionCard.getBoundsInLocal()).getMinX();
        return Math.abs(goalX - decisionX) < 40 ? "single" : "two";
    }

    private static BufferedImage toBuffered(WritableImage image) {
        int width = (int) image.getWidth();
        int height = (int) image.getHeight();
        BufferedImage buffered = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        PixelReader reader = image.getPixelReader();
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                buffered.setRGB(x, y, reader.getArgb(x, y));
            }
        }
        return buffered;
    }

    private static String analyze(BufferedImage image, boolean strict) {
        Set<Integer> colors = new HashSet<>();
        long count = 0;
        double sum = 0;
        double sumSq = 0;
        for (int y = 0; y < image.getHeight(); y += 2) {
            for (int x = 0; x < image.getWidth(); x += 2) {
                int rgb = image.getRGB(x, y) & 0xFFFFFF;
                if (colors.size() < 8192) {
                    colors.add(rgb);
                }
                int r = (rgb >> 16) & 0xFF;
                int g = (rgb >> 8) & 0xFF;
                int b = rgb & 0xFF;
                double l = (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255.0;
                sum += l;
                sumSq += l * l;
                count++;
            }
        }
        double mean = sum / count;
        double variance = Math.max(0, sumSq / count - mean * mean);
        double sd = Math.sqrt(variance);
        int minColors = strict ? 96 : 24;
        boolean ok = colors.size() >= minColors && sd >= 0.015 && mean > 0.02 && mean < 0.985;
        return (ok ? "OK" : "BLANK") + String.format(Locale.ROOT,
                "(colors=%d,mean=%.3f,sd=%.3f)", colors.size(), mean, sd);
    }

    private static void save(BufferedImage image, Path path) {
        try {
            ImageIO.write(image, "png", path.toFile());
        } catch (Exception failure) {
            failed++;
            rows.add("FAILED\t" + path + "\t" + failure);
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static void finish() {
        try (PrintWriter writer = new PrintWriter(Files.newBufferedWriter(
                out.resolve("manifest.tsv"), StandardCharsets.UTF_8))) {
            writer.println("status\tlang\ttheme\tsize\tshot\tlayout\tpixels\tcost");
            for (String row : rows) {
                writer.println(row);
            }
        } catch (Exception failure) {
            failure.printStackTrace();
        }
        String summary = "TOTAL=" + total + "\nSNAP=" + okCount + "\nBLANK=" + blank
                + "\nFAILED=" + failed + "\n";
        try {
            Files.writeString(out.resolve("summary.txt"), summary, StandardCharsets.UTF_8);
        } catch (Exception failure) {
            failure.printStackTrace();
        }
        System.out.print(summary);
        Platform.exit();
        System.exit(blank > 0 || failed > 0 ? 1 : 0);
    }
}