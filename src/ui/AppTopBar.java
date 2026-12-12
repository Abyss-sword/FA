package ui;

import javafx.application.Platform;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CustomMenuItem;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuBar;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.Tooltip;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCodeCombination;
import javafx.scene.input.KeyCombination;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.stage.Stage;
import javafx.stage.WindowEvent;
import util.LanguageManager;

import java.io.InputStream;
import java.util.Optional;

/**
 * 主窗口顶栏：品牌、菜单、侧栏开关、窗口控制按钮与拖动区。
 *
 * <p>只负责界面与窗口行为，业务动作通过 {@link Actions} 回调给主界面，
 * 避免顶栏和主界面互相持有大量字段。</p>
 */
public final class AppTopBar {

    /** 菜单可跳转的一级页面。 */
    public enum View { TODAY, TRAINING, DIET, BODY, ANALYSIS, PLAN, RECORD }

    /** 顶栏动作回调。 */
    public interface Actions {
        void newRecord();

        void backup();

        void exportTrainingLog();

        void deleteSelectedRecords();

        void manageExercises();

        void refresh();

        void openView(View view);

        void showSettings();

        void showAbout();

        void toggleSidebar();

        /** 打开「账号与工作区」；默认空实现，未接线时入口保持禁用。 */
        default void openAccountCenter() {
        }

        /** 打开「云同步」；默认空实现，未接线时入口保持禁用。 */
        default void openCloudSync() {
        }
    }

    private final Actions actions;
    private final LanguageManager languageManager;

    private HBox topBar;
    private MenuBar menuBar;
    private Menu menuFile, menuEdit, menuView, menuHelp;
    private MenuItem miNewRecord, miBackup, miExportLog, miAccountWorkspace, miCloudSync, miExit;
    private MenuItem miDeleteRecord, miManageExercises;
    private MenuItem miViewPlan, miViewRecord, miViewAnalysis, miViewBody, miRefresh;
    private MenuItem miGuide, miAbout;
    private Button toggleSidebarBtn, btnMinimize, btnMaximize, btnClose;
    private boolean accountCenterAvailable;
    private boolean cloudSyncAvailable;

    public AppTopBar(Actions actions, LanguageManager languageManager) {
        this.actions = actions;
        this.languageManager = languageManager;
    }

