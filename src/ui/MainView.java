package ui;

import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.*;
import javafx.scene.control.cell.PropertyValueFactory;
import javafx.scene.layout.*;
import javafx.scene.Node;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.paint.Color;
import javafx.scene.web.WebView;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import model.*;
import model.PlanRating;
import report.SimpleReport;
import service.*;
import service.BodyDataExporter;
import service.ChartDataService;
import ui.chart.BodyMetricAreaChart;
import application.workout.WorkoutLaunchContext;
import util.AppLog;
import util.LanguageManager;
import util.ReportHtmlConverter;
import util.ChartExporter;

import java.io.File;
import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.function.Supplier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 主界面视图类
 * 提供训练计划的分析、记录查看和管理功能
 */
public class MainView extends BorderPane {

    private final AnalysisResultPane analysisPane = new AnalysisResultPane();
    private final RecordTableView recordTableView = new RecordTableView(
            this::showAddTrainingDialog,
            this::editSelectedTrainingRecord,
            this::deleteSelectedRecords,
            this::showChartAnalysisDialog,
            this::repeatLastTraining,
            this::startFreeWorkout,
            this::showTrainingRecordDetails);
    private final PlanTableView planTableView = new PlanTableView(
            this::showPlanDetails,
            this::createFreePlan,
            () -> { createPlanFromTemplate(); refreshPlanTable(); },
            this::deletePlan,
            this::refreshPlanTable,
            this::showPlanGenerator,
            this::showWeeklyPlanView,
            this::startScheduledWorkout,
            this::editPlannedWorkout,
            this::deletePlannedWorkout,
            this::showExerciseManagementDialog,
            this::showCalendarDialog,
            this::showCyclePlanDialog,
            this::showAlert);
    
    // 身体数据辅助组件
    private final ChartDataService chartDataService = new ChartDataService();
    private final BodyMetricAreaChart bodyMetricChart = new BodyMetricAreaChart();
    
    private final TrainingPlan plan;
    private final PlanScoringService scoringService;
    private final ProgressAnalyzer progressAnalyzer;
    private final FatigueEstimator fatigueEstimator;
    private final TrainingSuggestionEngine suggestionEngine;
    private final InjuryRiskAnalyzer injuryRiskAnalyzer;
    private final SimpleReport reportGenerator;
    private final storage.DatabaseTrainingPlanStorage databaseStorage;
    private final storage.TrainingSessionStorage sessionStorage;
    private final storage.BodyDataStorage bodyDataStorage;
    /** M1-04 薄应用层：草稿与结束训练的事务边界。 */
    private final application.TrainingApplicationService trainingApplicationService =
            new application.TrainingApplicationService();
    /** M1-06 专注训练草稿端口：DB 草稿（workout_session_draft）适配，失败只记日志不打断训练。 */
    private final ui.workout.DraftStore focusDraftStore = new ui.workout.DraftStore() {
        @Override
        public void save(String key, String payload) {
            try {
                trainingApplicationService.saveDraft(key, plan.getName(), payload);
            } catch (RuntimeException ex) {
                AppLog.warn("保存专注训练草稿失败：" + ex.getMessage());
            }
        }

        @Override
        public java.util.Optional<String> load(String key) {
            try {
                application.TrainingApplicationService.SessionDraft draft =
                        trainingApplicationService.loadDraft(key);
                return draft == null ? java.util.Optional.empty()
                        : java.util.Optional.ofNullable(draft.payloadJson());
            } catch (RuntimeException ex) {
                AppLog.warn("读取专注训练草稿失败：" + ex.getMessage());
                return java.util.Optional.empty();
            }
        }

        @Override
        public void clear(String key) {
            try {
                trainingApplicationService.deleteDraft(key);
            } catch (RuntimeException ex) {
                AppLog.warn("清除专注训练草稿失败：" + ex.getMessage());
            }
        }
    };
    private final LanguageManager languageManager;
    private final service.TemplateManager templateManager;
    /** 账号与工作区入口回调；MainApp 未接线时为 null（入口禁用并给 tooltip）。 */
    private final Runnable onOpenAccountCenter;
    /** 云同步入口回调；MainApp 未接线时为 null（入口禁用并给 tooltip）。 */
    private final Runnable onOpenCloudSync;
    
    // 3.2 应用外壳与页面（导航只保留一套：左侧主导航 + 页内子导航）
    private ui.shell.ApplicationShell shell;
    private ui.shell.NavigationController navigation;
    private TodayView todayView;
    private ui.training.TrainingWorkspace trainingWorkspace;
    private ui.training.ExerciseLibraryView exerciseLibraryView;
    private DietOverviewView dietOverviewView;
    private ui.progress.ProgressWorkspace progressWorkspace;
    private ui.coach.CoachWorkspace coachWorkspace;
    private ui.coach.AdaptivePanel adaptivePanel;
    /** 3.3 应用内自适应生命周期（基线补齐/到期结果/目标进度）；daemon 线程，关闭时取消。 */
    private application.adaptive.AdaptiveLifecycleService adaptiveLifecycleService;
    private application.adaptive.AdaptiveLifecycleService.LifecycleHandle adaptiveLifecycleHandle;
    /** M2 教练页「训练建议」面板：建议 + 提案确认闭环。 */
    private ui.coach.RecommendationsPanel recommendationsPanel;
    /** M3 周报面板（ALG-05）。 */
    private ui.coach.WeeklyReviewPanel weeklyReviewPanel;
    /** M3 营养目标卡（ALG-04）。 */
    private ui.coach.NutritionTargetsCard nutritionTargetsCard;
    /** M3 深度分析页（AN-01 五视图）。 */
    private ui.analysis.DeepAnalysisView deepAnalysisView;
    /** M4 Agent 对话页（Gateway 事件流/提案/记忆）。 */
    private ui.agent.AgentChatPanel agentChatPanel;
    private ReportPage reportPage;
    private AiChatPanel aiChatPanel;
    private AiAgentHandler aiAgentHandler;

    // 分析结果工具栏
    private FlowPane analysisToolbar;

    // 顶栏（菜单、品牌、窗口控制与拖动）
    private final AppTopBar topBar;
    
    
    // 训练计划表格按钮（用于语言切换时更新）
    
    

    /**
     * 构造函数（兼容 3.3 及既有测试：不带账号中心入口）。
     */
    public MainView(TrainingPlan plan,
                    PlanScoringService scoringService,
                    ProgressAnalyzer progressAnalyzer,
                    FatigueEstimator fatigueEstimator,
                    TrainingSuggestionEngine suggestionEngine,
                    InjuryRiskAnalyzer injuryRiskAnalyzer) {
        this(plan, scoringService, progressAnalyzer, fatigueEstimator, suggestionEngine,
                injuryRiskAnalyzer, null, null);
    }

    /**
     * 构造函数。
     *
     * @param onOpenAccountCenter 「账号与工作区」入口回调；为 null 时顶栏入口禁用并显示 tooltip
     */
    public MainView(TrainingPlan plan,
                    PlanScoringService scoringService,
                    ProgressAnalyzer progressAnalyzer,
                    FatigueEstimator fatigueEstimator,
                    TrainingSuggestionEngine suggestionEngine,
                    InjuryRiskAnalyzer injuryRiskAnalyzer,
                    Runnable onOpenAccountCenter) {
        this(plan, scoringService, progressAnalyzer, fatigueEstimator, suggestionEngine,
                injuryRiskAnalyzer, onOpenAccountCenter, null);
    }

    /**
     * 构造函数。
     *
     * @param onOpenAccountCenter 「账号与工作区」入口回调；为 null 时入口禁用并显示 tooltip
     * @param onOpenCloudSync     「云同步」入口回调；为 null 时入口禁用并显示 tooltip
     */
    public MainView(TrainingPlan plan,
                    PlanScoringService scoringService,
                    ProgressAnalyzer progressAnalyzer,
                    FatigueEstimator fatigueEstimator,
                    TrainingSuggestionEngine suggestionEngine,
                    InjuryRiskAnalyzer injuryRiskAnalyzer,
                    Runnable onOpenAccountCenter,
                    Runnable onOpenCloudSync) {
        this.plan = plan;
        this.scoringService = scoringService;
        this.progressAnalyzer = progressAnalyzer;
        this.fatigueEstimator = fatigueEstimator;
        this.suggestionEngine = suggestionEngine;
        this.injuryRiskAnalyzer = injuryRiskAnalyzer;
        this.onOpenAccountCenter = onOpenAccountCenter;
        this.onOpenCloudSync = onOpenCloudSync;
        this.reportGenerator = new SimpleReport(scoringService, progressAnalyzer, suggestionEngine, injuryRiskAnalyzer);
        this.databaseStorage = new storage.DatabaseTrainingPlanStorage();
        this.sessionStorage = new storage.TrainingSessionStorage();
        this.bodyDataStorage = new storage.BodyDataStorage();
        this.languageManager = LanguageManager.getInstance();
        this.templateManager = new service.TemplateManager();
        this.topBar = new AppTopBar(new AppTopBar.Actions() {
            @Override public void newRecord() { showAddTrainingDialog(); }
            @Override public void backup() { showBackupDialog(); }
            @Override public void exportTrainingLog() { MainView.this.exportTrainingLog(); }
            @Override public void deleteSelectedRecords() { MainView.this.deleteSelectedRecords(); }
            @Override public void manageExercises() { showExerciseManagementDialog(); }
            @Override public void refresh() { refreshTable(); }
            @Override public void openView(AppTopBar.View view) { openTopBarView(view); }
            @Override public void showSettings() { SettingsDialog.show(getScene()); }
            @Override public void showAbout() { showAboutDialog(); }
            @Override public void toggleSidebar() { MainView.this.toggleSidebar(); }
            @Override public void openAccountCenter() {
                if (onOpenAccountCenter != null) {
                    onOpenAccountCenter.run();
                }
            }
            @Override public void openCloudSync() {
                if (onOpenCloudSync != null) {
                    onOpenCloudSync.run();
                }
            }
        }, languageManager);
        this.topBar.setAccountCenterAvailable(onOpenAccountCenter != null);
        this.topBar.setCloudSyncAvailable(onOpenCloudSync != null);
        this.aiAgentHandler = new MainViewAgentActions(plan, databaseStorage,
                sessionStorage, languageManager, this::refreshPlanTable, this::refreshTable,
                this::afterAiPlanCreated, this::openAiFeature);
        
        // 监听语言变化
        languageManager.currentLanguageProperty().addListener((obs, oldVal, newVal) -> {
            refreshUI();
        });

        recordTableView.setOnFilterChanged(this::refreshTable);
        sceneProperty().addListener((obs, oldScene, newScene) -> {
            if (newScene != null && newScene.getWindow() instanceof Stage st) {
                util.WindowResizeSupport.install(st);
            }
        });
        sceneProperty().addListener((obs, oldScene, newScene) -> {
            if (newScene == null) {
                return;
            }
            newScene.getAccelerators().put(
                    new javafx.scene.input.KeyCodeCombination(javafx.scene.input.KeyCode.F,
                            javafx.scene.input.KeyCombination.CONTROL_DOWN),
                    recordTableView::focusFilter);
            newScene.getAccelerators().put(
                    new javafx.scene.input.KeyCodeCombination(javafx.scene.input.KeyCode.F5),
                    this::refreshTable);
        });
        initializeUI();
        sceneProperty().addListener((obs, oldScene, newScene) -> {
            if (newScene != null) {
                topBar.installShortcuts(newScene);
            }
        });
        AccessibilitySupport.enhance(this);
        // 主题切换后让分析结果区（WebView 报告）跟着换配色
        util.UIStyleManager.getInstance().currentStyleProperty().addListener((obs, oldStyle, newStyle) -> {
            if (analysisPane != null) {
                analysisPane.applyTheme();
            }
        });

        // 训练会话/身体数据在后台线程加载，完成后回到 FX 线程刷新界面
        loadStartupDataAsync();
        startAdaptiveLifecycle();
    }

    /** 启动应用内自适应生命周期（可取消、按天幂等、失败重试）。 */
    private void startAdaptiveLifecycle() {
        try {
            adaptiveLifecycleService = new application.adaptive.AdaptiveLifecycleService();
            adaptiveLifecycleHandle = adaptiveLifecycleService.start(
                    storage.Database.DEFAULT_PROFILE_ID,
                    () -> plan,
                    () -> service.PlannedWorkoutStore.loadScheduled(plan.getName()),
                    java.time.Duration.ofHours(6));
        } catch (RuntimeException ex) {
            util.AppLog.warn("启动自适应生命周期调度失败：" + ex.getMessage());
        }
    }

