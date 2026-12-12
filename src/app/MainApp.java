package app;

import java.util.Locale;
import application.cloud.CloudTokenStore;
import application.cloud.credentials.WindowsDpapiCloudTokenStore;
import application.cloud.session.CloudAccountCoordinator;
import application.cloud.session.CloudSessionManager;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.*;
import javafx.scene.image.Image;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import model.TrainingPlan;
import service.*;
import storage.MemoryTrainingPlanStorage;
import ui.MainView;
import util.AppLog;
import util.LanguageManager;

/**
 * 健身训练分析系统主应用程序
 * 
 * 功能特性：
 * - 训练记录管理：记录和管理训练动作、重量、次数、组数等
 * - 训练量分析：自动计算训练量和平均训练量
 * - 强度评估：基于%1RM和RPE评估训练强度等级
 * - 疲劳评估：基于恢复成本模型评估疲劳等级
 * - 进度分析：基于趋势分析评估训练进度
 * - 伤害风险评估：综合分析训练量、强度和疲劳度评估风险
 * - 智能建议：基于分析结果生成个性化训练建议
 * - 可视化报告：生成格式化的综合分析报告
 * 
 * @author Fitness Analyzer Team
 * @version 3.0
 */
public class MainApp extends Application {

    /** 3.4-A：当前窗口与工作区启动状态（账号中心/安全切换使用）。 */
    private Stage primaryStage;
    private MainView mainView;
    private app.WorkspaceStartup.Prepared workspaceStartup;
    /** 3.4-B：云账号会话与工作区/云绑定协调器；未配置或初始化失败时保持纯本地模式。 */
    private CloudSessionManager cloudSession;
    private CloudAccountCoordinator cloudCoordinator;
    /** 3.5-B：云同步运行时（自动调度 + 最小 UI 共用）；未配置云账号时为 null。 */
    private application.sync.SyncRuntime syncRuntime;

    static {
        configureSqliteTemp();
    }

    /**
     * RC3：把 SQLite 原生库临时目录固定到应用数据目录，避免使用全局 %TEMP% 时
     * 旧进程残留 DLL 造成 AccessDenied/重复加载（jpackage 启动问题根因）。
     */
    private static void configureSqliteTemp() {
        try {
            // RC3：始终使用应用自己的临时目录，禁止沿用 jpackage/全局 %TEMP% 中可能被
            // 旧进程锁住的 sqlite 原生 DLL。
            String dataDir = System.getProperty("fitnessanalyzer.dataDir");
            if (dataDir == null || dataDir.isBlank()) {
                dataDir = System.getenv(util.StoragePaths.DATA_DIR_ENV);
            }
            java.nio.file.Path base;
            if (dataDir != null && !dataDir.isBlank()) {
                base = java.nio.file.Path.of(dataDir);
            } else {
                String appData = System.getenv("APPDATA");
                if (appData != null && !appData.isBlank()) {
                    base = java.nio.file.Path.of(appData, "FitnessAnalyzer");
                } else {
                    base = java.nio.file.Path.of(System.getProperty("user.home", "."),
                            ".fitnessanalyzer");
                }
            }
            java.nio.file.Path temp = base.resolve("tmp");
            java.nio.file.Files.createDirectories(temp);
            System.setProperty("org.sqlite.tmpdir", temp.toAbsolutePath().toString());
            System.setProperty("java.io.tmpdir", temp.toAbsolutePath().toString());
        } catch (Throwable ignored) {
            // 不能因为临时目录设置失败而阻断启动；SQLite 仍会回退到原临时目录。
        }
    }

    private static String lang(String key, String fallback) {
        try {
            return util.LanguageManager.getInstance().getString(key);
        } catch (Exception ex) {
            return fallback;
        }
    }

    private static void handleUncaughtException(Thread thread, Throwable throwable) {
        AppLog.error("未捕获异常（线程 " + thread.getName() + "）", throwable);
        Runnable show = () -> {
            try {
                Alert alert = new Alert(Alert.AlertType.ERROR);
                alert.setTitle(lang("app.title", "FitnessAnalyzer"));
                alert.setHeaderText(lang("alert.title.error", "操作失败"));
                alert.setContentText(throwable.getMessage() == null
                        ? throwable.getClass().getSimpleName()
                        : throwable.getMessage());
                javafx.scene.Scene owner = javafx.stage.Window.getWindows().stream()
                        .filter(javafx.stage.Window::isShowing)
                        .map(javafx.stage.Window::getScene)
                        .filter(java.util.Objects::nonNull)
                        .findFirst().orElse(null);
                ui.StyleSupport.applyAlertStyles(alert, owner);
                alert.showAndWait();
            } catch (Throwable ignored) {
                // 连错误对话框都弹不出来时只能依赖日志
            }
        };
        if (Platform.isFxApplicationThread()) {
            show.run();
        } else {
            Platform.runLater(show);
        }
    }

