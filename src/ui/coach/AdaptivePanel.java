package ui.coach;

import application.ProposalService;
import application.ProposalService.ApplyOutcome;
import application.adaptive.AdaptiveDecisionService;
import application.adaptive.AdaptiveLifecycleService;
import application.adaptive.AdaptivePolicy;
import application.adaptive.AdaptiveTaskRun;
import application.adaptive.DecisionEvent;
import application.adaptive.GoalProgress;
import application.adaptive.GoalState;
import application.adaptive.OutcomeEvaluation;
import application.adaptive.PersonalBaseline;
import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import model.Exercise;
import model.TrainingPlan;
import service.PlannedWorkoutStore;
import storage.Database;
import ui.AlertSink;
import ui.Toast;
import ui.components.ConfirmDialog;
import ui.components.InlineError;
import ui.components.PageHeader;
import ui.components.SectionHeader;
import ui.design.ThemeTokens;
import ui.motion.Motion;
import util.LanguageManager;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * 3.3 自适应闭环产品化面板：目标 → 进度 → 策略 → 决策历史 → 提案 → 结果评价。
 *
 * <p>这是 MainView 已有的接缝（构造签名保持不变）；所有计划修改仍由 ProposalService 执行，
 * 面板只调用受控服务并把结构化结果如实展示。数据不足、未执行、冲突、失败都不伪装成功。</p>
 *
 * <p>响应式：宽度 ≥ 900 双列（左目标/策略，右决策/提案/结果），更窄单列；
 * 外层滚动由 MainView 的 PageLayout 提供，本面板不再嵌套 ScrollPane。</p>
 */
