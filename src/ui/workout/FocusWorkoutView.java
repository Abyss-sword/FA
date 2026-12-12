package ui.workout;

import application.workout.WorkoutLaunchContext;
import application.workout.WorkoutSessionModel;
import application.workout.WorkoutSessionModel.Action;
import application.workout.WorkoutSessionModel.LastPerformance;
import application.workout.WorkoutSessionModel.Progress;
import application.workout.WorkoutSessionModel.SetEntry;
import application.workout.WorkoutSessionModel.SetState;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.event.EventHandler;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Dialog;
import javafx.scene.control.DialogEvent;
import javafx.scene.control.Label;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Separator;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.util.Duration;
import model.TrainingPlan;
import model.TrainingSession;
import model.TrainingSet;
import service.PlannedWorkoutStore;
import service.RpeRules;
import ui.AlertSink;
import ui.StyleSupport;
import ui.Toast;
import util.AppLog;
import util.AppPreferences;
import util.DateFormats;
import util.ExerciseDisplay;
import util.LanguageManager;
import util.Units;

import java.text.MessageFormat;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 专注训练工作区（M1-06 / TR-02b）。
 *
 * <p>独立模态对话框：顶栏显示名称/日期/进度/保存结束/退出；左侧动作队列；中部当前动作的
 * 组表；底部固定休息条 + 添加一组 + 会话 RPE。所有状态与规则都在
 * {@link WorkoutSessionModel}，本类只负责 JavaFX 呈现与草稿读写（{@link DraftStore}）。
 *
 * <p>关键行为：
 * <ul>
 *   <li>组行默认 PLANNED；填实际重量/次数后按回车或点「完成」→ COMPLETED，立即保存草稿、自动开始休息，
 *       焦点跳到下一组；当前动作做完后自动切到下一个还有待完成组的动作；</li>
 *   <li>输入错误在该组下方就地提示并标红出错的输入框，不弹窗；</li>
 *   <li>撤销按组 id 只影响该组（E2E-03）；跳过有明确状态且不落库；</li>
 *   <li>「保存并结束」用 {@code RpeRules.parseSessionOrUnrecorded} 会话 RPE，调用方保存成功后清草稿；</li>
 *   <li>退出三选一：继续训练 / 保存草稿退出 / 丢弃本次（丢弃二次确认）；</li>
 *   <li>打开时优先恢复同一「计划 + 日期」草稿；休息倒计时按墙钟结束时刻计算，切后台可恢复。</li>
 * </ul>
 *
 * <p>不依赖 {@code MainView}：草稿通过 {@link DraftStore} 注入，保存结束只返回
 * {@link Result}，由调用方落库并在成功后清草稿。
 */
public final class FocusWorkoutView {

    /**
     * 保存并结束的返回值。
     *
     * @param date     训练日期
     * @param session  只含已完成组的训练会话（组级 RPE/RIR 未填为 null）
     * @param clientId 会话稳定 clientId（幂等保存用）
     * @param draftKey 草稿键；调用方保存成功后用它清草稿
     */
    public record Result(LocalDate date, TrainingSession session, String clientId, String draftKey,
                         String legacyDraftKey) {
        /** 兼容旧调用：没有旧版草稿键。 */
        public Result(LocalDate date, TrainingSession session, String clientId, String draftKey) {
            this(date, session, clientId, draftKey, null);
        }
    }

    private static final String DRAFT_KEY_PREFIX = "focus";
    private static final String REST_SECONDS_KEY = "workout.rest.seconds";
    private static final int DEFAULT_REST_SECONDS = 90;
    private static final List<Integer> REST_CHOICES = List.of(30, 60, 90, 120, 180);

    private final Scene ownerScene;
    private final TrainingPlan plan;
    private final AlertSink alertSink;
    private final DraftStore draftStore;
    private final LanguageManager language = LanguageManager.getInstance();
    private final WorkoutSessionModel model;
    private final WorkoutLaunchContext launchContext;
    private final String draftKey;
    /** 旧版按「计划+日期」的草稿键；仅用于兼容读取/成功后清理，不作为新写入键。 */
    private final String legacyDraftKey;
    private final boolean restoredFromDraft;

    private final Label progressLabel = new Label();
    private final Label volumeLabel = new Label();
    private final VBox queueBox = new VBox(6);
    private final VBox setsBox = new VBox(8);
    private final Label currentExerciseLabel = new Label();
    private final Label targetLabel = new Label();
    private final Label lastPerformanceLabel = new Label();
    private final Label restCountdownLabel = new Label();
    private final ComboBox<Integer> restCombo = new ComboBox<>();
    private final TextField sessionRpeField = new TextField();
    private final Button startRestButton = new Button();
    private final Button skipRestButton = new Button();
    /** 底部提示行：下一步提示或保存前的错误，不弹窗。 */
    private final Label messageLabel = new Label();
    /** 3.2：RIR/RPE 等高级参数默认收起，减少训练中的视觉噪音。 */
    private final javafx.beans.property.BooleanProperty advancedVisible =
            new javafx.beans.property.SimpleBooleanProperty(false);
    private Button saveButton;
    /** 当前待完成组的重量输入框；刷新后把焦点放回这里，保证可以连续回车记录。 */
    private TextField currentWeightField;
    private boolean focusCurrentAfterRefresh;
    /** 3.2.1：刚完成的组 id，用于真实完成后的 220ms 脉冲反馈。 */
    private long justCompletedSetId = -1;

    private Dialog<Result> dialog;
    private Timeline restTimeline;
    private boolean resultReady;
    private boolean discarded;
    /** 保存/丢弃后程序化关闭时跳过「继续/保存草稿/丢弃」拦截。 */
    private boolean bypassCloseRequest;

    private FocusWorkoutView(Scene ownerScene, TrainingPlan plan, AlertSink alertSink,
                             DraftStore draftStore, WorkoutSessionModel model,
                             WorkoutLaunchContext launchContext, String draftKey,
                             String legacyDraftKey, boolean restoredFromDraft) {
        this.ownerScene = ownerScene;
        this.plan = plan;
        this.alertSink = alertSink;
        this.draftStore = draftStore;
        this.model = model;
        this.launchContext = launchContext;
        this.draftKey = draftKey;
        this.legacyDraftKey = legacyDraftKey;
        this.restoredFromDraft = restoredFromDraft;
    }