    /**
     * 应用程序启动方法
     * 初始化数据存储、服务类和用户界面
     */
    @Override
    public void start(Stage primaryStage) {
        try {
            // 无边框主窗口：顶部菜单栏自绘，含最小化/最大化/关闭
            primaryStage.initStyle(javafx.stage.StageStyle.UNDECORATED);
            // 3.4-B A 启动顺序：解析数据根目录 → 获取根级单实例锁 → 启动编排校验 VERIFIED 目标
            // → StoragePaths.activateWorkspace → Database.initialize → recordSchema 复核。
            // 1) 初始化数据目录（%APPDATA%\FitnessAnalyzer，可用 -Dfitnessanalyzer.dataDir 覆盖），
            //    迁移旧数据并做数据库备份；放在最前面，保证后续所有存储都指向同一目录/同一根。
            util.StoragePaths.initialize();
            // 2) 根级单实例锁：锁在数据根目录（不是工作区目录），覆盖该根下所有工作区。
            if (!app.SingleInstanceGuard.acquire()) {
                Alert running = new Alert(Alert.AlertType.INFORMATION);
                running.setTitle(util.LanguageManager.getInstance().getString("app.single.instance.title"));
                running.setHeaderText(null);
                running.setContentText(util.LanguageManager.getInstance().getString("app.single.instance.message"));
                running.showAndWait();
                Platform.exit();
                return;
            }
            // 3.4-A：身份库 → 旧 V20 数据安全迁移 → 首个/当前本地工作区选择。
            // 必须发生在业务 Database.initialize() 之前，保证业务库路径已指向工作区。
            this.primaryStage = primaryStage;
            // 3) 身份库 → 启动恢复（reconcile）→ 选择/校验 VERIFIED 目标 → 激活业务目录。
            //    目标不是 VERIFIED、目录越界或完整性校验失败时不会激活；新工作区在这里完成首次建表前的准备。
            workspaceStartup = app.WorkspaceStartup.prepare(primaryStage);
            if (workspaceStartup.exitRequested()) {
                app.SingleInstanceGuard.release();
                Platform.exit();
                return;
            }
            // 4) 初始化数据库：建表/建索引、开启外键与 WAL，并做一次完整性检查
            storage.Database.initialize();
            // 5) 复核 integrity_check + user_version 后回写 schema 并标 VERIFIED；失败则标 FAILED 并退出。
            app.WorkspaceStartup.recordSchema(workspaceStartup);
            // 3.4-B：云账号为可选能力；初始化失败/未配置时不得阻塞本地业务。
            initCloudAccount();
            // 3.5-B：装配云同步运行时（默认关闭；启用后启动即尝试一次，此后每 5 分钟后台重试）。
            startSyncRuntime();

            // 设置默认Locale以支持DatePicker等控件的本地化，以及ButtonType按钮文本的本地化
            LanguageManager langManager = LanguageManager.getInstance();
            Locale locale = langManager.getCurrentLanguage().getLocale();
            Locale.setDefault(Locale.Category.FORMAT, locale);
            Locale.setDefault(Locale.Category.DISPLAY, locale);
            
            // 初始化存储与示例计划：优先加载磁盘上已保存的计划，避免自定义动作库丢失
            MemoryTrainingPlanStorage memoryStorage = new MemoryTrainingPlanStorage();
            TrainingPlan demoPlan = memoryStorage.getDemoPlan();
            try {
                storage.DatabaseTrainingPlanStorage planDbStorage = new storage.DatabaseTrainingPlanStorage();
                // 旧 training_plans.dat 只在数据库缺少该计划时导入一次，之后计划定义只认 SQLite
                storage.LegacyPlanFileImporter.importIfNeeded(planDbStorage);
                TrainingPlan savedPlan = planDbStorage.loadPlanDefinition(demoPlan.getName());
                if (savedPlan != null) {
                    demoPlan = savedPlan;
                    AppLog.info("已从数据库加载训练计划定义：" + demoPlan.getName());
                }
            } catch (Exception ex) {
                AppLog.warn("加载已保存计划失败，回退默认动作库：" + ex.getMessage());
            }

            VolumeCalculator volumeCalculator = new VolumeCalculator();
            IntensityCalculator intensityCalculator = new IntensityCalculator();
            FatigueEstimator fatigueEstimator = new FatigueEstimator();
            
            // 初始化依赖服务
            InjuryRiskAnalyzer injuryRiskAnalyzer = new InjuryRiskAnalyzer(
                volumeCalculator, intensityCalculator, fatigueEstimator);
            
            ProgressAnalyzer progressAnalyzer = new ProgressAnalyzer(
                intensityCalculator, fatigueEstimator);
            
            PlanScoringService scoringService = new PlanScoringService(
                volumeCalculator, intensityCalculator, fatigueEstimator, injuryRiskAnalyzer);
            
            TrainingSuggestionEngine suggestionEngine = new TrainingSuggestionEngine(
                volumeCalculator, intensityCalculator, fatigueEstimator, progressAnalyzer);

            // 创建主界面（7 参构造器：账号与工作区入口）
            mainView = new MainView(
                demoPlan, scoringService, progressAnalyzer, 
                fatigueEstimator, suggestionEngine, injuryRiskAnalyzer,
                this::openAccountCenter, this::openCloudSync);

            // 设置场景和窗口属性
            Scene scene = new Scene(mainView, 1180, 800);
            
            // 设置UI风格管理器的主场景
            util.UIStyleManager styleManager = util.UIStyleManager.getInstance();
            styleManager.setMainScene(scene);
            
            primaryStage.setScene(scene);
            primaryStage.setTitle(langManager.getString("app.title.full"));
            primaryStage.setMinWidth(800);
            primaryStage.setMinHeight(600);
            primaryStage.setResizable(true);
            applySavedWindowState(primaryStage);
            primaryStage.setOnHidden(event -> {
                try {
                    mainView.shutdown();
                } catch (RuntimeException ex) {
                    util.AppLog.warn("取消自适应生命周期失败：" + ex.getMessage());
                }
                if (primaryStage.getScene() != null) {
                    ui.motion.Motion.cleanup(primaryStage.getScene().getRoot());
                }
                saveWindowState(primaryStage);
            });
            ui.WindowResizeSupport.install(primaryStage, scene);
            
            // 设置应用图标
            try {
                // 尝试多种路径方式加载图标
                java.io.InputStream iconStream = null;
                
                // 方法1: 从类路径根目录加载
                iconStream = getClass().getResourceAsStream("/resources/icons/app.png");
                
                // 方法2: 如果方法1失败，尝试相对路径
                if (iconStream == null) {
                    iconStream = getClass().getResourceAsStream("resources/icons/app.png");
                }
                
                // 方法3: 如果方法2也失败，尝试从文件系统加载（开发环境）
                if (iconStream == null) {
                    java.io.File iconFile = new java.io.File("src/resources/icons/app.png");
                    if (iconFile.exists()) {
                        iconStream = new java.io.FileInputStream(iconFile);
                    }
                }
                
                if (iconStream != null) {
                    Image appIcon = new Image(iconStream);
                    primaryStage.getIcons().add(appIcon);
                    AppLog.info("成功加载应用图标");
                } else {
                    AppLog.warn("警告: 无法找到应用图标文件");
                }
            } catch (Exception e) {
                AppLog.warn("无法加载应用图标: " + e.getMessage());
            }
            
            // 监听语言变化，更新窗口标题
            langManager.currentLanguageProperty().addListener((obs, oldVal, newVal) -> {
                primaryStage.setTitle(langManager.getString("app.title.full"));
            });
            
            // 显示欢迎对话框
            
            // 欢迎页单独出现：主窗口尚未显示；关闭欢迎页后再进入主界面
            ui.WelcomeDialog.Route welcomeRoute = ui.identity.WorkspaceLaunchDialog.wasShown()
                    ? null : ui.WelcomeDialog.show(primaryStage);
            primaryStage.show();
            app.WorkspaceStartup.showBootstrapNotices(primaryStage, workspaceStartup);
            ui.StyleSupport.installPopupThemingListener();
            app.WinWindowStyle.enableTaskbarMinimize();
            util.UiScale.apply(scene);
            util.AppFont.apply(scene.getRoot());
            // 欢迎页与首次设置各自独立判断；欢迎页关闭后仍要进入首次设置
            javafx.application.Platform.runLater(() -> {
                if (ui.identity.WorkspaceLaunchDialog.consumeSignInRequest()) {
                    ui.identity.AccountCenterDialog.showSignIn(primaryStage,workspaceStartup.registry(),
                            workspaceStartup.account(),workspaceStartup.workspace(),cloudCoordinator);
                }
                mainView.showFirstRunSetupIfNeeded();
                if(welcomeRoute!=null) mainView.applyWelcomeRoute(welcomeRoute);
            });
            service.TrayService.install(primaryStage);
            service.TrainingReminderService.maybeShowOnStartup(demoPlan, scene);
        } catch (Exception e) {
            AppLog.error("应用程序启动失败", e);
            try {
                app.SingleInstanceGuard.release();
            } catch (RuntimeException ignored) {
                // 启动失败退出时尽量释放根级锁，避免残留锁挡住下一次启动
            }
            try {
                Alert alert = new Alert(Alert.AlertType.ERROR);
                alert.setTitle("FitnessAnalyzer");
                alert.setHeaderText("程序启动失败");
                alert.setContentText(e.getMessage() == null ? e.toString() : e.getMessage());
                alert.showAndWait();
            } catch (Throwable ignored) {
                // 启动阶段连对话框都不可用时仍保留日志
            }
            Platform.exit();
        }
    }