    /** 应用退出/安全切换工作区前取消自适应生命周期并终止 Agent 会话（不阻塞窗口关闭）。 */
    public void shutdown() {
        if (adaptiveLifecycleHandle != null) {
            adaptiveLifecycleHandle.cancel();
            adaptiveLifecycleHandle = null;
        }
        adaptiveLifecycleService = null;
        if (agentChatPanel != null) {
            try {
                agentChatPanel.dispose();
            } catch (RuntimeException failure) {
                util.AppLog.warn("关闭 Agent 会话失败：" + failure.getMessage());
            }
        }
    }
    
    /**
     * 启动时从数据库加载训练会话与身体数据（后台线程，避免启动卡顿）。
     * 加载完成后回到 FX 线程写入模型并刷新表格。
     */
    private void loadStartupDataAsync() {
        Task<StartupData> task = new Task<>() {
            @Override
            protected StartupData call() {
                // 同一天可能有多个不同来源的会话：必须全部加载，不能只取每天第一条。
                List<TrainingSession> sessions = sessionStorage.loadAllSessionsList(plan);
                List<BodyMeasurement> bodyData = bodyDataStorage.loadAllBodyData();
                return new StartupData(sessions, bodyData);
            }
        };
        task.setOnSucceeded(event -> {
            StartupData data = task.getValue();
            for (TrainingSession existing : new ArrayList<>(plan.getSessions())) {
                plan.removeSession(existing);
            }
            for (TrainingSession session : data.sessions()) {
                plan.addSession(session);
            }
            BodyDataManager bodyDataManager = plan.getBodyDataManager();
            for (BodyMeasurement measurement : new ArrayList<>(bodyDataManager.getAllMeasurements())) {
                bodyDataManager.removeMeasurement(measurement);
            }
            for (BodyMeasurement measurement : data.bodyData()) {
                bodyDataManager.addMeasurement(measurement);
            }
            refreshTable();
            refreshPlanTable();
            refreshCoachInsights();
            // 「今日」的最近训练和「进展」的指标卡/趋势都读这份模型，数据到位后也要重建，
            // 否则启动后这两页会一直停在「还没有记录」，直到用户做一次别的操作
            if (todayView != null) {
                todayView.refresh();
            }
            if (progressWorkspace != null) {
                progressWorkspace.refresh();
            }
            if (trainingWorkspace != null) {
                trainingWorkspace.refresh();
            }
            if (navigation != null) {
                onPageChanged(navigation.current());
            }
            // 数据到位后再给「教练」页一份默认报告
            if (reportPage != null) {
                reportPage.showDefaultReportIfPossible();
            }
        });
        task.setOnFailed(event -> {
            Throwable error = task.getException();
            util.AppLog.error("启动数据加载失败", error);
            showAlert(Alert.AlertType.ERROR, "alert.title.error", "message.startup.load.error",
                    error == null ? "" : error.getMessage());
            refreshTable();
        });
        Thread thread = new Thread(task, "fitness-analyzer-startup");
        thread.setDaemon(true);
        thread.start();
    }

    /** 启动加载的数据快照。 */
    private record StartupData(List<TrainingSession> sessions, List<BodyMeasurement> bodyData) {
    }

    /** 为对话框应用样式（图标、样式表），实现见 {@link StyleSupport}。 */
    private void applyDialogStyles(Dialog<?> dialog) {
        StyleSupport.applyDialogStyles(dialog, getScene());
    }

    /** 为 Alert 应用样式。 */
    private void applyAlertStyles(Alert alert) {
        StyleSupport.applyAlertStyles(alert, getScene());
    }


    /** 切换一级页面（截图工具/测试/菜单/AI 动作桥共用；兼容旧 id）。 */
    /** 3.2.2：日程加载统一进入加载/失败状态，失败不伪装成空日程。 */
    private void refreshSchedule() {
        planTableView.setScheduleLoading(true);
        try {
            planTableView.setScheduledWorkouts(service.PlannedWorkoutStore.loadScheduled(plan.getName()));
        } catch (RuntimeException failure) {
            util.AppLog.warn("加载训练日程失败：" + failure.getMessage());
            planTableView.setScheduleError(failure.getMessage());
        }
    }

    public void showPage(String id) {
        if (navigation == null || id == null) {
            return;
        }
        String key = id.trim().toLowerCase(java.util.Locale.ROOT);
        switch (key) {
            case "plan", "training_plan", "training_tab" -> {
                showPage(ui.shell.AppPage.TRAINING);
                showSubPage("plan");
                return;
            }
            case "records", "record" -> {
                showPage(ui.shell.AppPage.TRAINING);
                showSubPage("records");
                return;
            }
            case "library", "exercises" -> {
                showPage(ui.shell.AppPage.TRAINING);
                showSubPage("library");
                return;
            }
            case "body" -> {
                showPage(ui.shell.AppPage.PROGRESS);
                return;
            }
            case "analysis" -> {
                showPage(ui.shell.AppPage.COACH);
                return;
            }
            case "ai" -> {
                showPage(ui.shell.AppPage.COACH);
                showSubPage("ai");
                return;
            }
            default -> { }
        }
        ui.shell.AppPage page = ui.shell.AppPage.fromId(key);
        if (page != null) {
            showPage(page);
        }
    }

    /** 切换一级页面。 */
    public void showPage(ui.shell.AppPage page) {
        if (navigation != null && page != null) {
            navigation.show(page);
        }
    }

    /** 切换页内子区：训练 plan/records/library，教练 overview/report/deep/ai。 */
    public void showSubPage(String sub) {
        if (navigation == null || sub == null) {
            return;
        }
        String key = sub.trim().toLowerCase(java.util.Locale.ROOT);
        if (navigation.current() == ui.shell.AppPage.TRAINING && trainingWorkspace != null) {
            trainingWorkspace.showSection(key);
        } else if (navigation.current() == ui.shell.AppPage.COACH && coachWorkspace != null) {
            coachWorkspace.select(key);
        } else if (navigation.current() == ui.shell.AppPage.PROGRESS && progressWorkspace != null) {
            progressWorkspace.showSection(key);
        }
    }

    /** 页面切换后的数据刷新与按需生成。 */
    private void onPageChanged(ui.shell.AppPage page) {
        switch (page) {
            case TODAY -> {
                if (todayView != null) {
                    todayView.refresh();
                }
            }
            case TRAINING -> {
                if (planTableView != null) {
                    refreshSchedule();
                }
                refreshTable();
                if (trainingWorkspace != null) {
                    trainingWorkspace.refresh();
                }
            }
            case DIET -> {
                if (dietOverviewView != null) {
                    dietOverviewView.refresh();
                }
            }
            case PROGRESS -> {
                if (progressWorkspace != null) {
                    progressWorkspace.refresh();
                }
            }
            case COACH -> javafx.application.Platform.runLater(() -> {
                if (coachWorkspace != null && "report".equals(coachWorkspace.currentSection())
                        && reportPage != null) {
                    reportPage.showDefaultReportIfPossible();
                }
            });
        }
    }

    /** 关于对话框。 */
    /**
     * 首次启动简短设置：目标/频率/经验/单位，并生成第一份计划。
     * 已有方案文件的用户自动跳过并标记完成。
     */
    public void showFirstRunSetupIfNeeded() {
        if (util.AppPreferences.getBoolean(util.AppPreferences.SETUP_COMPLETED, false)) {
            return;
        }
        boolean hasSavedPlan = false;
        try {
            hasSavedPlan = databaseStorage.planExists(plan.getName());
        } catch (Exception ignored) {
            // 读取失败时按首次启动处理
        }
        if (hasSavedPlan) {
            util.AppPreferences.setBoolean(util.AppPreferences.SETUP_COMPLETED, true);
            return;
        }
        try {
            if (!sessionStorage.loadSessionDates(plan.getName()).isEmpty()) {
                util.AppPreferences.setBoolean(util.AppPreferences.SETUP_COMPLETED, true);
                return;
            }
        } catch (RuntimeException ignored) {
            // 无数据/数据库异常时继续展示设置
        }

        javafx.scene.control.Dialog<javafx.scene.control.ButtonType> dialog = new javafx.scene.control.Dialog<>();
        dialog.setTitle(languageManager.getString("setup.title"));
        dialog.setHeaderText(languageManager.getString("setup.header"));
        StyleSupport.applyDialogStyles(dialog, getScene());

        javafx.scene.layout.GridPane grid = new javafx.scene.layout.GridPane();
        grid.setHgap(12);
        grid.setVgap(12);
        grid.setPadding(new javafx.geometry.Insets(20));
        javafx.scene.control.Label intro = new javafx.scene.control.Label(
                languageManager.getString("setup.intro"));
        intro.setWrapText(true);
        intro.setMaxWidth(460);
        intro.getStyleClass().add("label-info");

        javafx.scene.control.ComboBox<service.PlanGenerator.Goal> goalBox = new javafx.scene.control.ComboBox<>();
        goalBox.getItems().setAll(service.PlanGenerator.Goal.values());
        goalBox.setValue(service.PlanGenerator.Goal.MUSCLE_GAIN);
        goalBox.setCellFactory(list -> goalCell());
        goalBox.setButtonCell(goalCell());

        javafx.scene.control.ComboBox<Integer> daysBox = new javafx.scene.control.ComboBox<>();
        daysBox.getItems().setAll(2, 3, 4, 5, 6);
        daysBox.setValue(3);

        javafx.scene.control.ComboBox<service.PlanGenerator.Experience> expBox = new javafx.scene.control.ComboBox<>();
        expBox.getItems().setAll(service.PlanGenerator.Experience.values());
        expBox.setValue(service.PlanGenerator.Experience.BEGINNER);
        expBox.setCellFactory(list -> experienceCell());
        expBox.setButtonCell(experienceCell());

        javafx.scene.control.ComboBox<String> weightUnit = new javafx.scene.control.ComboBox<>();
        weightUnit.getItems().addAll("KG", "LB");
        weightUnit.setValue(util.Units.pounds() ? "LB" : "KG");
        javafx.scene.control.ComboBox<String> lengthUnit = new javafx.scene.control.ComboBox<>();
        lengthUnit.getItems().addAll("CM", "IN");
        lengthUnit.setValue(util.Units.inches() ? "IN" : "CM");

        grid.add(intro, 0, 0, 2, 1);
        grid.add(new javafx.scene.control.Label(languageManager.getString("setup.goal")), 0, 1);
        grid.add(goalBox, 1, 1);
        grid.add(new javafx.scene.control.Label(languageManager.getString("setup.days")), 0, 2);
        grid.add(daysBox, 1, 2);
        grid.add(new javafx.scene.control.Label(languageManager.getString("setup.experience")), 0, 3);
        grid.add(expBox, 1, 3);
        grid.add(new javafx.scene.control.Label(languageManager.getString("setup.weight.unit")), 0, 4);
        grid.add(weightUnit, 1, 4);
        grid.add(new javafx.scene.control.Label(languageManager.getString("setup.length.unit")), 0, 5);
        grid.add(lengthUnit, 1, 5);

        dialog.getDialogPane().setContent(grid);
        javafx.scene.control.ButtonType createButton = new javafx.scene.control.ButtonType(
                languageManager.getString("setup.start"),
                javafx.scene.control.ButtonBar.ButtonData.OTHER);
        javafx.scene.control.ButtonType laterButton = new javafx.scene.control.ButtonType(
                languageManager.getString("setup.later"),
                javafx.scene.control.ButtonBar.ButtonData.OTHER);
        dialog.getDialogPane().getButtonTypes().addAll(createButton, laterButton);
        dialog.getDialogPane().setPrefWidth(560);
        dialog.showAndWait().ifPresent(button -> {
            if (button == createButton) {
                util.AppPreferences.setString(util.Units.KEY_WEIGHT, weightUnit.getValue());
                util.AppPreferences.setString(util.Units.KEY_LENGTH, lengthUnit.getValue());
                service.PlanGenerator.Week week = service.PlanGenerator.generate(plan,
                        goalBox.getValue(), daysBox.getValue(), expBox.getValue());
                acceptStarterPlan(week);
                try {
                    if (!databaseStorage.planExists(plan.getName())) {
                        databaseStorage.savePlan(plan.getName(), "");
                    }
                    databaseStorage.savePlanDefinition(plan);
                } catch (Exception ex) {
                    util.AppLog.warn("保存首次设置计划失败：" + ex.getMessage());
                }
                java.time.LocalDate start = LocalDate.now().plusDays(1);
                service.WeeklyPlanStore.save(plan.getName(), service.PlanGenerator.toMarkdown(plan, week));
                service.PlannedWorkoutStore.save(plan.getName(), week, start);
                util.AppPreferences.setBoolean(util.AppPreferences.SETUP_COMPLETED, true);
                refreshPlanTable();
                refreshTable();
                if (todayView != null) {
                    todayView.refresh();
                }
                showPage(ui.shell.AppPage.TRAINING);
                showSubPage("plan");
                showAlert(Alert.AlertType.INFORMATION, "alert.title.success",
                        "setup.done", week.days().size());
            }
        });
    }