    /**
     * 打开专注训练工作区（模态）。
     *
     * @param ownerScene 宿主场景，可为 null（样式回退到全局/资源文件）
     * @param plan       训练计划，不能为空
     * @param alertSink  统一弹窗回调
     * @param draftStore 草稿读写端口，可为 null（禁用草稿）
     * @return 用户「保存并结束」时返回结果；保存草稿退出/丢弃/关闭窗口时返回空
     */
    public static Optional<Result> show(Scene ownerScene, TrainingPlan plan,
                                        AlertSink alertSink, DraftStore draftStore) {
        if (plan == null) {
            throw new IllegalArgumentException("训练计划不能为 null");
        }
        return show(ownerScene, plan, alertSink, draftStore,
                WorkoutLaunchContext.free(plan.getName(), LocalDate.now()));
    }

    /**
     * 兼容旧入口：按 UUID 回读日程后启动。新生产代码必须直接传
     * {@link WorkoutLaunchContext}（含用户实际选中的日程对象），避免回查期间来源/处方漂移。
     */
    public static Optional<Result> show(Scene ownerScene, TrainingPlan plan,
                                        AlertSink alertSink, DraftStore draftStore,
                                        String sourceWorkoutUuid, int sourcePrescriptionRevision) {
        if (plan == null) {
            throw new IllegalArgumentException("训练计划不能为 null");
        }
        if (sourceWorkoutUuid == null || sourceWorkoutUuid.isBlank()) {
            return show(ownerScene, plan, alertSink, draftStore,
                    WorkoutLaunchContext.free(plan.getName(), LocalDate.now()));
        }
        PlannedWorkoutStore.ScheduledWorkout selected = PlannedWorkoutStore
                .findByUuid(sourceWorkoutUuid)
                .filter(workout -> workout.revision() == sourcePrescriptionRevision)
                .orElseThrow(() -> new IllegalArgumentException(
                        "训练日程不存在或 revision 已变化：" + sourceWorkoutUuid));
        return show(ownerScene, plan, alertSink, draftStore,
                WorkoutLaunchContext.scheduled(selected, LocalDate.now()));
    }

    /**
     * 生产入口（Beta）：完整来源上下文。草稿按来源隔离；只有同一来源（UUID+revision，或自由训练）
     * 的草稿才会恢复，绝不在打开另一日程时恢复错误草稿。旧版按日期键的草稿仅在来源完全匹配时迁移读取。
     */
    public static Optional<Result> show(Scene ownerScene, TrainingPlan plan,
                                        AlertSink alertSink, DraftStore draftStore,
                                        WorkoutLaunchContext context) {
        if (plan == null) {
            throw new IllegalArgumentException("训练计划不能为 null");
        }
        if (context == null) {
            throw new IllegalArgumentException("训练启动上下文不能为 null");
        }
        if (!plan.getName().equals(context.planName())) {
            throw new IllegalArgumentException("训练上下文属于其他计划：" + context.planName());
        }
        String draftKey = context.draftKey();
        String legacyKey = WorkoutLaunchContext.legacyDraftKey(plan.getName(), context.trainingDate());
        String payload = loadDraftQuietly(draftStore, draftKey);
        String loadedKey = payload == null || payload.isBlank() ? null : draftKey;
        if (loadedKey == null && !legacyKey.equals(draftKey)) {
            String legacyPayload = loadDraftQuietly(draftStore, legacyKey);
            if (legacyPayload != null && !legacyPayload.isBlank()) {
                WorkoutSessionModel candidate = WorkoutSessionModel.fromDraftPayload(plan, legacyPayload);
                if (sameSource(context, candidate)
                        && context.trainingDate().equals(candidate.date())) {
                    payload = legacyPayload;
                    loadedKey = legacyKey;
                }
            }
        }
        boolean restored = loadedKey != null;
        WorkoutSessionModel model;
        if (restored) {
            model = WorkoutSessionModel.fromDraftPayload(plan, payload);
            if (!sameSource(context, model)) {
                // 双保险：键/内容不一致时按来源重建，不把其他来源的训练带到本次。
                model = WorkoutSessionModel.fromContext(plan, context);
                restored = false;
            }
        } else {
            model = WorkoutSessionModel.fromContext(plan, context);
        }
        FocusWorkoutView view = new FocusWorkoutView(ownerScene, plan,
                alertSink == null ? (type, titleKey, messageKey, args) -> { } : alertSink,
                draftStore, model, context, draftKey, legacyKey, restored);
        return view.showDialog();
    }

    private static boolean sameSource(WorkoutLaunchContext context, WorkoutSessionModel model) {
        return model.matchesSource(context.sourceWorkoutUuid(), context.sourcePrescriptionRevision());
    }

    /** 旧版草稿键规则（仅保留读取兼容）：{@code focus:计划名:日期}。 */
    public static String draftKey(String planName, LocalDate date) {
        return WorkoutLaunchContext.legacyDraftKey(planName, date);
    }

    // ------------------------------------------------------------------
    // 对话框搭建
    // ------------------------------------------------------------------

    private Optional<Result> showDialog() {
        dialog = new Dialog<>();
        dialog.setTitle(text("focus.dialog.title"));
        dialog.setHeaderText(text("focus.dialog.header"));
        StyleSupport.applyDialogStyles(dialog, ownerScene);
        dialog.setResizable(true);
        dialog.getDialogPane().setPrefSize(1120, 780);
        dialog.getDialogPane().setMinWidth(760);
        dialog.getDialogPane().setContent(buildContent());

        EventHandler<DialogEvent> chromeShown = dialog.getOnShown();
        dialog.setOnShown(event -> {
            if (chromeShown != null) {
                chromeShown.handle(event);
            }
            interceptHeaderClose();
            ensureRestTimeline();
            focusCurrentAfterRefresh = true;
            refreshAll();
        });
        dialog.setOnCloseRequest(event -> {
            if (bypassCloseRequest || resultReady || discarded) {
                return;
            }
            event.consume();
            requestExit();
        });
        dialog.setOnHidden(event -> {
            stopRestTimeline();
            if (!resultReady && !discarded) {
                persistDraft();
            }
        });

        if (restoredFromDraft && ownerScene != null) {
            Platform.runLater(() -> Toast.show(ownerScene, text("focus.draft.restored")));
        }
        refreshAll();
        ensureRestTimeline();
        return dialog.showAndWait();
    }