    /**
     * 初始化可选云账号：只在显式启用或配置 OIDC issuer 时创建真实会话；
     * 否则保持 localOnly。任何失败都降级为本地模式，不影响健身业务。
     */
    private void initCloudAccount() {
        try {
            CloudTokenStore tokenStore = new WindowsDpapiCloudTokenStore();
            boolean enabled = Boolean.parseBoolean(System.getProperty("fa.cloud.enabled",
                    System.getenv().getOrDefault("FA_CLOUD_ENABLED", "false")))
                    || System.getProperty("fa.oidc.issuerUri") != null
                    || System.getenv("FA_OIDC_ISSUER_URI") != null;
            cloudSession = enabled
                    ? CloudSessionManager.fromEnvironment(tokenStore)
                    : CloudSessionManager.localOnly(tokenStore);
            cloudCoordinator = new CloudAccountCoordinator(workspaceStartup.registry(),
                    cloudSession, tokenStore);
            if (workspaceStartup != null && workspaceStartup.workspace() != null
                    && cloudCoordinator.isConfigured()) {
                // 只读本地安全存储，异步恢复；即使云服务不可用也不阻塞本地启动。
                cloudCoordinator.restoreForWorkspaceAsync(workspaceStartup.workspace());
            }
        } catch (RuntimeException e) {
            cloudSession = null;
            cloudCoordinator = null;
            AppLog.warn("云账号初始化失败，保持本地模式：" + e.getMessage());
        }
    }