    /** 构建顶栏节点。 */
    public Node build() {
        menuBar = new MenuBar();
        menuBar.getStyleClass().add("app-menu-bar");

        menuFile = new Menu();
        miNewRecord = new MenuItem();
        miNewRecord.setOnAction(e -> actions.newRecord());
        miBackup = new MenuItem();
        miBackup.setOnAction(e -> actions.backup());
        miExportLog = new MenuItem();
        miExportLog.setOnAction(e -> actions.exportTrainingLog());
        miAccountWorkspace = createAccountMenuItem();
        miCloudSync = createCloudSyncMenuItem();
        miExit = new MenuItem();
        miExit.setOnAction(e -> Platform.exit());
        menuFile.getItems().addAll(miNewRecord, miBackup, miExportLog, miAccountWorkspace,
                miCloudSync, new SeparatorMenuItem(), miExit);

        menuEdit = new Menu();
        miDeleteRecord = new MenuItem();
        miDeleteRecord.setOnAction(e -> actions.deleteSelectedRecords());
        miManageExercises = new MenuItem();
        miManageExercises.setOnAction(e -> actions.manageExercises());
        menuEdit.getItems().addAll(miDeleteRecord, miManageExercises);

        menuView = new Menu();
        miViewPlan = new MenuItem();
        miViewPlan.setOnAction(e -> actions.openView(View.PLAN));
        miViewRecord = new MenuItem();
        miViewRecord.setOnAction(e -> actions.openView(View.RECORD));
        miViewAnalysis = new MenuItem();
        miViewAnalysis.setOnAction(e -> actions.openView(View.ANALYSIS));
        miViewBody = new MenuItem();
        miViewBody.setOnAction(e -> actions.openView(View.BODY));
        miRefresh = new MenuItem();
        miRefresh.setOnAction(e -> actions.refresh());
        menuView.getItems().addAll(miViewPlan, miViewRecord, miViewAnalysis, miViewBody,
                new SeparatorMenuItem(), miRefresh);

        menuHelp = new Menu();
        miGuide = new MenuItem();
        miGuide.setOnAction(e -> actions.showSettings());
        miAbout = new MenuItem();
        miAbout.setOnAction(e -> actions.showAbout());
        menuHelp.getItems().addAll(miGuide, miAbout);

        menuBar.getMenus().addAll(menuFile, menuEdit, menuView, menuHelp);
        updateTexts();

        // 侧边栏收起按钮移入顶部栏
        toggleSidebarBtn = new Button("<");
        toggleSidebarBtn.getStyleClass().addAll("window-control-button", "sidebar-top-toggle");
        toggleSidebarBtn.setFocusTraversable(false);
        toggleSidebarBtn.setOnAction(e -> actions.toggleSidebar());
        setSidebarExpanded(true);

        // 中间拖动区域（无边框窗口移动）
        Region dragSpacer = new Region();
        HBox.setHgrow(dragSpacer, Priority.ALWAYS);
        dragSpacer.setMinWidth(20);
        installDrag(dragSpacer);

        // 右侧窗口控制按钮
        btnMinimize = new Button("—");
        btnMaximize = new Button("□");
        btnClose = new Button("✕");
        for (Button button : new Button[]{btnMinimize, btnMaximize, btnClose}) {
            button.getStyleClass().add("window-control-button");
            button.setFocusTraversable(false);
        }
        btnClose.getStyleClass().add("window-close-button");
        btnMinimize.setOnAction(e -> windowStage().ifPresent(stage -> stage.setIconified(true)));
        btnMaximize.setOnAction(e -> toggleMaximize());
        btnClose.setOnAction(e -> windowStage().ifPresent(stage -> {
            WindowEvent closeEvent = new WindowEvent(stage, WindowEvent.WINDOW_CLOSE_REQUEST);
            stage.fireEvent(closeEvent);
            if (!closeEvent.isConsumed() && stage.isShowing()) {
                stage.close();
            }
        }));

        Node appMark = createAppMark();
        topBar = new HBox(4, toggleSidebarBtn, appMark, menuBar, dragSpacer,
                btnMinimize, btnMaximize, btnClose);
        topBar.getStyleClass().add("app-top-bar");
        topBar.setAlignment(Pos.CENTER_LEFT);
        return topBar;
    }

    /** 语言切换时刷新菜单文案。 */
    public void updateTexts() {
        if (menuFile == null) {
            return;
        }
        menuFile.setText(languageManager.getString("menu.file"));
        menuEdit.setText(languageManager.getString("menu.edit"));
        menuView.setText(languageManager.getString("menu.view"));
        menuHelp.setText(languageManager.getString("menu.help"));
        miNewRecord.setText(languageManager.getString("menu.file.new.record"));
        miBackup.setText(languageManager.getString("menu.file.backup"));
        miExportLog.setText(languageManager.getString("menu.file.export.log"));
        if (!accountCenterAvailable && miAccountWorkspace instanceof CustomMenuItem custom
                && custom.getContent() instanceof javafx.scene.control.Label hint) {
            hint.setText(languageManager.getString("workspace.menu.account"));
        } else if (miAccountWorkspace != null) {
            miAccountWorkspace.setText(languageManager.getString("workspace.menu.account"));
        }
        miExit.setText(languageManager.getString("menu.file.exit"));
        updateCloudSyncText();
        miDeleteRecord.setText(languageManager.getString("menu.edit.delete.record"));
        miManageExercises.setText(languageManager.getString("menu.edit.manage.exercises"));
        miViewPlan.setText(languageManager.getString("menu.view.plan"));
        miViewRecord.setText(languageManager.getString("menu.view.record"));
        miViewAnalysis.setText(languageManager.getString("menu.view.analysis"));
        miViewBody.setText(languageManager.getString("menu.view.body"));
        miRefresh.setText(languageManager.getString("menu.view.refresh"));
        miGuide.setText(languageManager.getString("menu.help.guide"));
        miAbout.setText(languageManager.getString("menu.help.about"));
    }