    private Node buildContent() {
        BorderPane root = new BorderPane();
        root.setPadding(new Insets(16, 18, 12, 18));
        root.setTop(buildTopBar());
        root.setCenter(buildMainArea());
        root.setBottom(buildBottomBar());
        return root;
    }

    private Node buildTopBar() {
        Label titleLabel = new Label(model.title() == null || model.title().isBlank()
                ? text("focus.dialog.title") : model.title());
        titleLabel.getStyleClass().add("label-dialog-title");
        titleLabel.setWrapText(true);
        titleLabel.setMaxWidth(560);

        Label dateLabel = new Label(dateText());
        dateLabel.getStyleClass().add("label-info");
        progressLabel.getStyleClass().add("focus-progress");
        volumeLabel.getStyleClass().add("label-info");
        FlowPane infoRow = new FlowPane(14, 4, progressLabel, volumeLabel, dateLabel);
        infoRow.setAlignment(Pos.CENTER_LEFT);

        VBox infoBox = new VBox(4, titleLabel, infoRow);
        infoBox.setMaxWidth(600);

        // 训练进行中，主操作是「完成当前组」；所有组处理完后才把「保存并结束」升为主按钮
        saveButton = button("focus.save.finish", "button-default");
        saveButton.setId("focus-save");
        saveButton.setOnAction(event -> finishSession());
        Button exitButton = button("focus.exit", "button-quiet");
        exitButton.setId("focus-exit");
        exitButton.setOnAction(event -> requestExit());
        javafx.scene.control.ToggleButton advancedToggle = new javafx.scene.control.ToggleButton(text("focus.advanced"));
        advancedToggle.getStyleClass().addAll("modern-button", "button-quiet", "focus-advanced-toggle");
        advancedToggle.setFocusTraversable(false);
        advancedToggle.selectedProperty().bindBidirectional(advancedVisible);
        HBox actions = new HBox(10, advancedToggle, saveButton, exitButton);
        actions.setAlignment(Pos.CENTER_RIGHT);

        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox top = new HBox(12, infoBox, spacer, actions);
        top.setAlignment(Pos.CENTER_LEFT);
        top.setPadding(new Insets(0, 0, 10, 0));
        return top;
    }

    private Node buildMainArea() {
        ScrollPane queueScroll = new ScrollPane(buildQueuePane());
        queueScroll.setFitToWidth(true);
        queueScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        queueScroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        queueScroll.setPrefWidth(240);
        queueScroll.setMinWidth(170);
        queueScroll.setMaxWidth(280);

        ScrollPane setsScroll = new ScrollPane(buildExercisePane());
        setsScroll.setFitToWidth(true);
        setsScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        setsScroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        HBox.setHgrow(setsScroll, Priority.ALWAYS);
        setsScroll.setMaxWidth(Double.MAX_VALUE);

        HBox main = new HBox(16, queueScroll, setsScroll);
        main.setPadding(new Insets(4, 0, 8, 0));
        return main;
    }

    private Node buildQueuePane() {
        Label title = new Label(text("focus.queue.title"));
        title.getStyleClass().add("label-bold-13");
        queueBox.setFillWidth(true);
        VBox pane = new VBox(8, title, queueBox);
        pane.setPadding(new Insets(4, 6, 4, 0));
        return pane;
    }

    private Node buildExercisePane() {
        currentExerciseLabel.getStyleClass().add("label-dialog-title");
        currentExerciseLabel.setWrapText(true);
        currentExerciseLabel.setMaxWidth(Double.MAX_VALUE);
        targetLabel.getStyleClass().add("label-info");
        lastPerformanceLabel.getStyleClass().add("label-info");
        lastPerformanceLabel.setWrapText(true);
        lastPerformanceLabel.setMaxWidth(Double.MAX_VALUE);
        setsBox.setFillWidth(true);
        VBox pane = new VBox(8, currentExerciseLabel, targetLabel, lastPerformanceLabel, setsBox);
        pane.setPadding(new Insets(4, 8, 4, 4));
        return pane;
    }

    private Node buildBottomBar() {
        Button addSetButton = button("focus.button.add.set", "button-default");
        addSetButton.setOnAction(event -> addSetForCurrent());

        // 休息倒计时是训练时离屏幕最远也要看得见的数字，用大号等宽数字
        restCountdownLabel.getStyleClass().add("focus-rest-countdown");
        restCountdownLabel.setText(formatCountdown(0));
        restCountdownLabel.setMinWidth(Region.USE_PREF_SIZE);

        restCombo.getItems().setAll(REST_CHOICES);
        int preferred = readPreferredRestSeconds();
        restCombo.getSelectionModel().select(Integer.valueOf(preferred));
        restCombo.valueProperty().addListener((observable, oldValue, newValue) -> {
            if (newValue != null) {
                model.setLastRestSeconds(newValue);
                AppPreferences.setInt(REST_SECONDS_KEY, newValue);
            }
        });

        startRestButton.setText(text("focus.button.start.rest"));
        startRestButton.getStyleClass().addAll("modern-button", "button-default");
        startRestButton.setMinWidth(Region.USE_PREF_SIZE);
        startRestButton.setOnAction(event -> startRestFromCombo());
        skipRestButton.setText(text("focus.button.skip.rest"));
        skipRestButton.getStyleClass().addAll("modern-button", "button-quiet");
        skipRestButton.setMinWidth(Region.USE_PREF_SIZE);
        skipRestButton.setOnAction(event -> {
            model.stopRest();
            restCountdownLabel.setText(formatCountdown(0));
            persistDraft();
            refreshRestControls();
        });

        Label restTitle = new Label(text("focus.rest.title"));
        restTitle.getStyleClass().add("label-info");
        Label restUnit = new Label(text("focus.rest.unit"));
        restUnit.getStyleClass().add("label-info");
        VBox restClock = new VBox(0, restTitle, restCountdownLabel);
        restClock.setMinWidth(Region.USE_PREF_SIZE);
        FlowPane restRow = new FlowPane(10, 6, restClock, restCombo, restUnit,
                startRestButton, skipRestButton, addSetButton);
        restRow.setAlignment(Pos.CENTER_LEFT);

        sessionRpeField.setPromptText(text("focus.rpe.prompt"));
        sessionRpeField.setPrefWidth(110);
        sessionRpeField.setText(model.sessionRpeText());
        sessionRpeField.textProperty().addListener((observable, oldValue, newValue) ->
                sessionRpeField.getStyleClass().remove("field-invalid"));
        Label rpeLabel = new Label(text("focus.rpe.label"));
        Label rpeHint = new Label(text("focus.rpe.hint"));
        rpeHint.getStyleClass().add("label-info");
        FlowPane rpeRow = new FlowPane(10, 6, rpeLabel, sessionRpeField, rpeHint);
        rpeRow.setAlignment(Pos.CENTER_LEFT);

        messageLabel.getStyleClass().add("focus-message");
        messageLabel.setWrapText(true);
        messageLabel.setMaxWidth(Double.MAX_VALUE);
        messageLabel.setVisible(false);
        messageLabel.setManaged(false);

        VBox bottom = new VBox(6, new Separator(), messageLabel, restRow, rpeRow);
        bottom.setPadding(new Insets(8, 0, 0, 0));
        return bottom;
    }

