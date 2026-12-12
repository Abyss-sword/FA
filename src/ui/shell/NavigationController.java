package ui.shell;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import util.LanguageManager;

import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 3.2 主导航：左侧 5 个一级页面 + 底部数据管理/设置，右侧为页面宿主。
 *
 * <p>替换 3.1 的“顶部一级 TabPane + 左侧工具侧栏”双导航。导航只负责切换与持久化选中项，
 * 页面构造、刷新与业务回调仍由 MainView 装配。收起态保留图标与 tooltip，快捷键由 MainView 绑定。
 */
public final class NavigationController {

    /** 导航持久化键（与 3.1 的 ui.lastView 兼容，值为页面序号）。 */
    public static final String LAST_VIEW_KEY = util.AppPreferences.LAST_VIEW;

    private static final double EXPANDED_WIDTH = 224;
    private static final double COLLAPSED_WIDTH = 64;

    private final LanguageManager language = LanguageManager.getInstance();
    private final BorderPane root = new BorderPane();
    private final VBox rail = new VBox(2);
    private final VBox navBox = new VBox(2);
    private final VBox footerBox = new VBox(2);
    private final StackPane host = new StackPane();
    private final Label groupData = new Label();
    private final Label statusLabel = new Label();
    private final HBox statusRow;
    private final Map<AppPage, Button> navButtons = new EnumMap<>(AppPage.class);
    private final Map<AppPage, Label> navLabels = new EnumMap<>(AppPage.class);
    private final Map<AppPage, Label> navKeys = new EnumMap<>(AppPage.class);
    private final Map<AppPage, Node> pages = new EnumMap<>(AppPage.class);
    private final Map<String, Button> footerButtons = new LinkedHashMap<>();
    private final Map<String, String> footerTextKeys = new LinkedHashMap<>();
    private final Map<String, Label> footerLabels = new LinkedHashMap<>();
    private final Map<String, Runnable> footerActions = new LinkedHashMap<>();

    private AppPage current;
    private Consumer<AppPage> onSelect = page -> { };
    private boolean collapsed;

    public NavigationController() {
        root.getStyleClass().add("app-body");
        rail.getStyleClass().add("rail");
        host.getStyleClass().add("page-host");
        host.setAlignment(Pos.TOP_LEFT);
        root.setLeft(rail);
        root.setCenter(host);

        for (AppPage page : AppPage.values()) {
            Button button = createNavButton(page);
            navBox.getChildren().add(button);
        }
        groupData.getStyleClass().add("nav-group");
        footerBox.getStyleClass().add("nav-footer");
        statusLabel.getStyleClass().add("nav-status");

        Region spacer = new Region();
        VBox.setVgrow(spacer, Priority.ALWAYS);
        Region dot = new Region();
        dot.getStyleClass().add("nav-status-dot");
        statusRow = new HBox(8, dot, statusLabel);
        statusRow.getStyleClass().add("nav-status-row");
        statusRow.setAlignment(Pos.CENTER_LEFT);

        rail.getChildren().addAll(navBox, spacer, groupData, footerBox);
        rail.setPadding(new Insets(10, 10, 12, 10));
        applyCollapsedState(false);
        updateTexts();
    }

    /** 壳层 body（左侧导航 + 页面宿主）。 */
    public Node view() {
        return root;
    }

    /** 页面切换回调。 */
    public void setOnSelect(Consumer<AppPage> onSelect) {
        this.onSelect = onSelect == null ? page -> { } : onSelect;
    }

    /** 注册页面内容；同一个页面重复注册会替换内容（语言切换时重建页面用）。 */
    public void register(AppPage page, Node content) {
        if (page == null || content == null) {
            return;
        }
        Node previous = pages.get(page);
        if (previous != null) {
            host.getChildren().remove(previous);
        }
        pages.put(page, content);
        content.setVisible(false);
        content.setManaged(false);
        host.getChildren().add(content);
        if (current == page) {
            content.setVisible(true);
            content.setManaged(true);
            content.toFront();
        }
    }

    /** 切换页面；未注册时忽略。 */
    public void show(AppPage page) {
        if (page == null || !pages.containsKey(page)) {
            return;
        }
        current = page;
        for (Map.Entry<AppPage, Node> entry : pages.entrySet()) {
            boolean active = entry.getKey() == page;
            entry.getValue().setVisible(active);
            entry.getValue().setManaged(active);
        }
        pages.get(page).toFront();
        ui.motion.Motion.pageIn(pages.get(page));
        for (Map.Entry<AppPage, Button> entry : navButtons.entrySet()) {
            entry.getValue().getStyleClass().remove("nav-item-active");
            if (entry.getKey() == page) {
                entry.getValue().getStyleClass().add("nav-item-active");
            }
        }
        util.AppPreferences.setInt(LAST_VIEW_KEY, page.index());
        onSelect.accept(page);
    }

    /** 当前页面（未选择时为 null）。 */
    public AppPage current() {
        return current;
    }

    /** 恢复上次页面（越界回落今日）。 */
    public void restoreLastPage() {
        int index = util.AppPreferences.getInt(LAST_VIEW_KEY, 0);
        AppPage[] values = AppPage.values();
        AppPage page = index >= 0 && index < values.length ? values[index] : AppPage.TODAY;
        show(page);
    }