    /** 账号与工作区入口：本地工作区管理 + 真实云账号（如已配置），未配置时保持本地模式。 */
    private void openAccountCenter() {
        app.WorkspaceStartup.openAccountCenter(primaryStage, workspaceStartup, mainView, cloudCoordinator);
    }

    /** 云同步入口：最小对话框（状态/启用/立即同步/冲突提示），不阻塞主线程。 */
    private void openCloudSync() {
        ui.identity.CloudSyncDialog.show(primaryStage);
    }

    /**
     * 装配同步运行时并启动自动调度（daemon 线程）。未选择工作区或云账号未配置时不启动，
     * 本地功能完全不受影响；默认关闭时调度线程不访问网络。
     */
    private void startSyncRuntime() {
        try {
            if (workspaceStartup == null || workspaceStartup.workspace() == null) {
                return;
            }
            syncRuntime = application.sync.SyncRuntime.start(
                    util.StoragePaths.dataDir(),
                    workspaceStartup.workspace(),
                    cloudCoordinator,
                    new application.cloud.credentials.WindowsDpapiKeyProtector(),
                    this::onSessionsImported);
            if (syncRuntime != null) {
                syncRuntime.scheduler().start();
            }
        } catch (RuntimeException failure) {
            syncRuntime = null;
            AppLog.warn("云同步运行时初始化失败，保持本地模式：" + failure.getMessage());
        }
    }

    /** 同步导入会话后的刷新：分析缓存已由导入器重建，这里只刷新 JavaFX 界面。 */
    private void onSessionsImported() {
        Platform.runLater(() -> {
            try {
                if (mainView != null) {
                    mainView.refreshAfterSyncImport();
                }
            } catch (RuntimeException failure) {
                AppLog.warn("同步导入后刷新界面失败：" + failure.getMessage());
            }
        });
    }