    // ------------------------------------------------------------------
    // 刷新
    // ------------------------------------------------------------------

    private void refreshAll() {
        refreshHeader();
        refreshQueue();
        refreshExercise();
        refreshRestControls();
        refreshSaveEmphasis();
    }

    private void refreshHeader() {
        Progress progress = model.progress();
        progressLabel.setText(format("focus.progress", progress.completedSets(),
                progress.plannedSets(), progress.percent()));
        volumeLabel.setText(format("focus.volume", Units.formatVolume(model.totalVolume())));
    }

    /** 所有组都已完成或跳过后，「保存并结束」才成为这一屏的主按钮。 */
    private void refreshSaveEmphasis() {
        if (saveButton == null) {
            return;
        }
        boolean ready = allSetsHandled();
        saveButton.getStyleClass().removeAll("button-primary", "button-default");
        saveButton.getStyleClass().add(ready ? "button-primary" : "button-default");
    }

    private boolean allSetsHandled() {
        Progress progress = model.progress();
        return progress.completedSets() > 0
                && progress.completedSets() + progress.skippedSets() >= progress.plannedSets();
    }

    private void refreshQueue() {
        queueBox.getChildren().clear();
        if (model.actions().isEmpty()) {
            Label empty = new Label(text("focus.empty.queue"));
            empty.setWrapText(true);
            empty.getStyleClass().add("label-info");
            queueBox.getChildren().add(empty);
            return;
        }
        for (Action action : model.actions()) {
            String progressText = action.completedSets() + "/" + action.plannedSets()
                    + (action.skippedSets() > 0
                    ? "  ·  " + format("focus.queue.skip", action.skippedSets()) : "");
            Button item = new Button(format("focus.queue.item.compact",
                    action.index() + 1, displayName(action.exerciseName())) + "   " + progressText);
            item.setTooltip(new Tooltip(format("focus.queue.item",
                    action.index() + 1, displayName(action.exerciseName()),
                    action.completedSets(), action.plannedSets(), action.skippedSets())));
            item.getStyleClass().addAll("modern-button", "focus-queue-item");
            if (action.current()) {
                item.getStyleClass().add("focus-queue-current");
            }
            if (action.plannedSets() > 0
                    && action.completedSets() + action.skippedSets() >= action.plannedSets()) {
                item.getStyleClass().add("focus-queue-done");
            }
            item.setWrapText(false);
            item.setMaxWidth(Double.MAX_VALUE);
            item.setAlignment(Pos.CENTER_LEFT);
            item.setMinWidth(120);
            item.setOnAction(event -> {
                model.selectExercise(action.exerciseName());
                focusCurrentAfterRefresh = true;
                refreshAll();
            });
            queueBox.getChildren().add(item);
        }
    }

    private void refreshExercise() {
        setsBox.getChildren().clear();
        currentWeightField = null;
        Optional<Action> current = model.currentAction();
        if (current.isEmpty()) {
            currentExerciseLabel.setText(text("focus.empty.queue"));
            targetLabel.setText("");
            lastPerformanceLabel.setText("");
            return;
        }
        Action action = current.get();
        currentExerciseLabel.setText(displayName(action.exerciseName()));
        targetLabel.setText(targetSummary(action));
        lastPerformanceLabel.setText(lastPerformanceText(action.exerciseName()));

        List<SetEntry> entries = model.entriesFor(action.exerciseName());
        if (entries.isEmpty()) {
            Label empty = new Label(text("focus.empty.sets"));
            empty.setWrapText(true);
            empty.getStyleClass().add("label-info");
            setsBox.getChildren().add(empty);
            return;
        }
        long currentId = firstPendingId(entries);
        for (SetEntry entry : entries) {
            setsBox.getChildren().add(buildSetRow(entry, entry.id() == currentId));
        }
        if (focusCurrentAfterRefresh) {
            focusCurrentAfterRefresh = false;
            TextField target = currentWeightField;
            if (target != null) {
                Platform.runLater(() -> {
                    target.requestFocus();
                    target.selectAll();
                });
            } else if (saveButton != null && allSetsHandled()) {
                Platform.runLater(saveButton::requestFocus);
            }
        }
    }

    /** 当前动作里第一组还没完成也没跳过的组；没有时返回 -1。 */
    private static long firstPendingId(List<SetEntry> entries) {
        for (SetEntry entry : entries) {
            if (isPending(entry)) {
                return entry.id();
            }
        }
        return -1;
    }

    private static boolean isPending(SetEntry entry) {
        return entry.state() == SetState.PLANNED || entry.state() == SetState.DRAFT;
    }

