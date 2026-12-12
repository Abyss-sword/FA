package ui.identity;

import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.CustomMenuItem;
import javafx.scene.control.Label;
import javafx.scene.control.MenuBar;
import javafx.scene.control.MenuItem;
import javafx.stage.Stage;
import model.TrainingPlan;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import service.FatigueEstimator;
import service.InjuryRiskAnalyzer;
import service.IntensityCalculator;
import service.PlanScoringService;
import service.ProgressAnalyzer;
import service.TrainingSuggestionEngine;
import service.VolumeCalculator;
import storage.Database;
import storage.MemoryTrainingPlanStorage;
import ui.AppTopBar;
import ui.MainView;
import util.LanguageManager;
import util.StoragePaths;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 顶栏「账号与工作区」入口与 MainView 构造器兼容性：
 * 无回调时禁用且带 tooltip，接线后启用并触发回调；6 参构造器保持不变，7 参签名存在。
 */
class AccountWorkspaceEntryTest {

    private static final String MENU_ID = "menu-account-workspace";
    private static boolean fxReady;
    private static Path dataDir;

    @BeforeAll
    static void setUp() throws Exception {
        dataDir = Files.createTempDirectory("fa-identity-ui-entry-");
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, dataDir.toString());
        StoragePaths.resetForTesting();
        LanguageManager.resetForTesting();
        LanguageManager.getInstance().setCurrentLanguage(LanguageManager.Language.CHINESE);
        fxReady = IdentityUiFxSupport.startToolkit();
    }

    @AfterAll
    static void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        LanguageManager.resetForTesting();
    }

    @Test
    @DisplayName("未接线时禁用并带 tooltip；接线后启用并触发回调")
    void accountEntryReflectsWiring() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过 UI 冒烟测试");
        LanguageManager lang = LanguageManager.getInstance();
        int[] opened = {0};
        AppTopBar topBar = new AppTopBar(new NoOpActions(opened), lang);
        Node root = topBar.build();
        MenuBar menuBar = IdentityUiFxSupport.findMenuBar(root);
        assertNotNull(menuBar);

        MenuItem disabledItem = IdentityUiFxSupport.findMenuItemById(menuBar, MENU_ID);
        assertNotNull(disabledItem, "顶栏菜单必须存在 id=" + MENU_ID);
        assertTrue(disabledItem.isDisable(), "没有回调时入口必须禁用");
        assertTrue(disabledItem instanceof CustomMenuItem,
                "禁用态用 CustomMenuItem 包裹，才能提供 tooltip");
        Node customContent = ((CustomMenuItem) disabledItem).getContent();
        assertTrue(customContent instanceof Label);
        Label hint = (Label) customContent;
        assertNotNull(hint.getTooltip(), "禁用态必须给出 tooltip 说明");
        assertEquals(lang.getString("workspace.menu.account.disabled"),
                hint.getTooltip().getText());

        topBar.setAccountCenterAvailable(true);
        MenuItem enabledItem = IdentityUiFxSupport.findMenuItemById(menuBar, MENU_ID);
        assertNotNull(enabledItem);
        assertFalse(enabledItem.isDisable(), "接线后入口必须可用");
        assertFalse(enabledItem instanceof CustomMenuItem,
                "可用态恢复普通 MenuItem 行为");
        enabledItem.fire();
        assertEquals(1, opened[0]);
    }

    @Test
    @DisplayName("MainView 保留 6 参构造器，并新增 7 参 Runnable 构造器")
    void mainViewKeepsCompatibleConstructors() throws Exception {
        Class<?>[] six = {
                TrainingPlan.class, PlanScoringService.class, ProgressAnalyzer.class,
                FatigueEstimator.class, TrainingSuggestionEngine.class, InjuryRiskAnalyzer.class};
        assertNotNull(MainView.class.getConstructor(six), "6 参构造器必须保持不变");
        Class<?>[] seven = {
                TrainingPlan.class, PlanScoringService.class, ProgressAnalyzer.class,
                FatigueEstimator.class, TrainingSuggestionEngine.class, InjuryRiskAnalyzer.class,
                Runnable.class};
        assertNotNull(MainView.class.getConstructor(seven), "7 参构造器必须存在");
    }

    @Test
    @DisplayName("MainView 用 7 参构造器时账号入口启用并调用回调")
    void mainViewWiresAccountCenterCallback() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过 UI 冒烟测试");
        Path mainData = Files.createTempDirectory("fa-mainview-entry-");
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, mainData.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        AtomicBoolean opened = new AtomicBoolean(false);
        try {
            IdentityUiFxSupport.onFx(() -> {
                TrainingPlan plan = new MemoryTrainingPlanStorage().getDemoPlan();
                VolumeCalculator volume = new VolumeCalculator();
                IntensityCalculator intensity = new IntensityCalculator();
                FatigueEstimator fatigue = new FatigueEstimator();
                InjuryRiskAnalyzer risk = new InjuryRiskAnalyzer(volume, intensity, fatigue);
                ProgressAnalyzer progress = new ProgressAnalyzer(intensity, fatigue);
                PlanScoringService scoring = new PlanScoringService(volume, intensity, fatigue, risk);
                TrainingSuggestionEngine suggestion = new TrainingSuggestionEngine(
                        volume, intensity, fatigue, progress);
                MainView view = new MainView(plan, scoring, progress, fatigue, suggestion, risk,
                        () -> opened.set(true));
                Stage stage = new Stage();
                Scene scene = new Scene(view, 1200, 800);
                stage.setScene(scene);
                stage.show();
                MenuBar menuBar = IdentityUiFxSupport.findMenuBar(scene.getRoot());
                assertNotNull(menuBar, "主界面应包含顶栏菜单");
                MenuItem item = IdentityUiFxSupport.findMenuItemById(menuBar, MENU_ID);
                assertNotNull(item);
                assertFalse(item.isDisable(), "传入回调时入口必须可用");
                item.fire();
                view.shutdown();
                stage.close();
                return null;
            });
            assertTrue(opened.get(), "点击入口应调用注入的账号中心回调");
        } finally {
            System.setProperty(StoragePaths.DATA_DIR_PROPERTY, dataDir.toString());
            StoragePaths.resetForTesting();
            Database.resetForTesting();
        }
    }

    /** 顶栏动作桩：只有账号入口需要断言，其余保持空实现。 */
    private static final class NoOpActions implements AppTopBar.Actions {
        private final int[] opened;

        NoOpActions(int[] opened) {
            this.opened = opened;
        }

        @Override public void openAccountCenter() { opened[0]++; }
        @Override public void newRecord() { }
        @Override public void backup() { }
        @Override public void exportTrainingLog() { }
        @Override public void deleteSelectedRecords() { }
        @Override public void manageExercises() { }
        @Override public void refresh() { }
        @Override public void openView(AppTopBar.View view) { }
        @Override public void showSettings() { }
        @Override public void showAbout() { }
        @Override public void toggleSidebar() { }
    }
}