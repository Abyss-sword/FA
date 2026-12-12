package ui.shell;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import util.AppInfo;
import util.LanguageManager;

/**
 * 3.2 应用外壳：标题栏（菜单/品牌/窗口控制）+ 左侧主导航 + 底栏状态。
 *
 * <p>壳层不承载业务，只负责布局与全局状态；页面内容由 {@link NavigationController} 的宿主区承载。
 * 与旧 MainView 的差异：删除顶部一级 TabPane，导航只有一套。
 */
public final class ApplicationShell extends BorderPane {

    private final NavigationController navigation;
    private final Label statusLabel = new Label();
    private final Label versionLabel = new Label();
    private final LanguageManager language = LanguageManager.getInstance();

    public ApplicationShell(Node titleBar, NavigationController navigation) {
        this.navigation = navigation;
        getStyleClass().add("app-shell");
        setTop(titleBar);
        setCenter(navigation.view());
        setBottom(buildStatusBar());
        updateTexts();
    }

    /** 主导航控制器（对外暴露用于页面切换与快捷键）。 */
    public NavigationController navigation() {
        return navigation;
    }

    /** 底栏左侧状态文案（如“本地数据 · 离线可用”）。 */
    public void setStatus(String text) {
        statusLabel.setText(text == null ? "" : text);
    }

    private Node buildStatusBar() {
        Region dot = new Region();
        dot.getStyleClass().add("shell-status-dot");
        statusLabel.getStyleClass().add("shell-status-text");
        versionLabel.getStyleClass().add("shell-version");
        HBox left = new HBox(8, dot, statusLabel);
        left.setAlignment(Pos.CENTER_LEFT);
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox bar = new HBox(8, left, spacer, versionLabel);
        bar.setAlignment(Pos.CENTER_LEFT);
        bar.setPadding(new Insets(0, 14, 0, 16));
        bar.getStyleClass().add("shell-status-bar");
        return bar;
    }

    /** 语言切换后刷新壳层文案。 */
    public void updateTexts() {
        statusLabel.setText(language.getString("shell.status.local"));
        versionLabel.setText("v" + AppInfo.VERSION);
        navigation.updateTexts();
    }
}