    /**
     * 一组一行：序号、目标、重量 × 次数、RIR、RPE、完成按钮；撤销/跳过/热身/删除收进「更多」菜单。
     *
     * @param current 是否是当前要做的那一组（突出显示，完成按钮为主按钮）
     */
    private Node buildSetRow(SetEntry entry, boolean current) {
        boolean done = entry.state() == SetState.COMPLETED;
        boolean skipped = entry.state() == SetState.SKIPPED;

        Label ordinal = new Label(String.valueOf(entry.ordinal()));
        ordinal.setMinWidth(22);
        ordinal.setAlignment(Pos.CENTER);
        ordinal.getStyleClass().add("focus-set-ordinal");

        Label target = new Label(targetText(entry));
        target.getStyleClass().add("label-info");
        target.setMinWidth(84);
        target.setMaxWidth(140);
        target.setWrapText(true);

        TextField weightField = new TextField(prefillWeight(entry));
        weightField.setPromptText(Units.weightUnit());
        weightField.setPrefWidth(84);
        weightField.getStyleClass().add("focus-number-field");
        Label unit = new Label(Units.weightUnit());
        unit.getStyleClass().add("label-info");
        unit.setMinWidth(Region.USE_PREF_SIZE);
        Label times = new Label("×");
        times.getStyleClass().add("label-info");
        times.setMinWidth(Region.USE_PREF_SIZE);
        TextField repsField = new TextField(prefillReps(entry));
        repsField.setPromptText(text("focus.column.reps"));
        repsField.setPrefWidth(64);
        repsField.getStyleClass().add("focus-number-field");
        TextField rirField = new TextField(formatOptionalNumber(entry.rir()));
        rirField.setPromptText("RIR");
        rirField.setPrefWidth(58);
        TextField rpeField = new TextField(formatOptionalNumber(entry.rpe()));
        rpeField.setPromptText("RPE");
        rpeField.setPrefWidth(58);
        for (TextField advancedField : new TextField[]{rirField, rpeField}) {
            advancedField.visibleProperty().bind(advancedVisible);
            advancedField.managedProperty().bind(advancedVisible);
        }

        Label error = new Label();
        error.getStyleClass().add("focus-set-error");
        error.setWrapText(true);
        error.setVisible(false);
        error.setManaged(false);

        Button completeButton = button(done ? "focus.button.update" : "focus.button.complete",
                current ? "button-primary" : "button-default");
        completeButton.setId("focus-complete-set");
        Runnable submit = () -> completeRow(entry, weightField, repsField, rirField, rpeField, error);
        completeButton.setOnAction(event -> submit.run());
        // 回车即完成：四个输入框里任意一个按回车都提交这一组
        for (TextField field : new TextField[] {weightField, repsField, rirField, rpeField}) {
            field.setOnAction(event -> submit.run());
            field.textProperty().addListener((observable, oldValue, newValue) -> {
                field.getStyleClass().remove("field-invalid");
                error.setVisible(false);
                error.setManaged(false);
            });
        }

        MenuItem warmupItem = new MenuItem(text(entry.isWarmup()
                ? "focus.menu.warmup.off" : "focus.menu.warmup.on"));
        warmupItem.setOnAction(event -> {
            model.setWarmup(entry.id(), !entry.isWarmup());
            persistDraft();
            refreshAll();
        });
        MenuItem skipItem = new MenuItem(text("focus.button.skip"));
        skipItem.setDisable(skipped);
        skipItem.setOnAction(event -> {
            model.skipSet(entry.id());
            persistDraft();
            advanceToNextPending();
        });
        MenuItem undoItem = new MenuItem(text("focus.button.undo"));
        undoItem.setDisable(isPending(entry));
        undoItem.setOnAction(event -> {
            model.undoSet(entry.id());
            model.stopRest();
            persistDraft();
            focusCurrentAfterRefresh = true;
            refreshAll();
        });
        MenuItem removeItem = new MenuItem(text("focus.button.remove.set"));
        removeItem.setOnAction(event -> {
            model.removeSet(entry.id());
            persistDraft();
            focusCurrentAfterRefresh = true;
            refreshAll();
        });
        MenuButton more = new MenuButton("⋯", null, warmupItem, skipItem, undoItem, removeItem);
        more.getStyleClass().addAll("modern-button", "button-quiet", "focus-set-more");
        more.setTooltip(new Tooltip(text("focus.button.more")));
        more.setAccessibleText(text("focus.button.more"));
        more.setMinWidth(Region.USE_PREF_SIZE);

        FlowPane line = new FlowPane(8, 6, ordinal, target, weightField, unit, times, repsField,
                rirField, rpeField, completeButton, more);
        line.setAlignment(Pos.CENTER_LEFT);
        if (entry.isWarmup()) {
            Label tag = new Label(text("focus.set.type.warmup"));
            tag.getStyleClass().add("focus-tag");
            tag.setMinWidth(Region.USE_PREF_SIZE);
            line.getChildren().add(tag);
        }
        if (done || skipped) {
            Label stateLabel = new Label(stateText(entry.state()));
            stateLabel.getStyleClass().add(done ? "focus-state-done" : "focus-state-skipped");
            stateLabel.setMinWidth(Region.USE_PREF_SIZE);
            line.getChildren().add(stateLabel);
        }

        VBox row = new VBox(4, line, error);
        row.setMaxWidth(Double.MAX_VALUE);
        row.getStyleClass().add("focus-set-row");
        if (current) {
            row.getStyleClass().add("focus-set-row-current");
            currentWeightField = weightField;
        } else if (done) {
            row.getStyleClass().add("focus-set-row-done");
        } else if (skipped) {
            row.getStyleClass().add("focus-set-row-skipped");
        }

        MenuItem contextRemove = new MenuItem(text("focus.button.remove.set"));
        contextRemove.setOnAction(removeItem.getOnAction());
        ContextMenu contextMenu = new ContextMenu(contextRemove);
        StyleSupport.transparentPopup(contextMenu);
        row.setOnContextMenuRequested(event -> contextMenu.show(row, event.getScreenX(), event.getScreenY()));
        if (done && entry.id() == justCompletedSetId) {
            justCompletedSetId = -1;
            javafx.application.Platform.runLater(() -> ui.motion.Motion.pulse(row));
        }
        return row;
    }

    private void refreshRestControls() {
        long now = System.currentTimeMillis();
        boolean resting = model.isResting(now);
        skipRestButton.setDisable(!resting);
        startRestButton.setDisable(false);
        if (resting) {
            restCountdownLabel.setText(formatCountdown(model.restSecondsRemaining(now)));
        }
        markResting(resting);
    }