    /** 首次向导：用户确认后，把生成结果写进训练计划。之后改动作仍由用户完成。 */
    private void acceptStarterPlan(service.PlanGenerator.Week week) {
        if (week == null) {
            return;
        }
        for (model.Exercise exercise : service.PlanGenerator.uniqueExercises(week)) {
            if (plan.getExerciseByName(exercise.getName()) == null) {
                plan.addExercise(exercise);
            }
        }
        for (service.PlanGenerator.Day day : week.days()) {
            for (service.PlanGenerator.PlanExercise planned : day.exercises()) {
                if (!plan.getPlannedSets(planned.name()).isEmpty() || planned.reps() <= 0) {
                    continue;
                }
                java.util.List<model.TrainingSet> sets = new java.util.ArrayList<>();
                int count = Math.max(1, planned.sets());
                for (int i = 0; i < count; i++) {
                    model.TrainingSet set = new model.TrainingSet(0, planned.reps());
                    set.setRpe(planned.rpe());
                    sets.add(set);
                }
                plan.setPlannedSets(planned.name(), sets);
            }
        }
    }

    private javafx.scene.control.ListCell<service.PlanGenerator.Goal> goalCell() {
        return new javafx.scene.control.ListCell<>() {
            @Override
            protected void updateItem(service.PlanGenerator.Goal item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null
                        : languageManager.getString("plan.generator.goal." + item.name().toLowerCase()));
            }
        };
    }

    private javafx.scene.control.ListCell<service.PlanGenerator.Experience> experienceCell() {
        return new javafx.scene.control.ListCell<>() {
            @Override
            protected void updateItem(service.PlanGenerator.Experience item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null
                        : languageManager.getString("plan.generator.experience." + item.name().toLowerCase()));
            }
        };
    }

    private void showAboutDialog() {
        Alert alert = new Alert(Alert.AlertType.INFORMATION);
        applyAlertStyles(alert);
        alert.setTitle(languageManager.getString("menu.help.about"));
        alert.setHeaderText(languageManager.getString("app.title.full"));
        alert.setContentText(String.format(languageManager.getString("about.content"),
                util.AppInfo.VERSION));
        alert.showAndWait();
    }

    private void initializeUI() {
        // 今日：每日行动中心
        todayView = new TodayView(plan, todayActions());

        // 训练工作空间：计划与日程 / 历史记录 / 动作库（页内主从，不再依赖弹窗）
        planTableView.setPlanLoader(this::loadPlanDefinitionQuietly);
        planTableView.setEmbedded(true);
        exerciseLibraryView = new ui.training.ExerciseLibraryView(plan,
                this::showExerciseManagementDialog, this::getScene);
        trainingWorkspace = new ui.training.TrainingWorkspace(plan,
                planTableView.createScheduleView(), planTableView.createPlanLibraryView(),
                recordTableView.createView(), exerciseLibraryView.getView(),
                this::showAddTrainingDialog, this::showPlanGenerator, this::refreshWorkspaceData);

        // 进展工作空间：概览 / 身体 / 力量与肌群 / 照片
        progressWorkspace = new ui.progress.ProgressWorkspace(plan,
                new ui.progress.ProgressWorkspace.Actions(
                        () -> showAddBodyDataDialog(false),
                        () -> showAddBodyDataDialog(true),
                        this::showBodyDataComparison,
                        this::showBodyDataHistory,
                        this::showBodyDataChartDialog,
                        this::showTrendDialog,
                        this::showPhotoTimelineDialog,
                        this::loadBodyData,
                        this::exportBodyData,
                        () -> showPage(ui.shell.AppPage.TRAINING)));

        // 饮食：当日进度 + 餐次日记 + 快速录入 + 7 天趋势
        dietOverviewView = new DietOverviewView(plan, this::openDietDialog);

        // 教练工作区：概览 / 综合报告 / 深度分析 / AI 教练
        coachWorkspace = createCoachWorkspace();

        // 应用外壳：左侧唯一主导航 + 页面宿主 + 底栏状态
        navigation = new ui.shell.NavigationController();
        navigation.setOnSelect(this::onPageChanged);
        navigation.register(ui.shell.AppPage.TODAY, todayView.getView());
        navigation.register(ui.shell.AppPage.TRAINING, trainingWorkspace.getView());
        navigation.register(ui.shell.AppPage.DIET, dietOverviewView.getView());
        navigation.register(ui.shell.AppPage.PROGRESS, progressWorkspace.getView());
        navigation.register(ui.shell.AppPage.COACH, coachWorkspace.getView());
        navigation.addFooterAction("recycle", "button.recycle.bin", "trash", this::openRecycleBin);
        navigation.addFooterAction("backup", "button.backup", "backup", this::showBackupDialog);
        navigation.addFooterAction("export", "btn.export.log", "log", this::exportTrainingLog);
        navigation.addFooterAction("settings", "btn.settings", "settings", this::openSettings);
        shell = new ui.shell.ApplicationShell(topBar.build(), navigation);
        setCenter(shell);
        sceneProperty().addListener((obs, oldScene, newScene) -> {
            if (newScene == null) {
                return;
            }
            newScene.widthProperty().addListener((o, oldWidth, newWidth) ->
                    applyNarrowNavigation(newWidth.doubleValue()));
            applyNarrowNavigation(newScene.getWidth());
        });

        // 还原上次停留的一级页面（沿用 ui.lastView）
        navigation.restoreLastPage();

        // 应用样式
        applyStyles();
    }

    /** 读取计划定义（详情区用）；失败时不阻断页面，只降级为概要。 */
    private TrainingPlan loadPlanDefinitionQuietly(String planName) {
        try {
            return databaseStorage.loadPlanDefinition(planName);
        } catch (RuntimeException ex) {
            util.AppLog.warn("读取计划定义失败：" + ex.getMessage());
            return null;
        }
    }

    /** 训练工作空间数据刷新：记录表 + 计划表 + 页头统计。 */
    private void refreshWorkspaceData() {
        refreshTable();
        refreshPlanTable();
        if (trainingWorkspace != null) {
            trainingWorkspace.refresh();
        }
    }

    /** 数据管理：回收站（恢复后刷新受影响页面）。 */
    private void openRecycleBin() {
        RecycleBinDialog.show(getScene(), plan, () -> {
            refreshTable();
            refreshPlanTable();
            if (progressWorkspace != null) {
                progressWorkspace.refresh();
            }
            if (dietOverviewView != null) {
                dietOverviewView.refresh();
            }
        }, this::showAlert);
    }

    /** 设置（关闭后刷新受主题/单位/语言影响的页面）。 */
    private void openSettings() {
        SettingsDialog.show(getScene());
        refreshTable();
        refreshPlanTable();
        if (progressWorkspace != null) {
            progressWorkspace.refresh();
        }
        if (dietOverviewView != null) {
            dietOverviewView.refresh();
        }
        if (todayView != null) {
            todayView.refresh();
        }
    }

    /**
     * 教练工作区：概览 / 综合报告 / 深度分析 / AI 教练（左侧分区导航，替代嵌套 TabPane）。
     */
    private ui.coach.CoachWorkspace createCoachWorkspace() {
        reportPage = new ReportPage(plan, analysisPane,
                new ReportPage.Services(scoringService, fatigueEstimator, progressAnalyzer,
                        suggestionEngine, injuryRiskAnalyzer),
                new ReportPage.Host() {
                    @Override public javafx.scene.Scene scene() { return getScene(); }
                    @Override public void showAlert(Alert.AlertType type, String titleKey,
                                                    String messageKey, Object... messageArgs) {
                        MainView.this.showAlert(type, titleKey, messageKey, messageArgs);
                    }
                    @Override public void openTraining() {
                        showPage(ui.shell.AppPage.TRAINING);
                        showSubPage("schedule");
                    }
                }, languageManager);
        deepAnalysisView = new ui.analysis.DeepAnalysisView(plan);
        agentChatPanel = new ui.agent.AgentChatPanel(plan, this::getScene,
                this::onRecommendationsChanged, () -> SettingsDialog.show(getScene()),
                aiAgentHandler);
        recommendationsPanel = new ui.coach.RecommendationsPanel(this::getScene, plan, this::showAlert,
                this::onRecommendationsChanged);
        weeklyReviewPanel = new ui.coach.WeeklyReviewPanel(plan, this::getScene,
                this::onRecommendationsChanged);
        weeklyReviewPanel.setOpenTrainingAction(this::startLiveWorkout);
        nutritionTargetsCard = new ui.coach.NutritionTargetsCard(this::getScene);
        adaptivePanel = new ui.coach.AdaptivePanel(this::getScene, plan, this::showAlert);

        VBox overview = new VBox(16);
        // 三块信息各自整宽堆叠：面板内部有固定列宽，并排会挤压到不可读。
        for (Node panel : new Node[] {weeklyReviewPanel.getView(),
                nutritionTargetsCard.getView(), recommendationsPanel.getView()}) {
            if (panel instanceof Region region) {
                region.setMaxWidth(Double.MAX_VALUE);
            }
        }
        HBox bottom = new HBox(16, nutritionTargetsCard.getView(), recommendationsPanel.getView());
        bottom.setAlignment(Pos.TOP_LEFT);
        nutritionTargetsCard.getView().setMinWidth(520);
        nutritionTargetsCard.getView().setPrefWidth(560);
        nutritionTargetsCard.getView().setMaxWidth(600);
        recommendationsPanel.getView().setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(recommendationsPanel.getView(), Priority.ALWAYS);
        overview.getChildren().addAll(weeklyReviewPanel.getView(), bottom);
        overview.setPadding(new Insets(2));

        ui.coach.CoachWorkspace workspace = new ui.coach.CoachWorkspace(plan,
                ui.PageLayout.scroll(overview),
                reportPage.createView(), deepAnalysisView.createView(), agentChatPanel.createView(),
                ui.PageLayout.scroll(adaptivePanel.getView()));
        workspace.setOnSelect(id -> {
            if ("overview".equals(id)) {
                javafx.application.Platform.runLater(() -> {
                    if (weeklyReviewPanel != null) {
                        weeklyReviewPanel.refresh();
                    }
                    if (nutritionTargetsCard != null) {
                        nutritionTargetsCard.refresh();
                    }
                    if (recommendationsPanel != null) {
                        recommendationsPanel.refresh();
                    }
                });
            } else if ("adaptive".equals(id) && adaptivePanel != null) {
                javafx.application.Platform.runLater(adaptivePanel::refresh);
            } else if ("report".equals(id) && reportPage != null) {
                javafx.application.Platform.runLater(reportPage::showDefaultReportIfPossible);
            }
        });
        return workspace;
    }

    /** AI 分析：agent 式对话（固定指令 + 自由输入 + 自动保存对话）。 */
    private Node createAiChatView() {
        aiChatPanel = new AiChatPanel(plan, getScene(), aiAgentHandler);
        return aiChatPanel.createView();
    }

    private void afterAiPlanCreated() {
        if (navigation != null) {
            showPage(ui.shell.AppPage.TRAINING);
            showSubPage("plan");
        }
        if (planTableView != null) {
            refreshSchedule();
        }
        if (trainingWorkspace != null) {
            trainingWorkspace.refresh();
        }
    }

    private void openAiFeature(String feature) {
        String key = feature == null ? "" : feature.toLowerCase(java.util.Locale.ROOT);
        switch (key) {
            case "plan", "training_plan", "plan_tab" -> {
                showPage(ui.shell.AppPage.TRAINING);
                showSubPage("plan");
            }
            case "week", "weekly", "weekly_plan" -> showWeeklyPlanView();
            case "calendar" -> showCalendarDialog();
            case "diet" -> openDietDialog();
            case "trends", "trend" -> showTrendDialog();
            case "settings" -> openSettings();
            case "recycle" -> openRecycleBin();
            case "backup" -> showBackupDialog();
            default -> { }
        }
    }

    /** 语言切换时刷新教练工作区各面板文案。 */
    private void updateAnalysisTexts() {
        if (agentChatPanel != null) {
            agentChatPanel.updateTexts();
        }
        if (reportPage != null) {
            reportPage.updateTexts();
        }
        if (deepAnalysisView != null) {
            deepAnalysisView.updateTexts();
        }
        if (recommendationsPanel != null) {
            recommendationsPanel.updateTexts();
        }
        if (weeklyReviewPanel != null) {
            weeklyReviewPanel.updateTexts();
        }
        if (nutritionTargetsCard != null) {
            nutritionTargetsCard.updateTexts();
        }
    }

    /** 是否由窄窗口自动收起导航（用户手动切换后不再自动展开）。 */
    private boolean navAutoCollapsed;

    /** 窄窗口（<1040）自动收起导航，回到 1120 以上再展开。 */
    private void applyNarrowNavigation(double width) {
        if (navigation == null || width <= 0) {
            return;
        }
        if (width < 1040 && !navigation.isCollapsed()) {
            navigation.setCollapsed(true);
            navAutoCollapsed = true;
            topBar.setSidebarExpanded(false);
        } else if (width >= 1120 && navAutoCollapsed) {
            navigation.setCollapsed(false);
            navAutoCollapsed = false;
            topBar.setSidebarExpanded(true);
        }
    }

    /** 收起/展开左侧主导航（保留原菜单/快捷键入口）。 */
    private void toggleSidebar() {
        if (navigation == null) {
            return;
        }
        boolean collapsed = !navigation.isCollapsed();
        navigation.setCollapsed(collapsed);
        navAutoCollapsed = false;
        topBar.setSidebarExpanded(!collapsed);
    }

    /** 顶栏菜单跳转一级页面。 */
    private void openTopBarView(AppTopBar.View view) {
        switch (view) {
            case TODAY -> showPage(ui.shell.AppPage.TODAY);
            case TRAINING -> showPage(ui.shell.AppPage.TRAINING);
            case DIET -> showPage(ui.shell.AppPage.DIET);
            case BODY -> showPage(ui.shell.AppPage.PROGRESS);
            case ANALYSIS -> showPage(ui.shell.AppPage.COACH);
            case PLAN -> {
                showPage(ui.shell.AppPage.TRAINING);
                showSubPage("plan");
            }
            case RECORD -> {
                showPage(ui.shell.AppPage.TRAINING);
                showSubPage("records");
            }
            default -> { }
        }
    }

    /** 备份/恢复对话框：完成后刷新表格与身体数据。 */
    private void showBackupDialog() {
        BackupDialog.show(getScene(), plan, () -> {
            refreshTable();
            refreshPlanTable();
            if (progressWorkspace != null) {
                progressWorkspace.refresh();
            }
        }, this::showAlert);
    }

    /**
     * 刷新计划列表。
     *
     * <p>一次性取计划列表、会话数（一条 SQL group by）和文件中的动作数（读一次文件），
     * 不再对每个计划分别查数据库和读文件（N+1）。
     *
     * <p>空计划只从界面隐藏，不再自动删除，避免误删用户数据。
     */
    private void refreshPlanTable() {
        planTableView.getItems().clear();
        try {
            List<storage.DatabaseTrainingPlanStorage.TrainingPlanInfo> plans = databaseStorage.getAllPlans();
            Map<String, Integer> sessionCounts = sessionStorage.getSessionCountsByPlanName();
            Map<String, Integer> exerciseCounts = databaseStorage.getExerciseCountsByPlanName();
            for (storage.DatabaseTrainingPlanStorage.TrainingPlanInfo planInfo : plans) {
                String name = planInfo.getName();
                int exerciseCount = exerciseCounts.getOrDefault(name, 0);
                int sessionCount = sessionCounts.getOrDefault(name, 0);
                if (exerciseCount > 0 || sessionCount > 0) {
                    planTableView.getItems().add(new TrainingPlanRow(name, exerciseCount, sessionCount));
                } else {
                    util.AppLog.info("跳过空计划（不显示，也不删除）：" + name);
                }
            }
            planTableView.getItems().sort((a, b) -> a.getPlanName().compareTo(b.getPlanName()));
        } catch (Exception e) {
            util.AppLog.error("刷新计划列表失败", e);
        }
        refreshSchedule();
        planTableView.ensureSelection();
        if (todayView != null) {
            todayView.refresh();
        }
    }

    /**
     * 显示添加训练记录对话框（支持多动作多组输入）。
     * 界面与校验由 {@link TrainingSessionDialog} 负责，这里负责带事务的持久化与内存回滚。
     */
    private void showAddTrainingDialog() {
        TrainingSessionDialog.show(getScene(), plan, null, this::showAlert)
                .ifPresent(this::applyNewSessionResult);
    }

    /** 重复上次训练：以最近一次会话预填“添加训练记录”，日期默认今天。 */
    private void repeatLastTraining() {
        TrainingSession lastSession = null;
        for (TrainingSession session : plan.getSessions()) {
            if (session == null || session.isEmpty()) {
                continue;
            }
            if (lastSession == null || session.getDate().isAfter(lastSession.getDate())) {
                lastSession = session;
            }
        }
        if (lastSession == null) {
            showAlert(Alert.AlertType.WARNING, "alert.title.warning", "message.no.records.to.repeat");
            return;
        }
        List<TrainingRecord> prefill = new ArrayList<>(lastSession.getRecords());
        TrainingSessionDialog.showWithPrefill(getScene(), plan, prefill, this::showAlert)
                .ifPresent(this::applyNewSessionResult);
    }

    /** 打开计划生成器。 */
    /** 欢迎页三路选择（M1-09）：建立计划 / 导入历史 / 直接开始记录；NONE 不做任何事。 */
    public void applyWelcomeRoute(WelcomeDialog.Route route) {
        if (route == null) {
            return;
        }
        switch (route) {
            case CREATE_PLAN -> showPlanGenerator();
            case IMPORT_HISTORY -> showBackupDialog();
            case START_RECORDING -> showAddTrainingDialog();
            default -> {
                // NONE：不动作，用户可从今日页自己开始
            }
        }
    }

    private void showPlanGenerator() {
        PlanGeneratorDialog.show(getScene(), plan, this::showAlert, this::applyGeneratedWeek);
    }

    /** 查看最近一次应用的周计划。 */
    private void showWeeklyPlanView() {
        WeeklyPlanViewDialog.show(getScene(), plan, this::showAlert);
    }

    /** 编辑训练日程：只更新用户选中的那一条，保留 UUID/revision 与同日其他日程。 */
    private void editPlannedWorkout(PlannedWorkoutStore.ScheduledWorkout workout) {
        if (workout == null) {
            return;
        }
        PlannedWorkoutEditDialog.show(getScene(), plan, workout, this::showAlert).ifPresent(updated -> {
            try {
                service.PlannedWorkoutStore.updateScheduledWorkout(workout.uuid(), workout.revision(),
                        updated.name(), updated.focus(), updated.exercises());
                refreshPlannedSchedule();
                showAlert(Alert.AlertType.INFORMATION, "alert.title.success", "plan.schedule.updated");
            } catch (RuntimeException ex) {
                showAlert(Alert.AlertType.ERROR, "alert.title.error",
                        "plan.schedule.update.failed", ex.getMessage() == null ? "" : ex.getMessage());
            }
        });
    }

    /** 删除用户选中的那一条日程（不动同日其他日程，不删除实际训练记录）。 */
    private void deletePlannedWorkout(PlannedWorkoutStore.ScheduledWorkout workout) {
        if (workout == null) {
            return;
        }
        Alert confirm = new Alert(Alert.AlertType.CONFIRMATION);
        applyAlertStyles(confirm);
        confirm.setTitle(languageManager.getString("plan.schedule.delete"));
        confirm.setHeaderText(null);
        confirm.setContentText(String.format(
                languageManager.getString("plan.schedule.delete.confirm"),
                workout.date().format(java.time.format.DateTimeFormatter.ISO_LOCAL_DATE)));
        confirm.showAndWait().ifPresent(response -> {
            if (response != ButtonType.OK) {
                return;
            }
            try {
                boolean deleted = service.PlannedWorkoutStore.deleteScheduled(workout.uuid());
                refreshPlannedSchedule();
                if (deleted) {
                    showAlert(Alert.AlertType.INFORMATION, "alert.title.success", "plan.schedule.deleted");
                } else {
                    showAlert(Alert.AlertType.WARNING, "alert.title.warning", "plan.schedule.delete.missing");
                }
            } catch (RuntimeException ex) {
                showAlert(Alert.AlertType.ERROR, "alert.title.error",
                        "plan.schedule.update.failed", ex.getMessage() == null ? "" : ex.getMessage());
            }
        });
    }

    private void refreshPlannedSchedule() {
        refreshSchedule();
        if (todayView != null) {
            todayView.refresh();
        }
    }

    /** M2/M3：建议、周报或营养目标相关数据变化后刷新教练页面板。 */
    private void onRecommendationsChanged() {
        refreshPlannedSchedule();
        refreshCoachInsights();
    }

    /** 刷新教练页的周报/营养目标面板（数据不足时面板自身显示缺失说明）。 */
    private void refreshCoachInsights() {
        try {
            if (weeklyReviewPanel != null) {
                weeklyReviewPanel.refresh();
            }
            if (nutritionTargetsCard != null) {
                nutritionTargetsCard.refresh();
            }
        } catch (RuntimeException ex) {
            util.AppLog.warn("刷新教练页 M3 面板失败：" + ex.getMessage());
        }
    }

    private void showDayPlan(java.time.LocalDate date) {
        DayPlanDialog.show(getScene(), plan, date);
    }

    /** 训练日历：计划与实际记录按日期查看。入口在「训练 → 训练计划」页。 */
    private void showCalendarDialog() {
        TrainingCalendarDialog.show(getScene(), plan, this::showAlert);
    }

    /** 趋势与照片：e1RM、体成分、训练负荷与进度照片。入口在「进展」页的「更多」里。 */
    private void showTrendDialog() {
        TrendViewDialog.show(getScene(), plan, this::showAlert);
    }

    /** M3 照片时间轴：本地加密照片的添加/对比/删除（不提供任何外发入口）。 */
    private void showPhotoTimelineDialog() {
        ui.photo.PhotoTimelineDialog.show(getScene(), plan, this::showAlert);
    }

    /** M2 周期计划：生成多周具体日期并写入未来日程（先预览冲突，确认后单事务写入）。 */
    private void showCyclePlanDialog() {
        ui.planning.CyclePlanDialog.show(getScene(), plan, this::showAlert);
        refreshPlannedSchedule();
    }

    /** 计划生成器只把用户已有的训练计划排到日期上，不改计划内容。 */
    private void applyGeneratedWeek(service.PlanGenerator.Week week) {
        int days = week == null || week.days() == null ? 3 : week.days().size();
        java.util.List<service.PlannedWorkoutStore.PlannedWorkout> schedule =
                service.PlanScheduleBuilder.fromPlan(plan, days, java.time.LocalDate.now());
        if (schedule.isEmpty()) {
            showAlert(Alert.AlertType.WARNING, "alert.title.warning", "plan.schedule.need.exercises");
            return;
        }
        service.WeeklyPlanStore.save(plan.getName(), service.PlannedWorkoutStore.toMarkdown(schedule));
        service.PlannedWorkoutStore.save(plan.getName(), schedule);
        refreshPlannedSchedule();
        showAlert(Alert.AlertType.INFORMATION, "alert.title.success",
                "plan.generator.applied", schedule.size());
    }

    /** 今日页：无日程→自由训练；唯一日程→该对象；多条日程→明确选择具体日程，绝不自动降级。 */
    private void startLiveWorkout() {
        try {
            List<PlannedWorkoutStore.ScheduledWorkout> today = PlannedWorkoutStore
                    .loadScheduled(plan.getName()).stream()
                    .filter(workout -> LocalDate.now().equals(workout.date())).toList();
            if (today.isEmpty()) {
                startFreeWorkout();
                return;
            }
            PlannedWorkoutStore.ScheduledWorkout selected = today.size() == 1
                    ? today.get(0) : chooseScheduledWorkout(today);
            if (selected == null) {
                return;
            }
            openFocusWorkout(WorkoutLaunchContext.scheduled(selected, LocalDate.now()));
        } catch (RuntimeException ex) {
            // 读取来源失败时不能静默降级为自由训练，否则会丢失日程来源。
            AppLog.error("读取今日日程失败，未开始训练", ex);
            showAlert(Alert.AlertType.ERROR, "alert.title.error",
                    "message.schedule.read.error", ex.getMessage() == null ? "" : ex.getMessage());
        }
    }

    /** 从日程表选中具体日程开始：直接使用用户选中的 ScheduledWorkout 对象，不按日期回查。 */
    private void startScheduledWorkout(PlannedWorkoutStore.ScheduledWorkout workout) {
        if (workout == null) {
            return;
        }
        openFocusWorkout(WorkoutLaunchContext.scheduled(workout, LocalDate.now()));
    }

    private void startFreeWorkout() {
        openFocusWorkout(WorkoutLaunchContext.free(plan.getName(), LocalDate.now()));
    }

    /** 同日多条日程：让用户明确选择一条；取消则不做任何训练，不猜来源。 */
    private PlannedWorkoutStore.ScheduledWorkout chooseScheduledWorkout(
            List<PlannedWorkoutStore.ScheduledWorkout> options) {
        List<String> labels = new ArrayList<>();
        for (PlannedWorkoutStore.ScheduledWorkout workout : options) {
            String name = workout.name() == null || workout.name().isBlank()
                    ? (workout.focus() == null || workout.focus().isBlank()
                    ? languageManager.getString("today.plan.none.short") : workout.focus())
                    : workout.name();
            labels.add(name + " · rev " + workout.revision());
        }
        ChoiceDialog<String> dialog = new ChoiceDialog<>(labels.get(0), labels);
        dialog.setTitle(languageManager.getString("workout.schedule.choose.title"));
        dialog.setHeaderText(languageManager.getString("workout.schedule.choose.header"));
        applyDialogStyles(dialog);
        return dialog.showAndWait()
                .map(choice -> options.get(Math.max(0, labels.indexOf(choice))))
                .orElse(null);
    }

    /** 开始现场训练：默认新专注工作区（M1-06），可回退旧对话框（LiveWorkoutDialog）。 */
    private void openFocusWorkout(WorkoutLaunchContext context) {
        if (util.AppPreferences.getBoolean(util.AppPreferences.FOCUS_WORKOUT_ENABLED, true)) {
            try {
                ui.workout.FocusWorkoutView.show(getScene(), plan, this::showAlert, focusDraftStore, context)
                        .ifPresentOrElse(this::applyFocusWorkoutResult, () -> {
                            if (todayView != null) {
                                todayView.refresh();
                            }
                        });
            } catch (RuntimeException ex) {
                AppLog.error("专注训练工作区打开失败", ex);
                showAlert(Alert.AlertType.ERROR, "alert.title.error",
                        "message.focus.workout.error", ex.getMessage() == null ? "" : ex.getMessage());
            }
            return;
        }
        // 旧对话框回退也必须保留用户选中的来源，不能静默变成自由训练。
        LiveWorkoutDialog.show(getScene(), plan, this::showAlert, context)
                .ifPresent(result -> applyLiveWorkoutResult(result, context));
    }

    /** 今日页草稿摘要：列出本计划全部来源的 DB 草稿，只展示实际训练日期为今天的；兼容旧 TSV。 */
    private TodayView.DraftSummary focusDraftSummary() {
        LocalDate today = LocalDate.now();
        try {
            for (application.TrainingApplicationService.SessionDraft draft
                    : trainingApplicationService.listDrafts(plan.getName())) {
                if (draft.payloadJson() == null || draft.payloadJson().isBlank()) {
                    continue;
                }
                application.workout.WorkoutSessionModel model =
                        application.workout.WorkoutSessionModel.fromDraftPayload(plan, draft.payloadJson());
                if (!today.equals(model.date())) {
                    continue;
                }
                return new TodayView.DraftSummary(true, model.completedSetCount(), model.date(),
                        model.actions().size());
            }
        } catch (RuntimeException ex) {
            AppLog.warn("解析专注训练草稿失败：" + ex.getMessage());
        }
        List<service.WorkoutDraftStore.Entry> legacy = service.WorkoutDraftStore.load();
        if (!legacy.isEmpty()) {
            java.util.Set<String> names = new java.util.LinkedHashSet<>();
            for (service.WorkoutDraftStore.Entry entry : legacy) {
                names.add(entry.exercise());
            }
            return new TodayView.DraftSummary(true, legacy.size(), legacy.get(0).date(), names.size());
        }
        return TodayView.DraftSummary.none();
    }

    /**
     * 保存专注训练结果：同一 clientId 幂等；新建独立会话，不按日期并入其他来源的会话。
     * 失败时只回滚本次新增的会话对象（来源字段随对象一起保留/丢弃，不污染既有会话）。
     */
    private void applyFocusWorkoutResult(ui.workout.FocusWorkoutView.Result result) {
        if (result == null || result.session() == null) {
            return;
        }
        TrainingSession incoming = result.session();
        LocalDate date = incoming.getDate();
        int newPrCount = service.PersonalRecordService.countNewPrs(plan, date, incoming.getRecords());
        // 1) 内存里已有同一 clientId：说明已保存过（重复点击/恢复后再次完成），不再重复入账。
        if (plan.findSessionByClientId(result.clientId()) != null) {
            clearFocusDraft(result);
            refreshTable();
            if (todayView != null) {
                todayView.refresh();
            }
            showAlert(Alert.AlertType.INFORMATION, "alert.title.info",
                    "message.add.record.success",
                    plan.findSessionByClientId(result.clientId()).getRecords().size());
            return;
        }
        // 2) 数据库已有同一 clientId（例如保存成功但界面状态丢失）：加载回来，不重复插入。
        try {
            if (sessionStorage.findSessionIdByClientId(plan.getName(), result.clientId()) != -1) {
                TrainingSession loaded = sessionStorage.loadSessionByClientId(plan, result.clientId());
                if (loaded != null) {
                    plan.addSession(loaded);
                }
                clearFocusDraft(result);
                refreshTable();
                if (todayView != null) {
                    todayView.refresh();
                }
                return;
            }
        } catch (RuntimeException lookupFailure) {
            AppLog.warn("查询训练会话幂等状态失败：" + lookupFailure.getMessage());
        }
        incoming.setClientId(result.clientId());
        incoming.setStatus(TrainingSession.STATUS_COMPLETED);
        plan.addSession(incoming);
        try {
            trainingApplicationService.finishSession(plan, incoming, result.draftKey());
            if (result.legacyDraftKey() != null && !result.legacyDraftKey().isBlank()) {
                trainingApplicationService.deleteDraft(result.legacyDraftKey());
            }
        } catch (RuntimeException ex) {
            // 失败回滚：本次对象整体移出计划；既有会话从未被修改，来源字段保持不变。
            plan.removeSession(incoming);
            showAlert(Alert.AlertType.ERROR, "alert.title.error",
                    "message.add.record.error", ex.getMessage() == null ? "" : ex.getMessage());
            if (todayView != null) {
                todayView.refresh();
            }
            return;
        }
        refreshTable();
        if (todayView != null) {
            todayView.refresh();
        }
        if (newPrCount > 0) {
            showAlert(Alert.AlertType.INFORMATION, "alert.title.info",
                    "message.add.record.success.with.prs", incoming.getRecords().size(), newPrCount);
        } else {
            showAlert(Alert.AlertType.INFORMATION, "alert.title.info",
                    "message.add.record.success", incoming.getRecords().size());
        }
    }

    private void clearFocusDraft(ui.workout.FocusWorkoutView.Result result) {
        if (result.draftKey() != null && !result.draftKey().isBlank()) {
            trainingApplicationService.deleteDraft(result.draftKey());
        }
        if (result.legacyDraftKey() != null && !result.legacyDraftKey().isBlank()) {
            trainingApplicationService.deleteDraft(result.legacyDraftKey());
        }
    }

    /** 旧现场训练对话框回退：保留上下文来源并生成稳定 clientId，保存仍走同一幂等入口。 */
    private void applyLiveWorkoutResult(LiveWorkoutDialog.Result result, WorkoutLaunchContext context) {
        if (result == null) {
            return;
        }
        TrainingSession session = new TrainingSession(result.date());
        session.setClientId(result.clientId());
        session.setStatus(TrainingSession.STATUS_COMPLETED);
        session.setSourceWorkoutUuid(context.sourceWorkoutUuid());
        session.setSourcePrescriptionRevision(context.sourcePrescriptionRevision());
        session.setSourcePlannedDate(context.plannedDate());
        for (TrainingRecord record : result.records()) {
            session.addRecord(record);
        }
        int newPrCount = service.PersonalRecordService.countNewPrs(plan, result.date(), result.records());
        plan.addSession(session);
        try {
            trainingApplicationService.finishSession(plan, session, null);
            service.WorkoutDraftStore.clear();
        } catch (RuntimeException ex) {
            plan.removeSession(session);
            showAlert(Alert.AlertType.ERROR, "alert.title.error",
                    "message.add.record.error", ex.getMessage() == null ? "" : ex.getMessage());
            return;
        }
        refreshTable();
        if (todayView != null) {
            todayView.refresh();
        }
        if (newPrCount > 0) {
            showAlert(Alert.AlertType.INFORMATION, "alert.title.info",
                    "message.add.record.success.with.prs", result.records().size(), newPrCount);
        } else {
            showAlert(Alert.AlertType.INFORMATION, "alert.title.info",
                    "message.add.record.success", result.records().size());
        }
    }

    /**
     * 保存手工录入/回退现场训练的新会话：默认归入同日**自由**会话（旧行为），
     * 但绝不把自由训练并入已绑定日程的会话；失败回滚标题/记录等内存状态。
     */
    private void applyNewSessionResult(TrainingSessionDialog.Result result) {
        LocalDate date = result.date();
        int newPrCount = service.PersonalRecordService.countNewPrs(plan, date, result.records());
        // 新自由训练沿用「并入同日自由会话」的旧行为，但只在全部同日会话里挑选
        // **未绑定日程**的自由会话；专业干预会话永不被合并。
        TrainingSession existing = null;
        for (TrainingSession candidate : plan.getSessionsByDate(date)) {
            if (candidate == null || candidate.isEmpty()) {
                continue;
            }
            if (candidate.getSourceWorkoutUuid() == null
                    || candidate.getSourceWorkoutUuid().isBlank()) {
                existing = candidate;
                break;
            }
        }
        boolean mergeIntoExisting = existing != null;
        if (!mergeIntoExisting) {
            TrainingSession created = new TrainingSession(date, result.title());
            created.setClientId(java.util.UUID.randomUUID().toString());
            created.setStatus(TrainingSession.STATUS_COMPLETED);
            for (TrainingRecord record : result.records()) {
                created.addRecord(record);
            }
            plan.addSession(created);
            try {
                sessionStorage.saveSessionIdempotent(plan, created);
                service.WorkoutDraftStore.clear();
            } catch (RuntimeException ex) {
                plan.removeSession(created);
                showAlert(Alert.AlertType.ERROR, "alert.title.error",
                        "message.add.record.error", ex.getMessage());
                return;
            }
            refreshTable();
            showSavedNewSession(result.records().size(), newPrCount);
            return;
        }
        String oldTitle = existing.getTitle();
        List<TrainingRecord> createdRecords = new ArrayList<>();
        try {
            if (result.title() != null && !result.title().isBlank()) {
                existing.setTitle(result.title());
            }
            for (TrainingRecord record : result.records()) {
                existing.addRecord(record);
                createdRecords.add(record);
            }
            if (hasStableSessionIdentity(existing)) {
                // 已选中的自由会话可能不是同日第一条：按身份原位保存，避免按日期写错会话。
                sessionStorage.updateSessionByIdentity(plan, existing, existing);
            } else {
                sessionStorage.saveSession(plan, existing);
            }
            service.WorkoutDraftStore.clear();
        } catch (RuntimeException ex) {
            existing.setTitle(oldTitle);
            for (TrainingRecord record : createdRecords) {
                existing.removeRecord(record);
            }
            showAlert(Alert.AlertType.ERROR, "alert.title.error", "message.add.record.error", ex.getMessage());
            return;
        }
        refreshTable();
        showSavedNewSession(createdRecords.size(), newPrCount);
    }

    /** 会话是否带可用于精确更新/恢复的稳定身份（旧对象可能三者都缺失）。 */
    private static boolean hasStableSessionIdentity(TrainingSession session) {
        if (session == null) {
            return false;
        }
        return (session.getUuid() != null && !session.getUuid().isBlank())
                || (session.getClientId() != null && !session.getClientId().isBlank())
                || (session.getSourceWorkoutUuid() != null && !session.getSourceWorkoutUuid().isBlank());
    }

    private void showSavedNewSession(int setCount, int newPrCount) {
        if (newPrCount > 0) {
            showAlert(Alert.AlertType.INFORMATION, "alert.title.info",
                    "message.add.record.success.with.prs", setCount, newPrCount);
        } else {
            showAlert(Alert.AlertType.INFORMATION, "alert.title.info",
                    "message.add.record.success", setCount);
        }
    }

    /**
     * 显示自定义动作对话框（实现见 CustomExerciseDialog）。
     *
     * @return 新创建的动作；取消/校验失败返回 null
     */
    private Exercise showCustomExerciseDialog() {
        return CustomExerciseDialog.show(getScene(), this::showAlert).orElse(null);
    }

    /**
     * 显示动作管理对话框（实现见 ExerciseManagementDialog）。
     */
    private void showExerciseManagementDialog() {
        ExerciseManagementDialog.show(getScene(), plan, this::showAlert, this::showCustomExerciseDialog);
    }

    /** 测试/GUI 验收用：暴露真实日程表以选择具体日程行（不改变生产行为）。 */
    PlanTableView planTableViewForTesting() {
        return planTableView;
    }

    /**
     * 刷新训练记录表格
     */
    /**
     * 云同步导入后在 JavaFX 线程刷新训练列表（分析缓存已由导入器重建）。
     */
    public void refreshAfterSyncImport() {
        refreshTable();
        refreshPlanTable();
    }

    public void refreshTable() {
        recordTableView.getItems().clear();
        java.util.Map<TrainingSession, Integer> prCounts = service.PersonalRecordService.countBySession(plan);
        String filterKeyword = recordTableView.getFilterKeyword();
        java.time.LocalDate filterFrom = recordTableView.getFilterFrom();
        java.time.LocalDate filterTo = recordTableView.getFilterTo();

        for (TrainingSession session : plan.getSessions()) {
            if (session.isEmpty()) {
                continue;
            }
            if (!service.RecordFilter.matches(session, filterKeyword, filterFrom, filterTo)) {
                continue;
            }
            
            // 收集所有不重复的动作名称
            java.util.Set<String> exerciseNameSet = new java.util.LinkedHashSet<>();
            double totalVolume = 0.0;
            double avgRpe = 0.0;
            int recordCount = 0;
            
            for (TrainingRecord record : session.getRecords()) {
                exerciseNameSet.add(util.ExerciseDisplay.name(record.getExercise()));
                for (TrainingSet set : record.getSets()) {
                    if (!TrainingSet.STATE_COMPLETED.equals(set.getState()) || set.isWarmup()) {
                        continue;
                    }
                    totalVolume += set.getWeight() * set.getReps();
                    Double setRpe = set.getRpe() != null ? set.getRpe() : record.getRpe();
                    if (setRpe != null && setRpe > 0) {
                        avgRpe += setRpe;
                        recordCount++;
                    }
                }
            }
            
            // 合并动作名称
            String exerciseNames = String.join(", ", exerciseNameSet);
            avgRpe = recordCount > 0 ? avgRpe / recordCount : 0.0;
            
            TrainingRecordRow row = new TrainingRecordRow(
                session.getTitle(),
                session.getDate().toString(),
                exerciseNames,
                avgRpe,
                totalVolume,
                session,
                prCounts.getOrDefault(session, 0)
            );
            recordTableView.getItems().add(row);
        }
        
        // 按日期排序
        recordTableView.getItems().sort((a, b) -> b.getSession().getDate().compareTo(a.getSession().getDate()));
        recordTableView.ensureSelection();
    }

    /**
     * 修改选中的训练记录
     */
    private void editSelectedTrainingRecord() {
        ObservableList<TrainingRecordRow> selectedRows = recordTableView.getTableView().getSelectionModel().getSelectedItems();
        
        if (selectedRows.isEmpty()) {
            showAlert(Alert.AlertType.WARNING, "alert.title.warning", "message.select.record.first");
            return;
        }
        
        if (selectedRows.size() > 1) {
            showAlert(Alert.AlertType.WARNING, "alert.title.warning", "message.select.one.record");
            return;
        }
        
        TrainingSession session = selectedRows.get(0).getSession();
        if (session == null || session.isEmpty()) {
            showAlert(Alert.AlertType.WARNING, "alert.title.warning", "message.session.empty");
            return;
        }
        
        showEditTrainingDialog(session);
    }

    /**
     * 显示编辑训练记录对话框。
     * 界面与校验由 {@link TrainingSessionDialog} 负责，这里负责先写库、再同步内存。
     */
    private void showEditTrainingDialog(TrainingSession session) {
        TrainingSessionDialog.show(getScene(), plan, session, this::showAlert).ifPresent(result -> {
            // 编辑按会话自身身份（uuid → clientId → 来源）原位更新：
            // 不按新日期查找目标会话、不与同日其他来源合并，改期也保留来源/计划日期/时间线/组级证据。
            TrainingSession updated = session.copyForEdit(result.date(), result.title(),
                    new ArrayList<>(result.records()));
            try {
                int savedId = sessionStorage.updateSessionByIdentity(plan, session, updated);
                if (savedId <= 0) {
                    throw new IllegalStateException("保存训练记录失败");
                }
            } catch (RuntimeException ex) {
                showAlert(Alert.AlertType.ERROR, "alert.title.error", "message.edit.error", ex.getMessage());
                return;
            }
            // 数据库（日期 + 记录替换）单事务成功后才同步内存：只替换该身份对象，其他会话不变。
            plan.removeSession(session);
            plan.addSession(updated);
            refreshTable();
            if (todayView != null) {
                todayView.refresh();
            }
            showAlert(Alert.AlertType.INFORMATION, "alert.title.success", "message.edit.success");
        });
    }

    /**
     * 删除选中的训练记录（现在是删除整个会话）
     */
    private void deleteSelectedRecords() {
        ObservableList<TrainingRecordRow> selectedRows = recordTableView.getTableView().getSelectionModel().getSelectedItems();
        
        if (selectedRows.isEmpty()) {
            showAlert(Alert.AlertType.WARNING, "alert.title.warning", "message.select.delete.first");
            return;
        }

        // 确认对话框
        Alert confirmAlert = new Alert(Alert.AlertType.CONFIRMATION);
        applyAlertStyles(confirmAlert);
        confirmAlert.setTitle(languageManager.getString("label.confirm.delete"));
        confirmAlert.setHeaderText(null);
        confirmAlert.setContentText(String.format(languageManager.getString("message.confirm.delete.session"), selectedRows.size()));
        
        confirmAlert.showAndWait().ifPresent(response -> {
            if (response == ButtonType.OK) {
                int deletedCount = 0;
                
                // 删除选中的会话
                for (TrainingRecordRow row : selectedRows) {
                    TrainingSession session = row.getSession();
                    
                    if (session != null) {
                        // 先按身份删库；成功后把删除前的完整会话快照放进回收站（身份/来源/组证据随对象保留），
                        // 失败时不动内存、也不产生无法恢复的回收站条目。
                        boolean removedFromDb = sessionStorage.deleteSession(plan, session);
                        if (!removedFromDb) {
                            continue;
                        }
                        new service.RecycleBinService().captureTrainingSession(plan, session);
                        // 从内存中删除
                        if (plan.removeSession(session)) {
                            deletedCount++;
                        }
                    }
                }
                
                // 刷新表格
                refreshTable();
                
                // 显示结果
                if (deletedCount > 0) {
                    showAlert(Alert.AlertType.INFORMATION, "alert.title.info",
                        "message.delete.success.recycle", deletedCount);
                } else {
                    showAlert(Alert.AlertType.WARNING, "alert.title.warning", "message.delete.failed");
                }
            }
        });
    }

    /**
     * 显示训练计划详细信息（可编辑动作的训练参数）
     */
    /** 编辑已有计划的动作与默认组数据，并写回文件/数据库。 */
    private void editExistingPlan(TrainingPlan existingPlan) {
        TrainingSessionDialog.showForPlanEdit(getScene(), existingPlan, this::showAlert).ifPresent(result -> {
            java.util.LinkedHashSet<String> names = new java.util.LinkedHashSet<>();
            java.util.List<model.Exercise> exercises = new java.util.ArrayList<>();
            java.util.Map<String, java.util.List<model.TrainingSet>> planned = new java.util.LinkedHashMap<>();
            for (TrainingRecord record : result.records()) {
                if (record.getExercise() != null && names.add(record.getExercise().getName())) {
                    exercises.add(record.getExercise());
                    planned.put(record.getExercise().getName(), record.getSets());
                }
            }
            if (exercises.isEmpty()) {
                showAlert(Alert.AlertType.WARNING, "alert.title.warning", "message.plan.exercise.required");
                return;
            }
            String oldName = existingPlan.getName();
            String newName = result.title() == null ? "" : result.title().trim();
            if (newName.isEmpty()) {
                newName = oldName;
            }
            if (!newName.equals(oldName)) {
                try {
                    if (databaseStorage.planExists(newName)) {
                        showAlert(Alert.AlertType.WARNING, "alert.title.warning", "message.plan.name.exists", newName);
                        return;
                    }
                } catch (Exception ex) {
                    showAlert(Alert.AlertType.ERROR, "alert.title.error", "message.save.error", ex.getMessage());
                    return;
                }
                existingPlan.rename(newName);
            }
            existingPlan.clearExercises();
            existingPlan.clearPlannedSets();
            for (model.Exercise exercise : exercises) {
                existingPlan.addExercise(exercise);
                existingPlan.setPlannedSets(exercise.getName(), planned.get(exercise.getName()));
            }
            try {
                if (!newName.equals(oldName)) {
                    databaseStorage.renamePlan(oldName, newName);
                }
                databaseStorage.savePlanDefinition(existingPlan);
                if (oldName.equals(plan.getName())) {
                    plan.rename(newName);
                    plan.clearExercises();
                    plan.clearPlannedSets();
                    for (model.Exercise exercise : exercises) {
                        plan.addExercise(exercise);
                        plan.setPlannedSets(exercise.getName(), planned.get(exercise.getName()));
                    }
                }
                refreshPlanTable();
                showAlert(Alert.AlertType.INFORMATION, "alert.title.success", "message.plan.updated");
            } catch (Exception ex) {
                showAlert(Alert.AlertType.ERROR, "alert.title.error", "message.save.error", ex.getMessage());
            }
        });
    }

    private String formatPlannedSet(int index, model.TrainingSet set) {
        StringBuilder text = new StringBuilder();
        text.append(languageManager.getString("label.set.number")).append(" ").append(index).append("：");
        if (set.isWarmup()) {
            text.append(languageManager.getString("label.set.warmup")).append(" ");
        }
        if (set.isFailed()) {
            text.append(languageManager.getString("label.set.failed")).append(" ");
        }
        text.append(set.getReps()).append(" × ")
                .append(util.Units.formatWeight(set.getWeight())).append(" ")
                .append(util.Units.weightUnit());
        if (set.getRpe() != null) {
            text.append("  RPE ").append(trimNumber(set.getRpe()));
        }
        if (set.getRir() != null) {
            text.append("  RIR ").append(trimNumber(set.getRir()));
        }
        if (set.getRestSeconds() > 0) {
            text.append("  ").append(set.getRestSeconds()).append("s");
        }
        return text.toString();
    }

    private static String trimNumber(double value) {
        if (Math.abs(value - Math.rint(value)) < 1e-9) {
            return String.valueOf((long) Math.rint(value));
        }
        return String.format(java.util.Locale.ROOT, "%.1f", value);
    }

    private void showPlanDetails(String planName) {
        try {
            TrainingPlan loadedPlan = databaseStorage.loadPlanDefinition(planName);
            if (loadedPlan == null) {
                showAlert(Alert.AlertType.ERROR, "alert.title.error", "message.plan.not.found");
                return;
            }
            int sessionCount = planName.equals(plan.getName())
                    ? plan.getSessions().size()
                    : sessionStorage.loadSessionDates(planName).size();
            
            Dialog<ButtonType> dialog = new Dialog<>();
            dialog.setTitle(languageManager.getString("dialog.plan.details.title"));
            dialog.setHeaderText(String.format(languageManager.getString("dialog.plan.details.header"), planName));
            applyDialogStyles(dialog);
            
            VBox mainContainer = new VBox(15);
            mainContainer.setPadding(new Insets(20));
            mainContainer.setPrefWidth(700);
            
            // 基本信息
            Label infoLabel = new Label(String.format(
                languageManager.getString("dialog.plan.details.name") + "\n" +
                languageManager.getString("dialog.plan.details.exercise.count") + "\n" +
                languageManager.getString("dialog.plan.details.session.count"),
                planName, loadedPlan.getExercises().size(), sessionCount
            ));
            infoLabel.getStyleClass().add("label-12");
            
            // 创建可编辑的动作列表
            ScrollPane scrollPane = new ScrollPane();
            scrollPane.setFitToWidth(true);
            scrollPane.setPrefHeight(350);
            scrollPane.getStyleClass().add("scroll-pane");
            VBox exerciseContainer = new VBox(10);
            exerciseContainer.setPadding(new Insets(10));
            
            // 为每个动作创建可编辑的行
            // 按计划实际保存的动作展示，不显示伪造的组数/次数/重量
            for (Exercise exercise : loadedPlan.getExercises()) {
                VBox exerciseRow = new VBox(5);
                exerciseRow.setPadding(new Insets(10));
                exerciseRow.getStyleClass().add("panel");
                Label exerciseLabel = new Label(exercise.getName());
                exerciseLabel.getStyleClass().add("label-bold-13");
                Label meta = new Label(exercise.getMuscleGroup().getDescription()
                        + " · " + exercise.getExerciseType().getDescription()
                        + " · " + service.ExerciseCatalog.equipmentOf(exercise));
                meta.getStyleClass().add("label-12");
                exerciseRow.getChildren().addAll(exerciseLabel, meta);
                java.util.List<model.TrainingSet> plannedSets = loadedPlan.getPlannedSets(exercise.getName());
                VBox setsBox = new VBox(3);
                if (plannedSets.isEmpty()) {
                    Label noSets = new Label(languageManager.getString("plan.details.no.planned.sets"));
                    noSets.getStyleClass().add("label-info");
                    setsBox.getChildren().add(noSets);
                } else {
                    for (int i = 0; i < plannedSets.size(); i++) {
                        model.TrainingSet set = plannedSets.get(i);
                        Label setLabel = new Label(formatPlannedSet(i + 1, set));
                        setLabel.getStyleClass().add("label-12");
                        setsBox.getChildren().add(setLabel);
                    }
                }
                exerciseRow.getChildren().add(setsBox);
                exerciseContainer.getChildren().add(exerciseRow);
            }
            
            scrollPane.setContent(exerciseContainer);
            
            mainContainer.getChildren().addAll(infoLabel, new Label(languageManager.getString("dialog.plan.details.exercises.list")), scrollPane);
            
            dialog.getDialogPane().setContent(mainContainer);
            ButtonType editType = new ButtonType(languageManager.getString("button.edit.plan"),
                    javafx.scene.control.ButtonBar.ButtonData.LEFT);
            dialog.getDialogPane().getButtonTypes().addAll(editType, DialogButtons.close());
            javafx.scene.Node editButton = dialog.getDialogPane().lookupButton(editType);
            if (editButton instanceof Button button) {
                button.setMinWidth(120);
                button.setPrefWidth(120);
            }
            dialog.setResultConverter(button -> button);
            dialog.getDialogPane().setPrefWidth(720);
            dialog.getDialogPane().setPrefHeight(550);

            java.util.Optional<ButtonType> action = dialog.showAndWait();
            if (action.isPresent() && action.get() == editType) {
                editExistingPlan(loadedPlan);
            }
        } catch (Exception e) {
            showAlert(Alert.AlertType.ERROR, "alert.title.error", "message.plan.load.error", e.getMessage());
            AppLog.error("打开计划详情失败", e);
        }
    }

    /**
     * 显示训练记录详细信息
     */
    private void showTrainingRecordDetails(TrainingSession session) {
        if (session == null || session.isEmpty()) {
            showAlert(Alert.AlertType.INFORMATION, "alert.title.info", "message.session.empty");
            return;
        }

        Dialog<Void> dialog = new Dialog<>();
        dialog.setTitle(languageManager.getString("dialog.training.details.title"));
        dialog.setHeaderText(String.format(languageManager.getString("dialog.training.details.date"), util.DateFormats.display(session.getDate())));
        applyDialogStyles(dialog);

        VBox mainContainer = new VBox(15);
        mainContainer.setPadding(new Insets(20));
        mainContainer.setPrefWidth(600);

        // 创建详细信息文本
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(languageManager.getString("dialog.training.details.date"), util.DateFormats.display(session.getDate()))).append("\n");
        sb.append(String.format(languageManager.getString("dialog.training.details.total.volume"),
                util.Units.volumeToDisplay(session.getTotalVolume()))).append("\n");
        sb.append(String.format(languageManager.getString("dialog.training.details.exercise.count"), session.getRecords().size())).append("\n\n");
        sb.append("═══════════════════════════════════════\n\n");

        java.util.Set<String> prKeys = service.PersonalRecordService.prKeys(plan);
        int newPrCount = 0;
        int recordIndex = 1;
        for (TrainingRecord record : session.getRecords()) {
            sb.append(String.format(languageManager.getString("dialog.training.details.exercise.item"), recordIndex, util.ExerciseDisplay.name(record.getExercise()))).append("\n");
            sb.append("  RPE: ").append(String.format("%.1f", record.getRpe())).append("\n");
            sb.append(String.format(languageManager.getString("dialog.training.details.sets"), record.getSetCount())).append("\n");
            sb.append(String.format(languageManager.getString("dialog.training.details.volume"),
                    util.Units.volumeToDisplay(record.getVolume()))).append("\n");
            sb.append(languageManager.getString("dialog.training.details.detail.data")).append("\n");

            List<model.TrainingSet> sets = record.getSets();
            for (int i = 0; i < sets.size(); i++) {
                model.TrainingSet set = sets.get(i);
                String line = String.format(languageManager.getString("dialog.training.details.set.item"),
                        i + 1, util.Units.formatWeightCompact(set.getWeight()), set.getReps(),
                        util.Units.volumeToDisplay(set.getVolume()));
                line = line.replace(" kg", " " + util.Units.weightUnit());
                if (service.PersonalRecordService.isPr(prKeys, session, record, set)) {
                    line = line + " [PR]";
                    newPrCount++;
                }
                sb.append(line).append("\n");
            }

            sb.append("\n");
            recordIndex++;
        }
        if (newPrCount > 0) {
            sb.append(String.format(languageManager.getString("dialog.training.details.pr.summary"), newPrCount)).append("\n");
        }

        RichTextPane detailArea = new RichTextPane();
        detailArea.setPrefHeight(400);
        detailArea.setText(sb.toString());

        mainContainer.getChildren().add(detailArea.getView());
        dialog.getDialogPane().setContent(mainContainer);
        dialog.getDialogPane().getButtonTypes().add(DialogButtons.close());
        dialog.getDialogPane().setPrefWidth(600);
        dialog.getDialogPane().setPrefHeight(500);

        dialog.showAndWait();
    }

    /**
     * 应用样式
     */
    private void applyStyles() {
        // WebView 样式设置
        analysisPane.configureWebView();
        
        // 表格样式已在createRecordTableView中设置
    }
        
    private TodayView.Actions todayActions() {
        return new TodayView.Actions(
                this::startLiveWorkout,
                this::showAddTrainingDialog,
                this::openDietDialog,
                () -> {
                    showPage(ui.shell.AppPage.TRAINING);
                    showSubPage("plan");
                },
                this::showPlanGenerator,
                () -> showPage(ui.shell.AppPage.COACH),
                () -> showPage(ui.shell.AppPage.PROGRESS),
                () -> {
                    showPage(ui.shell.AppPage.TRAINING);
                    showSubPage("records");
                },
                this::repeatLastTraining,
                this::focusDraftSummary,
                this::computeTodaySummary);
    }

    /** 今日页的营养/身体摘要（页面不直接读库；缺失保持 0/null，不补造）。 */
    private TodayView.Summary computeTodaySummary() {
        try {
            java.time.LocalDate today = java.time.LocalDate.now();
            java.util.List<model.DietEntry> entries = new storage.DietStorage().entriesOn(today);
            double kcal = 0;
            double protein = 0;
            double carbs = 0;
            double fat = 0;
            boolean any = false;
            for (model.DietEntry entry : entries) {
                if (entry == null) {
                    continue;
                }
                any = true;
                kcal += entry.calories();
                protein += entry.protein();
                carbs += entry.carbs();
                fat += entry.fat();
            }
            service.DietGoalCalculator.DietGoal goal = service.DietGoalCalculator.calculate(plan);
            TodayView.Nutrition nutrition = new TodayView.Nutrition(kcal, protein, carbs, fat,
                    goal.calories(), goal.protein(), goal.carbs(), goal.fat(), any);

            java.util.List<model.BodyMeasurement> all = new java.util.ArrayList<>(
                    plan.getBodyDataManager().getAllMeasurements());
            all.removeIf(item -> item == null || item.getWeight() == null);
            all.sort(java.util.Comparator.comparing(model.BodyMeasurement::getDate));
            Double weight = null;
            Double delta = null;
            java.time.LocalDate date = null;
            java.util.List<Double> recent = new java.util.ArrayList<>();
            if (!all.isEmpty()) {
                model.BodyMeasurement latest = all.get(all.size() - 1);
                weight = latest.getWeight();
                date = latest.getDate();
                if (all.size() >= 2) {
                    delta = latest.getWeight() - all.get(all.size() - 2).getWeight();
                }
                for (int i = Math.max(0, all.size() - 6); i < all.size(); i++) {
                    recent.add(all.get(i).getWeight());
                }
            }
            return new TodayView.Summary(nutrition, new TodayView.Body(weight, delta, date, recent));
        } catch (RuntimeException ex) {
            util.AppLog.warn("计算今日摘要失败：" + ex.getMessage());
            return TodayView.Summary.empty();
        }
    }

    /** 打开完整的饮食记录与安排弹窗；关闭后刷新饮食页，避免页面停在旧数据上。 */
    private void openDietDialog() {
        DietDialog.show(getScene(), plan, this::showAlert);
        if (dietOverviewView != null) {
            dietOverviewView.refresh();
        }
    }

    /** 语言切换后重建使用构造期文案的页面（今日/饮食概览），并重新注册到导航。 */
    private void rebuildLanguageSensitiveViews() {
        if (navigation == null) {
            return;
        }
        if (todayView != null) {
            todayView = new TodayView(plan, todayActions());
            navigation.register(ui.shell.AppPage.TODAY, todayView.getView());
        }
        if (dietOverviewView != null) {
            dietOverviewView = new DietOverviewView(plan, this::openDietDialog);
            navigation.register(ui.shell.AppPage.DIET, dietOverviewView.getView());
        }
    }

    /**
     * 刷新UI文本（语言切换时调用）
     */
    private void refreshUI() {
        topBar.updateTexts();
        if (shell != null) {
            shell.updateTexts();
        }
        if (navigation != null) {
            navigation.updateTexts();
        }
        updateAnalysisTexts();
        if (recordTableView != null) {
            recordTableView.updateTexts();
        }
        if (planTableView != null) {
            planTableView.updateTexts();
        }
        if (progressWorkspace != null) {
            progressWorkspace.updateTexts();
        }
        if (trainingWorkspace != null) {
            trainingWorkspace.updateTexts();
        }
        if (coachWorkspace != null) {
            coachWorkspace.updateTexts();
        }
        if (exerciseLibraryView != null) {
            exerciseLibraryView.updateTexts();
        }
        rebuildLanguageSensitiveViews();
        AccessibilitySupport.enhance(this);
        DialogButtons.localizeAllOpenDialogs();
    }

    /**
     * 删除训练计划
     */
    private void deletePlan() {
        try {
            // 从数据库获取所有计划名称
            List<String> planNames = databaseStorage.getAllPlanNames();
            
            if (planNames.isEmpty()) {
                showAlert(Alert.AlertType.INFORMATION, "alert.title.info", "message.no.plans");
                return;
            }

            // 创建选择对话框
            Dialog<String> dialog = new Dialog<>();
            dialog.setTitle(languageManager.getString("dialog.delete.plan.title"));
            dialog.setHeaderText(languageManager.getString("dialog.delete.plan.header"));
            applyDialogStyles(dialog);

            GridPane grid = new GridPane();
            grid.setHgap(10);
            grid.setVgap(10);
            grid.setPadding(new Insets(20));

            ComboBox<String> planCombo = new ComboBox<>();
            planCombo.setItems(FXCollections.observableArrayList(planNames));
            planCombo.setPrefWidth(250);
            if (!planNames.isEmpty()) {
                planCombo.getSelectionModel().selectFirst();
            }

            Label infoLabel = new Label(languageManager.getString("label.delete.warning"));
            infoLabel.getStyleClass().add("label-danger");

            grid.add(new Label(languageManager.getString("label.select.plan")), 0, 0);
            grid.add(planCombo, 1, 0);
            grid.add(infoLabel, 0, 1, 2, 1);

            dialog.getDialogPane().setContent(grid);
            dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);

            dialog.setResultConverter(dialogButton -> {
                if (dialogButton == ButtonType.OK) {
                    return planCombo.getValue();
                }
                return null;
            });

            dialog.showAndWait().ifPresent(selectedPlanName -> {
                if (selectedPlanName != null) {
                    // 再次确认删除
                    Alert confirmAlert = new Alert(Alert.AlertType.CONFIRMATION);
                    applyAlertStyles(confirmAlert);
                    confirmAlert.setTitle(languageManager.getString("label.confirm.delete"));
                    confirmAlert.setHeaderText(null);
                    confirmAlert.setContentText(languageManager.getString("message.confirm.delete.plan").replace("{0}", selectedPlanName));
                    
                    confirmAlert.showAndWait().ifPresent(response -> {
                        if (response == ButtonType.OK) {
                            try {
                                if (selectedPlanName == null || selectedPlanName.trim().isEmpty()) {
                                    showAlert(Alert.AlertType.ERROR, "alert.title.error", "message.plan.name.empty");
                                    return;
                                }
                                
                                // 从数据库删除训练计划
                                if (databaseStorage.deletePlanByName(selectedPlanName.trim())) {
                                    // 刷新界面
                                    refreshPlanTable();
                                    
                                    showAlert(Alert.AlertType.INFORMATION, "alert.title.success", 
                                        "message.plan.delete.success", selectedPlanName);
                                } else {
                                    showAlert(Alert.AlertType.ERROR, "alert.title.error", "message.plan.not.found");
                                }
                            } catch (Exception ex) {
                                showAlert(Alert.AlertType.ERROR, "alert.title.error", "message.delete.error", ex.getMessage());
                    AppLog.error("删除训练记录失败", ex);
                            }
                        }
                    });
                }
            });
        } catch (Exception ex) {
            showAlert(Alert.AlertType.ERROR, "alert.title.error", "message.delete.error", ex.getMessage());
            AppLog.error("删除训练记录失败", ex);
        }
    }

    /**
     * 显示提示对话框（使用资源键）
     */
    private void showAlert(Alert.AlertType type, String titleKey, String messageKey, Object... messageArgs) {
        // 成功类反馈不打断操作：走 2 秒自动消失的 Toast
        if (type == Alert.AlertType.INFORMATION && "alert.title.success".equals(titleKey)) {
            String text = languageManager.getString(messageKey);
            if (messageArgs != null) {
                try {
                    text = java.text.MessageFormat.format(text, messageArgs);
                } catch (IllegalArgumentException ignored) {
                    // 占位符不匹配时保留原文
                }
            }
            Toast.show(getScene(), text);
            return;
        }
        Alert alert = new Alert(type);
        String title = languageManager.getString(titleKey);
        String message = languageManager.getString(messageKey);
        // 简单的参数替换（支持 {0}, {1} 等占位符）
        if (messageArgs.length > 0) {
            for (int i = 0; i < messageArgs.length; i++) {
                message = message.replace("{" + i + "}", String.valueOf(messageArgs[i]));
            }
        }
        alert.setTitle(title);
        alert.setHeaderText(null);
        alert.setContentText(message);
        applyAlertStyles(alert);
        alert.showAndWait();
    }
    
    /**
     * 从模板创建训练计划（实现见 TemplateDialogs）。
     */
    /** 自由创建训练计划：输入名称并从动作库多选动作。 */
    private void createFreePlan() {
        TrainingSessionDialog.showForPlan(getScene(), plan, this::showAlert).ifPresent(result -> {
            String name = result.title() == null ? "" : result.title().trim();
            if (name.isEmpty()) {
                name = nextFreePlanName();
            }
            TrainingPlan created = new TrainingPlan(name);
            java.util.LinkedHashSet<String> names = new java.util.LinkedHashSet<>();
            for (TrainingRecord record : result.records()) {
                if (record.getExercise() != null && names.add(record.getExercise().getName())) {
                    created.addExercise(record.getExercise());
                    created.setPlannedSets(record.getExercise().getName(), record.getSets());
                }
            }
            if (created.getExercises().isEmpty()) {
                showAlert(Alert.AlertType.WARNING, "alert.title.warning", "message.plan.exercise.required");
                return;
            }
            try {
                databaseStorage.savePlan(created.getName(), "");
                databaseStorage.savePlanDefinition(created);
                refreshPlanTable();
                showAlert(Alert.AlertType.INFORMATION, "alert.title.success",
                        "message.plan.free.created", created.getName());
            } catch (Exception ex) {
                showAlert(Alert.AlertType.ERROR, "alert.title.error", "message.save.error", ex.getMessage());
            }
        });
    }

    /** 未命名计划自动使用「我的计划 N」，跳过已存在的名称。 */
    private String nextFreePlanName() {
        for (int i = 1; ; i++) {
            String candidate = languageManager.getString("dialog.free.plan.default.name") + i;
            if (candidate.equals(plan.getName())) {
                continue;
            }
            try {
                if (!databaseStorage.planExists(candidate)) {
                    return candidate;
                }
            } catch (Exception ex) {
                return candidate;
            }
        }
    }

    private void createPlanFromTemplate() {
        TemplateDialogs.showCreatePlanFromTemplate(getScene(), plan, templateManager,
                databaseStorage, this::showAlert, this::refreshTable, this::showCustomExerciseDialog);
    }

    /**
     * 导出训练日志
     */
    private void exportTrainingLog() {
        // 检查是否有训练记录
        if (plan.getSessions().isEmpty()) {
            showAlert(Alert.AlertType.WARNING, "alert.title.warning", "message.export.no.data");
            return;
        }
        
        // 创建文件选择器
        FileChooser fileChooser = new FileChooser();
        fileChooser.setTitle(languageManager.getString("dialog.export.log.title"));
        
        // 设置文件扩展名过滤器
        FileChooser.ExtensionFilter csvFilter = new FileChooser.ExtensionFilter(
                languageManager.getString("file.filter.csv"), "*.csv");
        FileChooser.ExtensionFilter txtFilter = new FileChooser.ExtensionFilter(
                languageManager.getString("file.filter.txt"), "*.txt");
        fileChooser.getExtensionFilters().addAll(csvFilter, txtFilter);
        fileChooser.setSelectedExtensionFilter(csvFilter);
        
        // 设置默认文件名
        String defaultFileName = plan.getName() + "_" + 
                LocalDate.now().format(DateTimeFormatter.ofPattern("yyyyMMdd")) + ".csv";
        fileChooser.setInitialFileName(defaultFileName);
        
        // 获取当前窗口
        Stage stage = (Stage) getScene().getWindow();
        File file = fileChooser.showSaveDialog(stage);
        
        if (file != null) {
            try {
                TrainingLogExporter exporter = new TrainingLogExporter();
                String filePath = file.getAbsolutePath();
                
                // 根据文件扩展名选择导出格式
                if (filePath.toLowerCase().endsWith(".csv")) {
                    exporter.exportToCSV(plan, filePath);
                } else {
                    exporter.exportToText(plan, filePath);
                }
                
                showAlert(Alert.AlertType.INFORMATION, "alert.title.info", 
                        "message.export.success", filePath);
            } catch (IOException ex) {
                showAlert(Alert.AlertType.ERROR, "alert.title.error", 
                        "message.export.error", ex.getMessage());
            AppLog.error("导出失败", ex);
            }
        }
    }
    
    /**
     * 显示添加/编辑身体数据对话框（界面/校验由 BodyDataEntryDialog 负责）。
     */
    private void showAddBodyDataDialog(boolean isTarget) {
        BodyDataEntryDialog.show(getScene(), isTarget, this::showAlert).ifPresent(measurement -> {
            if (isTarget) {
                plan.getBodyDataManager().setTargetMeasurement(measurement);
                Toast.success(getScene(), languageManager.getString("message.body.data.target.success"));
            } else {
                plan.getBodyDataManager().addMeasurement(measurement);
                bodyDataStorage.saveBodyData(measurement);
                progressWorkspace.refresh();
                Toast.success(getScene(), languageManager.getString("message.body.data.record.success"));
            }
        });
    }

    /**
     * 显示身体数据对比分析（实现见 BodyDataHistoryDialog）。
     */
    private void showBodyDataComparison() {
        BodyDataHistoryDialog.showComparison(getScene(), plan, this::showAlert);
    }

    /**
     * 显示身体数据历史记录（实现见 BodyDataHistoryDialog）。
     */
    private void showBodyDataHistory() {
        BodyDataHistoryDialog.showHistory(getScene(), plan, bodyDataStorage, this::showAlert,
                progressWorkspace::refresh);
    }

    /**
     * 显示图表分析选择对话框（实现见 TrainingChartDialog）。
     */
    private void showChartAnalysisDialog() {
        TrainingChartDialog.show(getScene(), plan,
                recordTableView.getTableView().getSelectionModel().getSelectedItems(),
                this::showAlert, this::showChartAnalysisWindow);
    }

    /**
     * 显示图表分析窗口
     */
    private void showChartAnalysisWindow(List<TrainingSession> sessions) {
        // 创建临时训练计划用于分析
        TrainingPlan tempPlan = new TrainingPlan("临时分析计划");
        
        // 复制所有动作（避免引用问题）
        for (model.Exercise exercise : plan.getExercises()) {
            tempPlan.addExercise(exercise);
        }
        
        // 添加选中的训练会话
        for (TrainingSession session : sessions) {
            TrainingSession newSession = new TrainingSession(session.getDate());
            for (model.TrainingRecord record : session.getRecords()) {
                newSession.addRecord(record);
            }
            tempPlan.addSession(newSession);
        }
        
        // 复制身体数据
        for (model.BodyMeasurement measurement : plan.getBodyDataManager().getAllMeasurements()) {
            tempPlan.getBodyDataManager().addMeasurement(measurement);
        }
        
        // 创建仪表板（已经包含 ScrollPane）
        ui.dashboard.AnalyticsDashboard dashboard = new ui.dashboard.AnalyticsDashboard();
        javafx.scene.Node dashboardView = dashboard.createDashboard(tempPlan);
        
        // dashboardView 已经是 ScrollPane（继承自 Parent），转换为 Parent 类型
        javafx.scene.Parent rootContainer = (javafx.scene.Parent) dashboardView;
        
        // 创建导出按钮工具栏
        HBox exportToolbar = new HBox(10);
        exportToolbar.setPadding(new Insets(10));
        exportToolbar.setAlignment(Pos.CENTER_RIGHT);
        exportToolbar.getStyleClass().add("chart-export-toolbar");
        
        Button btnExportPNG = new Button(languageManager.getString("btn.export.chart.png"));
        btnExportPNG.getStyleClass().addAll("modern-button", "button-default");
        btnExportPNG.setOnAction(e -> {
            ChartExporter exporter = new ChartExporter();
            boolean success = exporter.exportSceneAsPNG(rootContainer, (Stage) rootContainer.getScene().getWindow(), 
                plan.getName() + "_charts");
            if (success) {
                showAlert(Alert.AlertType.INFORMATION, "alert.title.success", 
                    "message.export.chart.success");
            } else {
                showAlert(Alert.AlertType.ERROR, "alert.title.error", 
                    "message.export.chart.error");
            }
        });
        
        Button btnExportPDF = new Button(languageManager.getString("btn.export.chart.pdf"));
        btnExportPDF.getStyleClass().addAll("modern-button", "button-default");
        btnExportPDF.setOnAction(e -> {
            ChartExporter exporter = new ChartExporter();
            boolean success = exporter.exportSceneAsPDF(rootContainer, (Stage) rootContainer.getScene().getWindow(), 
                plan.getName() + "_charts");
            if (success) {
                showAlert(Alert.AlertType.INFORMATION, "alert.title.success", 
                    "message.export.chart.success");
            } else {
                showAlert(Alert.AlertType.WARNING, "alert.title.warning", 
                    "message.export.chart.pdf.warning");
            }
        });
        
        exportToolbar.getChildren().addAll(btnExportPNG, btnExportPDF);
        
        // 创建主容器，包含工具栏和图表
        VBox mainContainer = new VBox();
        mainContainer.getChildren().addAll(exportToolbar, rootContainer);
        VBox.setVgrow(rootContainer, Priority.ALWAYS);
        
        // 创建自定义标题栏窗口
        CustomWindowSupport.show(languageManager.getString("dialog.chart.analysis.window.title"),
                mainContainer, 1200, 800, getScene());
    }
    
    /**
     * 显示身体数据图表分析（实现见 BodyDataChartDialog）。
     */
    private void showBodyDataChartDialog() {
        BodyDataChartDialog.show(getScene(), plan, bodyMetricChart, this::showAlert);
    }

    /**
     * 导出身体数据（实现见 BodyDataFileDialogs）。
     */
    private void exportBodyData() {
        BodyDataFileDialogs.export(getScene(), plan, this::showAlert);
    }

    /**
     * 加载身体数据（实现见 BodyDataFileDialogs）。
     */
    private void loadBodyData() {
        BodyDataFileDialogs.load(getScene(), plan, bodyDataStorage, this::showAlert, progressWorkspace::refresh);
    }

}