    /**
     * 设置「账号与工作区」入口是否可用。
     *
     * <p>MainView 在未注入账号中心回调时保持禁用并给出 tooltip；接线后恢复可点击。
     * JavaFX 的普通 {@link MenuItem} 不支持 tooltip，因此禁用态使用 {@link CustomMenuItem}
     * 包裹一个带 tooltip 的 Label；两种形态共用 id 与菜单位置。</p>
     */
    public void setAccountCenterAvailable(boolean available) {
        if (this.accountCenterAvailable == available) {
            return;
        }
        this.accountCenterAvailable = available;
        if (menuFile == null) {
            return;
        }
        MenuItem replacement = createAccountMenuItem();
        int index = menuFile.getItems().indexOf(miAccountWorkspace);
        if (index >= 0) {
            menuFile.getItems().set(index, replacement);
        } else {
            menuFile.getItems().add(replacement);
        }
        miAccountWorkspace = replacement;
        updateTexts();
    }

    /** 设置「云同步」入口是否可用（未接线时禁用并给 tooltip）。 */
    public void setCloudSyncAvailable(boolean available) {
        if (this.cloudSyncAvailable == available) {
            return;
        }
        this.cloudSyncAvailable = available;
        if (menuFile == null) {
            return;
        }
        MenuItem replacement = createCloudSyncMenuItem();
        int index = menuFile.getItems().indexOf(miCloudSync);
        if (index >= 0) {
            menuFile.getItems().set(index, replacement);
        } else {
            menuFile.getItems().add(replacement);
        }
        miCloudSync = replacement;
        updateCloudSyncText();
    }

    private void updateCloudSyncText() {
        if (miCloudSync == null) {
            return;
        }
        if (!cloudSyncAvailable && miCloudSync instanceof CustomMenuItem custom
                && custom.getContent() instanceof javafx.scene.control.Label hint) {
            hint.setText(languageManager.getString("sync.menu.entry"));
        } else {
            miCloudSync.setText(languageManager.getString("sync.menu.entry"));
        }
    }

    private MenuItem createCloudSyncMenuItem() {
        if (cloudSyncAvailable) {
            MenuItem item = new MenuItem(languageManager.getString("sync.menu.entry"));
            item.setId("menu-cloud-sync");
            item.setOnAction(e -> actions.openCloudSync());
            return item;
        }
        javafx.scene.control.Label label = new javafx.scene.control.Label(
                languageManager.getString("sync.menu.entry"));
        label.setMaxWidth(Double.MAX_VALUE);
        label.setTooltip(new Tooltip(
                languageManager.getString("sync.menu.entry.disabled")));
        CustomMenuItem item = new CustomMenuItem(label, true);
        item.setId("menu-cloud-sync");
        item.setDisable(true);
        return item;
    }

    /** 按当前可用状态创建普通菜单项或带 tooltip 的禁用项。 */
    private MenuItem createAccountMenuItem() {
        if (accountCenterAvailable) {
            MenuItem item = new MenuItem(languageManager.getString("workspace.menu.account"));
            item.setId("menu-account-workspace");
            item.setOnAction(e -> actions.openAccountCenter());
            return item;
        }
        javafx.scene.control.Label label = new javafx.scene.control.Label(
                languageManager.getString("workspace.menu.account"));
        label.setMaxWidth(Double.MAX_VALUE);
        label.setTooltip(new Tooltip(
                languageManager.getString("workspace.menu.account.disabled")));
        CustomMenuItem item = new CustomMenuItem(label, true);
        item.setId("menu-account-workspace");
        item.setDisable(true);
        return item;
    }