    /** 休息进行中时倒计时用强调色，结束后回到普通文字色。 */
    private void markResting(boolean resting) {
        restCountdownLabel.getStyleClass().remove("focus-rest-countdown-active");
        if (resting) {
            restCountdownLabel.getStyleClass().add("focus-rest-countdown-active");
        }
    }

    // ------------------------------------------------------------------
    // 组操作
    // ------------------------------------------------------------------

    /**
     * 完成（或更新）一组。输入有误时标红对应输入框并在该组下方说明，不弹窗；
     * 首次完成后自动开始休息，并把焦点移到下一组待完成的组。
     */
    private void completeRow(SetEntry entry, TextField weightField, TextField repsField,
                             TextField rirField, TextField rpeField, Label error) {
        Double weightDisplay = parseWeight(weightField, entry);
        if (weightDisplay == null) {
            showRowError(weightField, error, "focus.error.invalid.weight");
            return;
        }
        Integer reps = parsePositiveInt(repsField.getText());
        if (reps == null) {
            showRowError(repsField, error, "focus.error.invalid.reps");
            return;
        }
        Double rir;
        try {
            rir = parseOptionalRange(rirField.getText());
        } catch (IllegalArgumentException invalid) {
            showRowError(rirField, error, "focus.error.invalid.rir");
            return;
        }
        Double rpe;
        try {
            rpe = parseOptionalRange(rpeField.getText());
        } catch (IllegalArgumentException invalid) {
            showRowError(rpeField, error, "focus.error.invalid.set.rpe");
            return;
        }
        double storageWeight = Units.weightToStorage(weightDisplay);
        boolean alreadyCompleted = entry.state() == SetState.COMPLETED;
        try {
            if (alreadyCompleted) {
                model.editSet(entry.id(), storageWeight, reps, rir, rpe);
            } else {
                model.completeSet(entry.id(), storageWeight, reps, rir, rpe);
            }
        } catch (IllegalArgumentException invalid) {
            showRowError(weightField, error, "focus.error.invalid.set");
            return;
        }
        persistDraft();
        if (alreadyCompleted) {
            // 修改已完成的组：只更新数值，不重新开始休息
            justCompletedSetId = entry.id();
            refreshAll();
            return;
        }
        justCompletedSetId = entry.id();
        advanceToNextPending();
        startRest(restCombo.getValue() == null ? readPreferredRestSeconds() : restCombo.getValue());
    }

    /** 当前动作没有待完成的组时，切到下一个还有待完成组的动作；全部处理完则提示可以保存。 */
    private void advanceToNextPending() {
        focusCurrentAfterRefresh = true;
        boolean pendingHere = firstPendingId(model.entriesFor(model.currentExerciseName())) >= 0;
        if (pendingHere) {
            hideMessage();
        } else {
            Action next = null;
            for (Action action : model.actions()) {
                if (action.completedSets() + action.skippedSets() < action.plannedSets()) {
                    next = action;
                    break;
                }
            }
            if (next != null) {
                model.selectExercise(next.exerciseName());
                showMessage(format("focus.next.exercise", displayName(next.exerciseName())), false);
            } else if (model.completedSetCount() > 0) {
                showMessage(text("focus.all.done"), false);
            }
        }
        refreshAll();
    }

    private void showRowError(TextField field, Label error, String messageKey) {
        markFieldInvalid(field);
        error.setText(text(messageKey));
        error.setVisible(true);
        error.setManaged(true);
        field.requestFocus();
        field.selectAll();
    }

    private static void markFieldInvalid(TextField field) {
        if (!field.getStyleClass().contains("field-invalid")) {
            field.getStyleClass().add("field-invalid");
        }
    }

    private void showMessage(String message, boolean error) {
        messageLabel.setText(message);
        messageLabel.getStyleClass().remove("focus-message-error");
        if (error) {
            messageLabel.getStyleClass().add("focus-message-error");
        }
        messageLabel.setVisible(true);
        messageLabel.setManaged(true);
    }

    private void hideMessage() {
        messageLabel.setVisible(false);
        messageLabel.setManaged(false);
    }

    private void addSetForCurrent() {
        String exerciseName = model.currentExerciseName();
        if (exerciseName.isEmpty()) {
            showMessage(text("focus.empty.queue"), true);
            return;
        }
        model.addSet(exerciseName);
        persistDraft();
        focusCurrentAfterRefresh = true;
        refreshAll();
    }

    private void startRestFromCombo() {
        int seconds = restCombo.getValue() == null
                ? readPreferredRestSeconds() : restCombo.getValue();
        startRest(seconds);
    }

    private void startRest(int seconds) {
        model.startRest(seconds, System.currentTimeMillis());
        ensureRestTimeline();
        persistDraft();
        refreshRestControls();
    }

    private void ensureRestTimeline() {
        if (restTimeline != null) {
            return;
        }
        restTimeline = new Timeline(new KeyFrame(Duration.seconds(1), event -> tickRest()));
        restTimeline.setCycleCount(Timeline.INDEFINITE);
        restTimeline.play();
    }

    private void stopRestTimeline() {
        if (restTimeline != null) {
            restTimeline.stop();
            restTimeline = null;
        }
    }

    private void tickRest() {
        long now = System.currentTimeMillis();
        if (model.isResting(now)) {
            restCountdownLabel.setText(formatCountdown(model.restSecondsRemaining(now)));
            skipRestButton.setDisable(false);
            markResting(true);
            return;
        }
        if (model.restEndsAtEpochMs() != null) {
            model.stopRest();
            restCountdownLabel.setText(text("focus.rest.done"));
            skipRestButton.setDisable(true);
            markResting(false);
            persistDraft();
            beep();
        }
    }

    private static void beep() {
        try {
            java.awt.Toolkit.getDefaultToolkit().beep();
        } catch (Exception ignored) {
            // 无桌面音频时忽略
        }
    }

    // ------------------------------------------------------------------
    // 保存 / 退出
    // ------------------------------------------------------------------