    /**
     * 退出前终止后台任务/Agent/Pi、LAN API，checkpoint 业务库，最后释放根级单实例锁。
     *
     * <p>顺序保证：旧进程不再写业务数据 → 数据库 checkpoint 完成 → 根级锁释放后，
     * 自动重启线程才会启动新进程（新进程重新持锁并加载“下次启动工作区”）。</p>
     */
    @Override
    public void stop() {
        try {
            application.sync.SyncRuntime.stop();
        } catch (RuntimeException ignored) {
            // 同步停止失败不阻塞退出流程
        }
        try {
            if (mainView != null) {
                mainView.shutdown();
            }
        } catch (RuntimeException ignored) {
            // 退出流程不因单个服务关闭失败而阻塞
        }
        try {
            api.ApiServerManager.stop();
        } catch (RuntimeException ignored) {
            // 同上
        }
        try {
            if (cloudCoordinator != null) {
                cloudCoordinator.close();
            }
        } catch (RuntimeException ignored) {
            // 云账号关闭失败不影响本地退出
        }
        try {
            storage.Database.closeForWorkspaceSwitch();
        } catch (RuntimeException ignored) {
            // checkpoint 失败不阻塞退出；下次启动会重新做完整性检查
        }
        try {
            app.SingleInstanceGuard.release();
        } catch (RuntimeException ignored) {
            // 释放失败时进程退出也会由操作系统释放文件锁
        }
    }

    /** 恢复上次的窗口大小/位置/最大化状态；越界的坐标会被丢弃，避免窗口跑到屏幕外。 */
    private static void applySavedWindowState(javafx.stage.Stage stage) {
        int width = util.AppPreferences.getInt(util.AppPreferences.WINDOW_WIDTH, 0);
        int height = util.AppPreferences.getInt(util.AppPreferences.WINDOW_HEIGHT, 0);
        if (width >= 800 && height >= 600) {
            stage.setWidth(width);
            stage.setHeight(height);
        }
        int x = util.AppPreferences.getInt(util.AppPreferences.WINDOW_X, Integer.MIN_VALUE);
        int y = util.AppPreferences.getInt(util.AppPreferences.WINDOW_Y, Integer.MIN_VALUE);
        if (x != Integer.MIN_VALUE && y != Integer.MIN_VALUE && isPointOnScreen(x + 80, y + 40)) {
            stage.setX(x);
            stage.setY(y);
        }
        if (util.AppPreferences.getBoolean(util.AppPreferences.WINDOW_MAXIMIZED, false)) {
            stage.setMaximized(true);
        }
    }

    /** 只有当窗口左上角附近仍落在某个屏幕内时才恢复位置。 */
    private static boolean isPointOnScreen(double x, double y) {
        for (javafx.stage.Screen screen : javafx.stage.Screen.getScreens()) {
            if (screen.getVisualBounds().contains(x, y)) {
                return true;
            }
        }
        return false;
    }

    /** 保存窗口状态；最大化时只记标记，避免把全屏尺寸当成普通尺寸存下来。 */
    private static void saveWindowState(javafx.stage.Stage stage) {
        try {
            boolean maximized = stage.isMaximized();
            util.AppPreferences.setBoolean(util.AppPreferences.WINDOW_MAXIMIZED, maximized);
            if (!maximized) {
                util.AppPreferences.setInt(util.AppPreferences.WINDOW_WIDTH, (int) Math.round(stage.getWidth()));
                util.AppPreferences.setInt(util.AppPreferences.WINDOW_HEIGHT, (int) Math.round(stage.getHeight()));
                util.AppPreferences.setInt(util.AppPreferences.WINDOW_X, (int) Math.round(stage.getX()));
                util.AppPreferences.setInt(util.AppPreferences.WINDOW_Y, (int) Math.round(stage.getY()));
            }
        } catch (Exception e) {
            AppLog.warn("保存窗口状态失败：" + e.getMessage());
        }
    }

    /**
     * 应用程序入口
     * @param args 命令行参数
     */
    public static void main(String[] args) {
        // 兜底：把任何未捕获异常写入日志并在界面上提示，避免“点了没反应/静默失败”
        Thread.setDefaultUncaughtExceptionHandler(MainApp::handleUncaughtException);
        launch(args);
    }
}