public final class AdaptivePanel implements AdaptiveGoalWorkspace.Host,
        AdaptivePolicySection.Host, AdaptiveDecisionSection.Host,
        AdaptiveProposalSection.Host, AdaptiveOutcomeSection.Host {

    private static final double TWO_COLUMN_MIN_WIDTH = 900;
    private static final long LIFECYCLE_THROTTLE_MS = 60_000L;
    private static final String PROFILE = Database.DEFAULT_PROFILE_ID;
    /** 截图/测试可关闭后台任务，避免异步写库与画面竞争。 */
    public static final String AUTO_LIFECYCLE_DISABLED_PROPERTY =
            "fitnessanalyzer.adaptive.autoLifecycle.disabled";

    private final Supplier<Scene> ownerScene;
    private final TrainingPlan plan;
    private final AlertSink alertSink;
    private final AdaptiveDecisionService decisions;
    private final AdaptiveLifecycleService lifecycle;
    private final ProposalService proposals;
    private final LanguageManager language = LanguageManager.getInstance();
    private final AdaptiveSelection selection = new AdaptiveSelection();

    private final VBox root = new VBox(ThemeTokens.Spacing.LG);
    private final PageHeader header = new PageHeader("", "");
    private final Button refreshButton = new Button();
    private final VBox lifecycleBox = new VBox(ThemeTokens.Spacing.XS);
    private final SectionHeader lifecycleHeader = new SectionHeader("");
    private final Label lifecycleStatus = new Label();
    private final VBox lifecycleRuns = new VBox(ThemeTokens.Spacing.XS);
    private final InlineError loadError;
    private final GridPane layout = new GridPane();
    private final VBox leftColumn = new VBox(ThemeTokens.Spacing.LG);
    private final VBox rightColumn = new VBox(ThemeTokens.Spacing.LG);
    private final AdaptiveOverviewSection overviewSection;
    private final AdaptiveGoalWorkspace goalSection;
    private final AdaptivePolicySection policySection;
    private final AdaptiveDecisionSection decisionSection;
    private final AdaptiveProposalSection proposalSection;
    private final AdaptiveOutcomeSection outcomeSection;
    private final boolean autoLifecycle;

    private boolean twoColumn;
    private boolean animated;
    private boolean lifecycleRunning;
    private long lastLifecycleAt;
    private String lifecycleError = "";

    private GoalState goal;
    private GoalProgress goalProgress;
    private PersonalBaseline baseline;
    private boolean baselineExpired;
    private AdaptivePolicy policy;
    private List<DecisionEvent> history = List.of();
    private DecisionEvent selected;
    private List<PlannedWorkoutStore.ScheduledWorkout> schedule = List.of();
    private List<ProposalService.WorkoutChoice> workoutChoices = List.of();
    private List<ProposalService.ProposalView> selectedProposals = List.of();
    private List<OutcomeEvaluation> selectedOutcomes = List.of();
    private List<AdaptiveTaskRun> taskRuns = List.of();

    /** MainView 使用的构造签名保持不变；生产环境自动运行一次生命周期任务。 */
    public AdaptivePanel(Supplier<Scene> ownerScene, TrainingPlan plan, AlertSink alertSink) {
        this(ownerScene, plan, alertSink, !Boolean.getBoolean(AUTO_LIFECYCLE_DISABLED_PROPERTY));
    }

    /** 测试/截图可用：关闭自动后台任务，保证数据与选择可重复。 */
    public AdaptivePanel(Supplier<Scene> ownerScene, TrainingPlan plan, AlertSink alertSink,
                         boolean autoLifecycle) {
        this.ownerScene = ownerScene;
        this.plan = plan;
        this.alertSink = alertSink;
        this.autoLifecycle = autoLifecycle;
        this.decisions = new AdaptiveDecisionService();
        this.lifecycle = new AdaptiveLifecycleService(decisions);
        this.proposals = new ProposalService();
        this.loadError = new InlineError("", AdaptiveCards.text("adaptive.refresh"), this::refresh);
        this.overviewSection = new AdaptiveOverviewSection(new AdaptiveOverviewSection.Host() {
            @Override
            public void selectDecision(String id) {
                AdaptivePanel.this.selectDecision(id);
            }

            @Override
            public void evaluateGoal() {
                AdaptivePanel.this.evaluateGoal();
            }
        });
        this.goalSection = new AdaptiveGoalWorkspace(this);
        this.policySection = new AdaptivePolicySection(this);
        this.decisionSection = new AdaptiveDecisionSection(this);
        this.proposalSection = new AdaptiveProposalSection(this, ownerScene);
        this.outcomeSection = new AdaptiveOutcomeSection(this);
        build();
    }

    public Node getView() {
        return root;
    }

    // ------------------------------------------------------------------
    // 构建 / 响应式
    // ------------------------------------------------------------------

    private void build() {
        root.setId("adaptive-root");
        root.getStyleClass().add("adaptive-panel");
        root.setMaxWidth(Double.MAX_VALUE);
        header.setId("adaptive-header");
        refreshButton.setId("adaptive-refresh");
        refreshButton.getStyleClass().setAll("modern-button", "button-default");
        refreshButton.setMinWidth(90);
        refreshButton.setOnAction(event -> refresh());
        header.setActions(refreshButton);

        lifecycleBox.setId("adaptive-lifecycle");
        lifecycleBox.getStyleClass().add("adaptive-lifecycle");
        lifecycleStatus.setWrapText(true);
        lifecycleStatus.getStyleClass().add("adaptive-lifecycle-status");
        lifecycleRuns.setFillWidth(true);
        lifecycleBox.getChildren().addAll(lifecycleHeader, lifecycleStatus, lifecycleRuns);

        loadError.setVisible(false);
        loadError.setManaged(false);

        leftColumn.getChildren().addAll(goalSection.getView(), policySection.getView());
        rightColumn.getChildren().addAll(overviewSection.getTimelineView(),
                decisionSection.getView(), proposalSection.getView(), outcomeSection.getView());
        leftColumn.setMaxWidth(Double.MAX_VALUE);
        rightColumn.setMaxWidth(Double.MAX_VALUE);
        leftColumn.setFillWidth(true);
        rightColumn.setFillWidth(true);

        layout.setId("adaptive-grid");
        layout.setHgap(ThemeTokens.Spacing.LG);
        layout.setVgap(ThemeTokens.Spacing.LG);
        layout.setMaxWidth(Double.MAX_VALUE);

        root.getChildren().addAll(header, loadError, overviewSection.getSummaryView(), lifecycleBox,
                layout);
        applyResponsive(0);
        root.widthProperty().addListener((obs, oldValue, newValue) ->
                applyResponsive(newValue == null ? 0 : newValue.doubleValue()));
        language.currentLanguageProperty().addListener((obs, oldValue, newValue) -> updateTexts());
        updateTexts();
    }

    private void applyResponsive(double width) {
        boolean wantTwo = width >= TWO_COLUMN_MIN_WIDTH;
        if (wantTwo == twoColumn && !layout.getChildren().isEmpty()) {
            return;
        }
        twoColumn = wantTwo;
        layout.getChildren().clear();
        layout.getColumnConstraints().clear();
        if (twoColumn) {
            ColumnConstraints left = new ColumnConstraints();
            left.setPercentWidth(42);
            ColumnConstraints right = new ColumnConstraints();
            right.setPercentWidth(58);
            layout.getColumnConstraints().addAll(left, right);
            layout.add(leftColumn, 0, 0);
            layout.add(rightColumn, 1, 0);
            GridPane.setHgrow(leftColumn, Priority.ALWAYS);
            GridPane.setHgrow(rightColumn, Priority.ALWAYS);
        } else {
            ColumnConstraints single = new ColumnConstraints();
            single.setPercentWidth(100);
            layout.getColumnConstraints().add(single);
            layout.add(leftColumn, 0, 0);
            layout.add(rightColumn, 0, 1);
            GridPane.setHgrow(leftColumn, Priority.ALWAYS);
            GridPane.setHgrow(rightColumn, Priority.ALWAYS);
        }
    }

    /** 是否处于双列布局（截图/冒烟测试用）。 */
    public boolean isTwoColumn() {
        return twoColumn;
    }

    /** 当前选中的决策 id；refresh 后应保持不变。 */
    public String selectedDecisionId() {
        return selection.decisionId();
    }

    // ------------------------------------------------------------------
    // 刷新 / 渲染
    // ------------------------------------------------------------------

    /** 页面进入或手动刷新：读取目标/决策/提案/结果并重绘；保留已选决策。 */
    public void refresh() {
        reload(true);
    }

    /** 语言切换或测试调用：只重绘，不重新读库。 */
    public void updateTexts() {
        header.setTitle(language.getString("adaptive.title"));
        header.setSubtitle(language.getString("adaptive.subtitle"));
        refreshButton.setText(language.getString("adaptive.refresh"));
        lifecycleHeader.setTitle(language.getString("adaptive.lifecycle.title"));
        renderAll();
    }

    private void reload(boolean allowLifecycle) {
        try {
            LocalDate today = LocalDate.now();
            goal = decisions.activeGoal(PROFILE).orElse(null);
            schedule = loadSchedule();
            baseline = goal == null ? null : decisions.latestBaseline(goal).orElse(null);
            baselineExpired = baseline != null && decisions.isExpired(baseline, today);
            goalProgress = goal == null ? null : decisions.progress(goal, plan, schedule, today);
            policy = goal == null ? null : decisions.activePolicy(PROFILE, goal.goalType())
                    .orElseGet(() -> decisions.defaultPolicy(PROFILE, goal.goalType()));
            history = goal == null ? List.of() : decisions.history(PROFILE, goal.id());
            selection.ensureDecision(history);
            selected = selectedDecision(history);
            workoutChoices = safeUpcomingWorkouts(today);
            selectedProposals = selected == null ? List.of()
                    : proposals.proposalsForDecision(selected.id());
            selectedOutcomes = selected == null ? List.of() : decisions.outcomes(selected.id());
            taskRuns = safeTaskRuns();
            clearLoadError();
            renderAll();
            if (!animated) {
                animated = true;
                Motion.pageIn(root);
            }
            if (allowLifecycle) {
                runLifecycleAsync();
            }
        } catch (RuntimeException failure) {
            showLoadError(failure.getMessage() == null ? failure.toString() : failure.getMessage());
        }
    }

    private void renderAll() {
        int awaiting = selectedProposals == null ? 0 : (int) selectedProposals.stream()
                .filter(proposal -> "AWAITING_CONFIRMATION".equals(proposal.state())).count();
        overviewSection.renderSummary(goal, goalProgress, selected, awaiting);
        overviewSection.renderTimeline(history, selected, selectedProposals, selectedOutcomes);
        goalSection.render(goal, goalProgress, baseline, baselineExpired);
        policySection.render(goal, policy);
        decisionSection.render(goal != null, history, selected);
        proposalSection.render(selected, goal, policy, workoutChoices, selectedProposals);
        outcomeSection.render(selected, goal != null, selectedOutcomes);
        renderLifecycle();
    }

    private DecisionEvent selectedDecision(List<DecisionEvent> list) {
        String id = selection.decisionId();
        if (id != null) {
            for (DecisionEvent event : list) {
                if (event.id().equals(id)) {
                    return event;
                }
            }
        }
        return list.isEmpty() ? null : list.get(0);
    }

    private List<PlannedWorkoutStore.ScheduledWorkout> loadSchedule() {
        return PlannedWorkoutStore.loadScheduled(plan.getName());
    }

    private List<ProposalService.WorkoutChoice> safeUpcomingWorkouts(LocalDate today) {
        try {
            return proposals.upcomingWorkouts(today, 20);
        } catch (RuntimeException failure) {
            return List.of();
        }
    }

    private List<AdaptiveTaskRun> safeTaskRuns() {
        try {
            return lifecycle.taskRuns(PROFILE);
        } catch (RuntimeException failure) {
            return List.of();
        }
    }

    private void showLoadError(String message) {
        loadError.setMessage(AdaptiveCards.text("adaptive.error") + " " + message);
        loadError.setVisible(true);
        loadError.setManaged(true);
        Toast.error(ownerScene.get(), AdaptiveCards.text("adaptive.error") + " " + message);
    }

    private void clearLoadError() {
        loadError.setVisible(false);
        loadError.setManaged(false);
    }

    // ------------------------------------------------------------------
    // 后台生命周期
    // ------------------------------------------------------------------

    private void runLifecycleAsync() {
        if (!autoLifecycle || lifecycleRunning) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastLifecycleAt < LIFECYCLE_THROTTLE_MS) {
            return;
        }
        lastLifecycleAt = now;
        lifecycleRunning = true;
        lifecycleError = "";
        renderLifecycle();
        final TrainingPlan currentPlan = plan;
        CompletableFuture.runAsync(() -> {
            try {
                List<PlannedWorkoutStore.ScheduledWorkout> live =
                        PlannedWorkoutStore.loadScheduled(currentPlan.getName());
                lifecycle.runNow(PROFILE, currentPlan, live, LocalDate.now());
                List<AdaptiveTaskRun> runs = lifecycle.taskRuns(PROFILE);
                Platform.runLater(() -> {
                    lifecycleRunning = false;
                    taskRuns = runs;
                    renderLifecycle();
                });
            } catch (RuntimeException failure) {
                String message = failure.getMessage() == null ? failure.toString() : failure.getMessage();
                Platform.runLater(() -> {
                    lifecycleRunning = false;
                    lifecycleError = message;
                    renderLifecycle();
                });
            }
        });
    }

    private void renderLifecycle() {
        lifecycleHeader.setTitle(language.getString("adaptive.lifecycle.title"));
        lifecycleRuns.getChildren().clear();
        if (lifecycleRunning) {
            lifecycleStatus.setText(language.getString("adaptive.lifecycle.running"));
            lifecycleStatus.getStyleClass().removeAll("adaptive-lifecycle-error");
        } else if (!lifecycleError.isBlank()) {
            lifecycleStatus.setText(language.getString("adaptive.lifecycle.error") + " " + lifecycleError);
            if (!lifecycleStatus.getStyleClass().contains("adaptive-lifecycle-error")) {
                lifecycleStatus.getStyleClass().add("adaptive-lifecycle-error");
            }
        } else if (taskRuns.isEmpty()) {
            lifecycleStatus.setText(language.getString("adaptive.lifecycle.none"));
            lifecycleStatus.getStyleClass().removeAll("adaptive-lifecycle-error");
        } else {
            lifecycleStatus.setText("");
            lifecycleStatus.getStyleClass().removeAll("adaptive-lifecycle-error");
        }
        int shown = 0;
        for (AdaptiveTaskRun run : taskRuns) {
            if (shown >= 3) {
                break;
            }
            lifecycleRuns.getChildren().add(lifecycleRunRow(run));
            shown++;
        }
        if (!lifecycleRunning && taskRuns.isEmpty() && lifecycleError.isBlank()) {
            lifecycleRuns.getChildren().add(AdaptiveCards.note(language.getString("adaptive.lifecycle.none.detail")));
        }
    }

    private Node lifecycleRunRow(AdaptiveTaskRun run) {
        Label task = new Label(AdaptiveCards.lifecycleTask(run.taskKey()));
        task.getStyleClass().add("adaptive-lifecycle-task");
        Label status = AdaptiveCards.badge(AdaptiveCards.lifecycleStatus(run.status()),
                lifecycleTone(run.status()));
        Label when = new Label(run.lastFinishedAt() == null ? ""
                : AdaptiveCards.dateTime(run.lastFinishedAt()));
        when.getStyleClass().add("adaptive-lifecycle-time");
        Label attempts = new Label(AdaptiveCards.text("adaptive.lifecycle.attempts", run.attempts()));
        attempts.getStyleClass().add("adaptive-lifecycle-time");
        javafx.scene.layout.HBox row = AdaptiveCards.line(task, status, when, attempts);
        if (run.lastError() != null && !run.lastError().isBlank()) {
            Label error = new Label(run.lastError());
            error.getStyleClass().add("adaptive-lifecycle-error");
            error.setWrapText(true);
            VBox box = new VBox(2, row, error);
            return box;
        }
        return row;
    }

    private static AdaptiveCards.Tone lifecycleTone(String status) {
        return switch (status == null ? "" : status) {
            case AdaptiveTaskRun.SUCCESS -> AdaptiveCards.Tone.SUCCESS;
            case AdaptiveTaskRun.FAILED -> AdaptiveCards.Tone.DANGER;
            case AdaptiveTaskRun.RUNNING -> AdaptiveCards.Tone.WARNING;
            default -> AdaptiveCards.Tone.NEUTRAL;
        };
    }

    // ------------------------------------------------------------------
    // 目标 / 策略 / 决策
    // ------------------------------------------------------------------

    @Override
    public boolean saveGoal(GoalState value) {
        try {
            decisions.saveGoal(value);
            Toast.success(ownerScene.get(), AdaptiveCards.text("adaptive.saved"));
            reload(false);
            return true;
        } catch (RuntimeException failure) {
            showError(failure.getMessage() == null ? AdaptiveCards.text("adaptive.error")
                    : failure.getMessage());
            return false;
        }
    }

    @Override
    public void evaluateGoal() {
        if (goal == null) {
            showError(AdaptiveCards.text("adaptive.decisions.noGoal"));
            return;
        }
        try {
            DecisionEvent event = decisions.evaluate(goal.id(), plan, schedule, LocalDate.now());
            selection.selectDecision(event.id());
            reload(false);
            Toast.success(ownerScene.get(), AdaptiveCards.text("adaptive.progress.evaluated",
                    AdaptiveCards.action(event.action())));
        } catch (RuntimeException failure) {
            showError(failure.getMessage() == null ? AdaptiveCards.text("adaptive.error")
                    : failure.getMessage());
        }
    }

    @Override
    public void generateBaseline() {
        if (goal == null) {
            showError(AdaptiveCards.text("adaptive.decisions.noGoal"));
            return;
        }
        try {
            Optional<PersonalBaseline> generated = decisions.generateBaseline(goal, plan, schedule,
                    LocalDate.now());
            reload(false);
            if (generated.isPresent()) {
                Toast.success(ownerScene.get(), AdaptiveCards.text("adaptive.baseline.saved"));
            } else {
                Toast.error(ownerScene.get(), AdaptiveCards.text("adaptive.baseline.unavailable"));
            }
        } catch (RuntimeException failure) {
            showError(failure.getMessage() == null ? AdaptiveCards.text("adaptive.error")
                    : failure.getMessage());
        }
    }

    @Override
    public void resetPolicy() {
        if (goal == null) {
            showError(AdaptiveCards.text("adaptive.decisions.noGoal"));
            return;
        }
        if (!ConfirmDialog.show(ownerScene.get(),
                AdaptiveCards.text("adaptive.policy.reset.confirm.title"),
                AdaptiveCards.text("adaptive.policy.reset.confirm.body"),
                AdaptiveCards.text("adaptive.policy.reset"), AdaptiveCards.text("button.cancel"))) {
            return;
        }
        try {
            decisions.savePolicy(decisions.defaultPolicy(PROFILE, goal.goalType()));
            reload(false);
            Toast.success(ownerScene.get(), AdaptiveCards.text("adaptive.policy.reset.done"));
        } catch (RuntimeException failure) {
            showError(failure.getMessage() == null ? AdaptiveCards.text("adaptive.error")
                    : failure.getMessage());
        }
    }

    @Override
    public void selectDecision(String id) {
        selection.selectDecision(id);
        reload(false);
    }

    @Override
    public void selectLatestProposable() {
        if (goal == null) {
            showError(AdaptiveCards.text("adaptive.decisions.noGoal"));
            return;
        }
        for (DecisionEvent event : history) {
            if ("PROPOSE_CHANGE".equals(event.action()) && !AdaptiveDecisionSection.expired(event)) {
                selection.selectDecision(event.id());
                reload(false);
                return;
            }
        }
        showInfo(AdaptiveCards.text("adaptive.proposal.noProposableDecision"));
    }

    @Override
    public List<Exercise> planExercises() {
        return plan.getExercises();
    }

    // ------------------------------------------------------------------
    // 提案
    // ------------------------------------------------------------------

    @Override
    public void createProposal(String workoutUuid, String exerciseName, double toWeightKg) {
        DecisionEvent current = requireSelectedIntervention();
        decisions.createProposal(current.id(), proposals, workoutUuid, exerciseName, toWeightKg);
        reload(false);
    }

    @Override
    public ApplyOutcome applyProposal(String proposalId) {
        DecisionEvent current = requireSelectedIntervention();
        ApplyOutcome outcome = decisions.acceptProposal(current.id(), proposals, proposalId, "USER");
        reload(false);
        return outcome;
    }

    @Override
    public void rejectProposal(String proposalId) {
        DecisionEvent current = requireSelectedIntervention();
        decisions.rejectProposal(current.id(), proposals, proposalId, "USER_REJECTED_PROPOSAL");
        reload(false);
    }

    @Override
    public void createReversal() {
        DecisionEvent current = requireSelectedIntervention();
        decisions.createReversal(proposals, current.id());
        reload(false);
    }

    private DecisionEvent requireSelectedIntervention() {
        DecisionEvent current = selected;
        if (current == null) {
            throw new IllegalStateException(AdaptiveCards.text("adaptive.decisions.selectHint"));
        }
        if (!"PROPOSE_CHANGE".equals(current.action())) {
            throw new IllegalStateException(AdaptiveCards.text("adaptive.proposal.notProposable"));
        }
        return current;
    }

    // ------------------------------------------------------------------
    // 结果评价
    // ------------------------------------------------------------------

    @Override
    public OutcomeEvaluation recordOutcome(Double observedValue, List<String> confounders) {
        DecisionEvent current = requireSelectedIntervention();
        OutcomeEvaluation outcome = decisions.recordOutcome(current.id(), observedValue,
                LocalDate.now().toString(), confounders);
        selectedOutcomes = decisions.outcomes(current.id());
        reload(false);
        return outcome;
    }

    @Override
    public int evaluateDueOutcomes() {
        int count = decisions.evaluateDueOutcomes(PROFILE, plan, schedule, LocalDate.now()).size();
        reload(false);
        return count;
    }

    // ------------------------------------------------------------------
    // 反馈
    // ------------------------------------------------------------------

    @Override
    public void showInfo(String message) {
        Toast.show(ownerScene.get(), message);
    }

    @Override
    public void showSuccess(String message) {
        Toast.success(ownerScene.get(), message);
    }

    @Override
    public void showError(String message) {
        String text = message == null || message.isBlank() ? AdaptiveCards.text("adaptive.error") : message;
        Toast.error(ownerScene.get(), text);
    }
}