    private void finishSession() {
        if (model.completedSetCount() <= 0) {
            showMessage(text("focus.error.no.completed"), true);
            return;
        }
        String rpeText = sessionRpeField.getText();
        // 填了但不在 1–10 内：以前会被悄悄当成「未记录」存下去，现在先指出来
        if (rpeText != null && !rpeText.isBlank() && RpeRules.parse(rpeText).isEmpty()) {
            markFieldInvalid(sessionRpeField);
            showMessage(text("focus.error.invalid.rpe"), true);
            sessionRpeField.requestFocus();
            return;
        }
        double sessionRpe = RpeRules.parseSessionOrUnrecorded(rpeText);
        model.setSessionRpeText(rpeText);
        TrainingSession session;
        try {
            session = model.toTrainingSession(sessionRpe);
        } catch (IllegalArgumentException invalid) {
            markFieldInvalid(sessionRpeField);
            showMessage(text("focus.error.invalid.rpe"), true);
            sessionRpeField.requestFocus();
            return;
        }
        persistDraft();
        resultReady = true;
        bypassCloseRequest = true;
        stopRestTimeline();
        dialog.setResult(new Result(model.date(), session, model.clientId(), draftKey,
                legacyDraftKey == null || legacyDraftKey.equals(draftKey) ? null : legacyDraftKey));
        dialog.close();
    }

    private void requestExit() {
        if (dialog == null) {
            return;
        }
        ButtonType continueType = new ButtonType(text("focus.exit.continue"),
                ButtonBar.ButtonData.CANCEL_CLOSE);
        ButtonType saveDraftType = new ButtonType(text("focus.exit.save.draft"),
                ButtonBar.ButtonData.OTHER);
        ButtonType discardType = new ButtonType(text("focus.exit.discard"),
                ButtonBar.ButtonData.OTHER);
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
        alert.setTitle(text("focus.exit.title"));
        alert.setHeaderText(text("focus.exit.header"));
        alert.getButtonTypes().setAll(continueType, saveDraftType, discardType);
        StyleSupport.applyAlertStyles(alert, ownerScene);
        Optional<ButtonType> choice = alert.showAndWait();
        if (choice.isEmpty() || choice.get() == continueType) {
            return;
        }
        if (choice.get() == discardType) {
            if (!confirmDiscard()) {
                return;
            }
            discarded = true;
            clearDraft();
            stopRestTimeline();
            closeWithoutResult();
            return;
        }
        persistDraft();
        stopRestTimeline();
        closeWithoutResult();
    }

    /**
     * 关闭模态训练对话框但不保存会话。JavaFX 在 showAndWait 嵌套循环里
     * {@code Dialog.hide()} 可能不结束外层循环；直接隐藏对话框窗口可稳定返回。
     */
    private void closeWithoutResult() {
        bypassCloseRequest = true;
        if (dialog == null) {
            return;
        }
        javafx.stage.Window window = dialog.getDialogPane().getScene() == null
                ? null : dialog.getDialogPane().getScene().getWindow();
        if (window != null) {
            window.hide();
        } else {
            dialog.hide();
        }
    }