    /** 同步侧边栏展开状态（箭头方向、提示与无障碍文本）。 */
    public void setSidebarExpanded(boolean expanded) {
        if (toggleSidebarBtn == null) {
            return;
        }
        toggleSidebarBtn.setText(expanded ? "<" : ">");
        String text = languageManager.getString(
                expanded ? "tooltip.sidebar.collapse" : "tooltip.sidebar.expand");
        toggleSidebarBtn.setTooltip(new Tooltip(text));
        toggleSidebarBtn.setAccessibleText(text);
    }

    /** 键盘导航：Ctrl+1..5 切换一级页面，Ctrl+R 刷新数据。 */
    public void installShortcuts(Scene scene) {
        if (scene == null) {
            return;
        }
        putShortcut(scene, KeyCode.DIGIT1, View.TODAY);
        putShortcut(scene, KeyCode.DIGIT2, View.TRAINING);
        putShortcut(scene, KeyCode.DIGIT3, View.DIET);
        putShortcut(scene, KeyCode.DIGIT4, View.BODY);
        putShortcut(scene, KeyCode.DIGIT5, View.ANALYSIS);
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.R, KeyCombination.SHORTCUT_DOWN),
                actions::refresh);
        // 快速录入：Ctrl+N 直接新建训练记录
        scene.getAccelerators().put(new KeyCodeCombination(KeyCode.N, KeyCombination.SHORTCUT_DOWN),
                actions::newRecord);
    }

    private void putShortcut(Scene scene, KeyCode key, View view) {
        scene.getAccelerators().put(new KeyCodeCombination(key, KeyCombination.SHORTCUT_DOWN),
                () -> actions.openView(view));
    }

    private Optional<Stage> windowStage() {
        if (topBar != null && topBar.getScene() != null
                && topBar.getScene().getWindow() instanceof Stage stage) {
            return Optional.of(stage);
        }
        return Optional.empty();
    }

    /** 最大化/还原（无边框窗口没有系统按钮）。 */
    private void toggleMaximize() {
        windowStage().ifPresent(stage -> {
            stage.setMaximized(!stage.isMaximized());
            btnMaximize.setText(stage.isMaximized() ? "❐" : "□");
        });
    }

    /** 顶部空白区域拖动移动窗口，双击最大化/还原。 */
    private void installDrag(Region area) {
        final double[] offset = new double[2];
        area.setOnMousePressed(event -> windowStage().ifPresent(stage -> {
            offset[0] = event.getScreenX() - stage.getX();
            offset[1] = event.getScreenY() - stage.getY();
        }));
        area.setOnMouseDragged(event -> windowStage().ifPresent(stage -> {
            if (stage.isMaximized()) {
                return;
            }
            stage.setX(event.getScreenX() - offset[0]);
            stage.setY(event.getScreenY() - offset[1]);
        }));
        area.setOnMouseClicked(event -> {
            if (event.getClickCount() == 2) {
                toggleMaximize();
            }
        });
    }

    /** 顶栏品牌：优先使用应用图标，资源缺失时退回 FA 方块。 */
    private Node createAppMark() {
        try (InputStream stream = getClass().getResourceAsStream("/resources/icons/app.png")) {
            if (stream != null) {
                ImageView imageView = new ImageView(new Image(stream));
                imageView.setFitWidth(24);
                imageView.setFitHeight(24);
                imageView.setPreserveRatio(true);
                javafx.scene.shape.Rectangle clip = new javafx.scene.shape.Rectangle(24, 24);
                clip.setArcWidth(7);
                clip.setArcHeight(7);
                imageView.setClip(clip);
                imageView.getStyleClass().add("app-mark-image");
                return imageView;
            }
        } catch (Exception ignored) {
            // 使用文字回退
        }
        javafx.scene.control.Label fallback = new javafx.scene.control.Label("FA");
        fallback.getStyleClass().add("app-mark");
        return fallback;
    }
}