    /** 添加底部低频入口（数据管理/设置）。 */
    public void addFooterAction(String id, String textKey, String iconName, Runnable action) {
        if (id == null || footerButtons.containsKey(id)) {
            return;
        }
        Label label = new Label(language.getString(textKey));
        label.getStyleClass().add("nav-item-label");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox graphic = new HBox(10, Icons.of(iconName, 16), label, spacer);
        graphic.setAlignment(Pos.CENTER_LEFT);
        Button button = new Button();
        button.setGraphic(graphic);
        button.setMaxWidth(Double.MAX_VALUE);
        button.setAlignment(Pos.CENTER_LEFT);
        button.getStyleClass().addAll("nav-item", "nav-item-foot");
        button.setFocusTraversable(false);
        button.setOnAction(event -> action.run());
        footerButtons.put(id, button);
        footerTextKeys.put(id, textKey);
        footerLabels.put(id, label);
        footerActions.put(id, action);
        footerBox.getChildren().add(button);
    }

    /** 触发底部入口（供菜单/快捷键复用同一动作）。 */
    public void fireFooterAction(String id) {
        Runnable action = footerActions.get(id);
        if (action != null) {
            action.run();
        }
    }

    /** 收起/展开左侧导航。 */
    public void setCollapsed(boolean collapsed) {
        if (this.collapsed == collapsed) {
            return;
        }
        applyCollapsedState(collapsed);
        updateTexts();
    }

    /** 是否收起。 */
    public boolean isCollapsed() {
        return collapsed;
    }

    /** 语言切换后刷新导航文案与 tooltip。 */
    public void updateTexts() {
        for (AppPage page : AppPage.values()) {
            Label label = navLabels.get(page);
            if (label != null) {
                label.setText(language.getString(page.titleKey()));
            }
            Label key = navKeys.get(page);
            if (key != null) {
                key.setText(String.valueOf(page.index() + 1));
            }
            Button button = navButtons.get(page);
            if (button != null) {
                button.setTooltip(new Tooltip(language.getString(page.titleKey())));
            }
        }
        for (Map.Entry<String, String> entry : footerTextKeys.entrySet()) {
            Label label = footerLabels.get(entry.getKey());
            if (label != null) {
                label.setText(language.getString(entry.getValue()));
            }
            Button button = footerButtons.get(entry.getKey());
            if (button != null) {
                button.setTooltip(new Tooltip(language.getString(entry.getValue())));
            }
        }
        groupData.setText(language.getString("nav.group.data"));
        statusLabel.setText(language.getString("nav.status.local"));
        boolean hide = collapsed;
        for (Label label : navLabels.values()) {
            label.setVisible(!hide);
            label.setManaged(!hide);
        }
        for (Label key : navKeys.values()) {
            key.setVisible(!hide);
            key.setManaged(!hide);
        }
        for (Label label : footerLabels.values()) {
            label.setVisible(!hide);
            label.setManaged(!hide);
        }
        groupData.setVisible(!hide);
        groupData.setManaged(!hide);
    }

    private void applyCollapsedState(boolean collapsed) {
        this.collapsed = collapsed;
        double width = collapsed ? COLLAPSED_WIDTH : EXPANDED_WIDTH;
        if (rail.getScene() == null) {
            rail.setMinWidth(width);
            rail.setPrefWidth(width);
            rail.setMaxWidth(width);
        } else {
            double from = rail.getWidth() > 0 ? rail.getWidth() : rail.getPrefWidth();
            rail.setMinWidth(0);
            rail.setMaxWidth(Double.MAX_VALUE);
            ui.motion.Motion.animateWidth(rail, from, width, () -> {
                rail.setMinWidth(width);
                rail.setPrefWidth(width);
                rail.setMaxWidth(width);
            });
        }
        for (Button button : navButtons.values()) {
            button.setAlignment(collapsed ? Pos.CENTER : Pos.CENTER_LEFT);
        }
        for (Button button : footerButtons.values()) {
            button.setAlignment(collapsed ? Pos.CENTER : Pos.CENTER_LEFT);
        }
        updateTexts();
    }

    private Button createNavButton(AppPage page) {
        String icon = switch (page) {
            case TODAY -> "today";
            case TRAINING -> "training";
            case DIET -> "diet";
            case PROGRESS -> "progress";
            case COACH -> "coach";
        };
        Label label = new Label(language.getString(page.titleKey()));
        label.getStyleClass().add("nav-item-label");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        Label key = new Label(String.valueOf(page.index() + 1));
        key.getStyleClass().add("nav-item-key");
        HBox graphic = new HBox(10, Icons.of(icon, 18), label, spacer, key);
        graphic.setAlignment(Pos.CENTER_LEFT);
        graphic.setMaxWidth(Double.MAX_VALUE);
        Button button = new Button();
        button.setGraphic(graphic);
        button.setMaxWidth(Double.MAX_VALUE);
        button.setAlignment(Pos.CENTER_LEFT);
        button.getStyleClass().add("nav-item");
        button.setFocusTraversable(false);
        button.setId("nav-" + page.id());
        button.setOnAction(event -> show(page));
        navLabels.put(page, label);
        navKeys.put(page, key);
        navButtons.put(page, button);
        return button;
    }
}