    private boolean confirmDiscard() {
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION);
        confirm.setTitle(text("alert.title.confirm"));
        confirm.setHeaderText(text("focus.discard.header"));
        confirm.setContentText(text("focus.discard.message"));
        StyleSupport.applyAlertStyles(confirm, ownerScene);
        return confirm.showAndWait()
                .map(type -> type.getButtonData() == ButtonBar.ButtonData.OK_DONE)
                .orElse(false);
    }

    /** 把自定义标题栏的关闭按钮改为走「继续 / 保存草稿 / 丢弃」确认。 */
    private void interceptHeaderClose() {
        if (dialog == null) {
            return;
        }
        Node closeNode = dialog.getDialogPane().lookup(".dialog-window-close");
        if (closeNode instanceof Button closeButton) {
            closeButton.setOnAction(event -> requestExit());
        }
    }

    private void persistDraft() {
        if (draftStore == null) {
            return;
        }
        model.setSessionRpeText(sessionRpeField.getText());
        try {
            draftStore.save(draftKey, model.toDraftPayload());
        } catch (RuntimeException failure) {
            AppLog.warn("保存专注训练草稿失败：" + failure.getMessage());
        }
    }

    private void clearDraft() {
        if (draftStore == null) {
            return;
        }
        try {
            draftStore.clear(draftKey);
        } catch (RuntimeException failure) {
            AppLog.warn("清除专注训练草稿失败：" + failure.getMessage());
        }
    }

    // ------------------------------------------------------------------
    // 显示辅助
    // ------------------------------------------------------------------

    /** 计划日期与实际训练日期不同时明确分开显示；相同时保持原来的单日期文案。 */
    private String dateText() {
        LocalDate planned = model.sourcePlannedDate();
        if (planned != null && !planned.equals(model.date())) {
            return format("focus.date.planned.actual", DateFormats.display(planned),
                    DateFormats.display(model.date()));
        }
        return format("focus.date", DateFormats.display(model.date()));
    }

    private String targetSummary(Action action) {
        List<SetEntry> entries = model.entriesFor(action.exerciseName());
        Integer reps = null;
        Double weight = null;
        for (SetEntry entry : entries) {
            if (entry.targetReps() != null) {
                reps = entry.targetReps();
            }
            if (entry.targetWeightKg() != null) {
                weight = entry.targetWeightKg();
            }
        }
        if (reps != null && weight != null) {
            return format("focus.target", entries.size(), reps,
                    Units.formatWeightCompact(Units.weightToDisplay(weight)), Units.weightUnit());
        }
        if (reps != null) {
            return format("focus.target.reps", entries.size(), reps);
        }
        return format("focus.target.sets", entries.size());
    }

    private String targetText(SetEntry entry) {
        Integer reps = entry.targetReps();
        Double weight = entry.targetWeightKg();
        if (reps != null && weight != null) {
            return format("focus.set.target",
                    Units.formatWeightCompact(Units.weightToDisplay(weight)),
                    Units.weightUnit(), reps);
        }
        if (reps != null) {
            return format("focus.set.target.reps", reps);
        }
        if (weight != null) {
            return format("focus.set.target.weight",
                    Units.formatWeightCompact(Units.weightToDisplay(weight)),
                    Units.weightUnit());
        }
        return text("focus.set.target.unknown");
    }

    private String lastPerformanceText(String exerciseName) {
        Optional<LastPerformance> last = model.lastPerformance(exerciseName);
        if (last.isEmpty()) {
            return text("focus.last.none");
        }
        StringBuilder summary = new StringBuilder();
        List<TrainingSet> sets = last.get().sets();
        int limit = Math.min(3, sets.size());
        for (int i = 0; i < limit; i++) {
            TrainingSet set = sets.get(i);
            if (summary.length() > 0) {
                summary.append(" / ");
            }
            summary.append(Units.formatWeightCompact(Units.weightToDisplay(set.getWeight())))
                    .append(' ').append(Units.weightUnit())
                    .append(" × ").append(set.getReps());
        }
        return format("focus.last.performance", DateFormats.shortDate(last.get().date()),
                summary.toString());
    }

    private String stateText(SetState state) {
        return switch (state) {
            case PLANNED -> text("focus.state.planned");
            case DRAFT -> text("focus.state.draft");
            case COMPLETED -> text("focus.state.completed");
            case SKIPPED -> text("focus.state.skipped");
        };
    }

    private String prefillWeight(SetEntry entry) {
        if (entry.weightKg() != null) {
            return Units.formatWeightCompact(Units.weightToDisplay(entry.weightKg()));
        }
        if (entry.targetWeightKg() != null) {
            return Units.formatWeightCompact(Units.weightToDisplay(entry.targetWeightKg()));
        }
        TrainingSet last = lastSetAtOrdinal(entry);
        if (last != null && last.getWeight() > 0) {
            return Units.formatWeightCompact(Units.weightToDisplay(last.getWeight()));
        }
        return "";
    }

    private String prefillReps(SetEntry entry) {
        if (entry.reps() != null) {
            return String.valueOf(entry.reps());
        }
        if (entry.targetReps() != null) {
            return String.valueOf(entry.targetReps());
        }
        TrainingSet last = lastSetAtOrdinal(entry);
        if (last != null) {
            return String.valueOf(last.getReps());
        }
        return "";
    }

    private TrainingSet lastSetAtOrdinal(SetEntry entry) {
        Optional<LastPerformance> last = model.lastPerformance(entry.exerciseName());
        if (last.isEmpty()) {
            return null;
        }
        List<TrainingSet> sets = last.get().sets();
        int index = entry.ordinal() - 1;
        return index >= 0 && index < sets.size() ? sets.get(index) : null;
    }

    /** 动作展示名：优先按当前语言本地化，找不到 Exercise 时回退原始名称。 */
    private String displayName(String exerciseName) {
        model.Exercise exercise = modelExercise(exerciseName);
        return exercise == null ? exerciseName : ExerciseDisplay.name(exercise);
    }

    private model.Exercise modelExercise(String exerciseName) {
        for (Action action : model.actions()) {
            if (action.exerciseName().equals(exerciseName)) {
                for (SetEntry entry : model.entriesFor(action.exerciseName())) {
                    return entry.exercise();
                }
            }
        }
        // 该动作当前没有组时，从计划里取；再不行返回 null（界面回退显示原始名称）
        for (model.Exercise exercise : plan.getExercises()) {
            if (exercise.getName().equalsIgnoreCase(exerciseName)) {
                return exercise;
            }
        }
        return null;
    }

    private Double parseWeight(TextField weightField, SetEntry entry) {
        String raw = weightField.getText();
        if (raw == null || raw.isBlank()) {
            // 自重动作允许空重量（按 0 kg 记录）；负重动作必须填写
            return entry.exercise() != null && entry.exercise().isBodyweight() ? 0.0 : null;
        }
        try {
            double value = Double.parseDouble(raw.trim());
            return Double.isFinite(value) && value >= 0 ? value : null;
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    private static Integer parsePositiveInt(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            int value = Integer.parseInt(text.trim());
            return value > 0 ? value : null;
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    /** 空白返回 null；非空但非法/越界抛 {@link IllegalArgumentException}。 */
    private static Double parseOptionalRange(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            double value = Double.parseDouble(text.trim());
            if (Double.isFinite(value) && value >= 0 && value <= 10) {
                return value;
            }
        } catch (NumberFormatException ignored) {
            // 落到下面统一抛
        }
        throw new IllegalArgumentException("RIR/RPE 必须在 0–10 之间或留空");
    }

    private static String formatOptionalNumber(Double value) {
        if (value == null) {
            return "";
        }
        if (Math.abs(value - Math.rint(value)) < 1e-9) {
            return String.valueOf((long) Math.rint(value));
        }
        return String.format(Locale.ROOT, "%.1f", value);
    }

    private static String formatCountdown(int seconds) {
        int safe = Math.max(0, seconds);
        return String.format(Locale.ROOT, "%02d:%02d", safe / 60, safe % 60);
    }

    private int readPreferredRestSeconds() {
        try {
            int stored = AppPreferences.getInt(REST_SECONDS_KEY,
                    model.lastRestSeconds() > 0 ? model.lastRestSeconds() : DEFAULT_REST_SECONDS);
            return REST_CHOICES.contains(stored) ? stored : DEFAULT_REST_SECONDS;
        } catch (RuntimeException ignored) {
            return DEFAULT_REST_SECONDS;
        }
    }

    private Button button(String key, String... styleClasses) {
        Button button = new Button(text(key));
        button.getStyleClass().add("modern-button");
        for (String styleClass : styleClasses) {
            if (styleClass != null && !styleClass.isBlank()) {
                button.getStyleClass().add(styleClass);
            }
        }
        button.setMinWidth(Region.USE_PREF_SIZE);
        return button;
    }

    private String text(String key) {
        return language.getString(key);
    }

    private String format(String key, Object... args) {
        return MessageFormat.format(text(key), args);
    }

    // ------------------------------------------------------------------
    // 静态容错辅助
    // ------------------------------------------------------------------

    private static String loadDraftQuietly(DraftStore draftStore, String key) {
        if (draftStore == null) {
            return null;
        }
        try {
            return draftStore.load(key).orElse(null);
        } catch (RuntimeException failure) {
            AppLog.warn("读取专注训练草稿失败：" + failure.getMessage());
            return null;
        }
    }

    private static PlannedWorkoutStore.PlannedWorkout loadPlannedTodayQuietly(TrainingPlan plan,
                                                                               LocalDate date) {
        try {
            return PlannedWorkoutStore.onDate(plan.getName(), date).orElse(null);
        } catch (RuntimeException failure) {
            AppLog.warn("读取今日训练日程失败：" + failure.getMessage());
            return null;
        }
    }
}
