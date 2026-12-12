package ui;

import util.AppLog;

import java.io.File;
import java.io.InputStream;
import java.net.URL;
import java.util.List;

import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.Dialog;
import javafx.scene.control.DialogPane;
import javafx.scene.image.Image;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.paint.Color;
import javafx.stage.Stage;
import javafx.stage.StageStyle;
import javafx.stage.Window;
import util.UIStyleManager;

/**
 * 对话框/窗口样式统一工具。
 *
 * <p>负责：图标加载、把当前主场景的样式表套到 Dialog/Alert/新窗口上、
 * 给所有对话框套统一的“无原生白边 + 自定义标题栏（可拖动、可关闭）”外观。
 *
 * <p>所有方法都允许 {@code ownerScene == null}（在界面尚未挂载时调用），
 * 此时会走 UIStyleManager/资源文件回退路径，失败只记录而不影响对话框显示。
 */
public final class StyleSupport {

    private StyleSupport() {
    }

    /** 为对话框应用主题样式与自定义窗口外观。 */
    public static void applyDialogStyles(Dialog<?> dialog, Scene ownerScene) {
        if (dialog == null || dialog.getDialogPane() == null) {
            return;
        }
        applyDialogIcon(dialog, ownerScene);
        util.AppFont.apply(dialog.getDialogPane());
        applyStylesheets(dialog.getDialogPane().getStylesheets(), ownerScene);
        applyNightModeClass(dialog.getDialogPane());
        applyCustomChrome(dialog);
    }

    /** 为 Alert 应用样式（Alert 本质是 Dialog，保留独立入口）。 */
    public static void applyAlertStyles(Alert alert, Scene ownerScene) {
        if (alert == null || alert.getDialogPane() == null) {
            return;
        }
        applyDialogIcon(alert, ownerScene);
        util.AppFont.apply(alert.getDialogPane());
        applyStylesheets(alert.getDialogPane().getStylesheets(), ownerScene);
        applyNightModeClass(alert.getDialogPane());
        applyCustomChrome(alert);
    }

    /** 给 DatePicker/搜索下拉等新弹出的 Window 补主题 class 和样式表。 */
    public static void installPopupThemingListener() {
        javafx.stage.Window.getWindows().addListener(
                (javafx.collections.ListChangeListener<javafx.stage.Window>) change -> {
                    while (change.next()) {
                        for (javafx.stage.Window window : change.getAddedSubList()) {
                            javafx.application.Platform.runLater(() -> themePopup(window));
                        }
                    }
                });
    }

    private static void themePopup(javafx.stage.Window window) {
        if (window == null || window.getScene() == null) return;
        javafx.scene.Parent root = window.getScene().getRoot();
        if (root == null) return;
        applyNightModeClass(root);
        if (root.getStylesheets().isEmpty()) {
            javafx.scene.Scene main = util.UIStyleManager.getInstance().getMainScene();
            if (main != null && !main.getStylesheets().isEmpty()) {
                root.getStylesheets().addAll(main.getStylesheets());
            }
        }
    }

    /** 动作库细分菜单：直接内联主题颜色，Popup 不继承 DialogPane 样式。 */
    public static void applyRegionPopup(javafx.scene.layout.Pane box) {
        util.UIStyleManager.UIStyle style = util.UIStyleManager.getInstance().getCurrentStyle();
        String bg;
        String border;
        String text;
        switch (style) {
            case COOL_TONE -> { bg = "#2b3e55"; border = "#4a617d"; text = "#f4f8ff"; }
            case WARM_TONE -> { bg = "#403126"; border = "#6a5540"; text = "#fff7ee"; }
            case NIGHT_MODE -> { bg = "#1a2027"; border = "#2b343f"; text = "#eef2f7"; }
            default -> { bg = "#fbf8f2"; border = "#dcd4c7"; text = "#2a251f"; }
        }
        box.setStyle("-fx-background-color: " + bg + "; -fx-border-color: " + border
                + "; -fx-background-radius: 9; -fx-border-radius: 9; -fx-padding: 6;");
        for (javafx.scene.Node node : box.getChildren()) {
            if (node instanceof javafx.scene.control.ToggleButton button) {
                button.setStyle("-fx-background-color: transparent; -fx-text-fill: " + text
                        + "; -fx-padding: 5 12; -fx-font-size: 12px;");
            }
        }
    }

    /** 让 JavaFX ContextMenu 的 popup 场景透明，圆角外不再出现白角。 */
    public static void transparentPopup(javafx.scene.control.ContextMenu menu) {
        if (menu == null) {
            return;
        }
        Runnable apply = () -> {
            if (menu.getScene() != null) {
                menu.getScene().setFill(Color.TRANSPARENT);
            }
        };
        apply.run();
        javafx.application.Platform.runLater(apply);
    }

    /** 处理 MenuButton 内部弹出的 ContextMenu（例如 AI 输入框的 + 菜单）。 */
    public static void transparentOpenContextMenus() {
        javafx.application.Platform.runLater(() -> {
            for (Window window : Window.getWindows()) {
                if (window == null || window.getScene() == null || !window.isShowing()) {
                    continue;
                }
                var root = window.getScene().getRoot();
                if (root.getStyleClass().contains("context-menu")
                        || root.lookup(".context-menu") != null) {
                    window.getScene().setFill(Color.TRANSPARENT);
                }
            }
        });
    }

    /** 为新窗口（Stage 的 Scene）套用当前主题样式表。 */
    /**
     * 把对话框贴到窗口右侧、接近整高，作为「抽屉」使用：减少居中弹窗的视觉跳跃。
     * 仍然保留模态语义，数据回写逻辑不变。
     */
    public static void asRightDrawer(javafx.scene.control.Dialog<?> dialog, Scene ownerScene) {
        javafx.stage.Window owner = ownerScene == null ? null : ownerScene.getWindow();
        if (owner == null || !owner.isShowing()) {
            return;
        }
        javafx.geometry.Rectangle2D bounds = javafx.stage.Screen.getScreensForRectangle(
                        owner.getX(), owner.getY(), owner.getWidth(), owner.getHeight())
                .stream().findFirst().orElse(javafx.stage.Screen.getPrimary()).getVisualBounds();
        double width = Math.min(560, Math.max(420, owner.getWidth() * 0.42));
        double height = Math.min(bounds.getHeight() * 0.92, 920);
        dialog.setWidth(width);
        dialog.setHeight(height);
        double rightEdge = owner.getX() + owner.getWidth();
        double x = Math.min(rightEdge - width - 16, bounds.getMaxX() - width - 8);
        dialog.setX(Math.max(bounds.getMinX() + 8, x));
        dialog.setY(Math.max(bounds.getMinY() + 8,
                owner.getY() + (owner.getHeight() - height) / 2));
    }

    public static void applyWindowStyles(Scene target, Scene ownerScene) {
        if (target == null) {
            return;
        }
        List<String> stylesheets = target.getStylesheets();
        if (ownerScene != null && !ownerScene.getStylesheets().isEmpty()) {
            stylesheets.addAll(ownerScene.getStylesheets());
            applyNightModeClass(target.getRoot());
            return;
        }
        UIStyleManager styleManager = UIStyleManager.getInstance();
        Scene mainScene = styleManager.getMainScene();
        if (mainScene != null && !mainScene.getStylesheets().isEmpty()) {
            stylesheets.addAll(mainScene.getStylesheets());
            applyNightModeClass(target.getRoot());
            return;
        }
        stylesheets.clear();
        applyBaseAndStyleCss(stylesheets, styleManager);
        applyNightModeClass(target.getRoot());
    }

    /**
     * 把所有对话框统一改为无边框 + 自定义标题栏：
     * 用 DialogPane 的 header-panel 作为标题栏（显示标题、可拖动、右侧关闭按钮）。
     */
    private static void applyCustomChrome(Dialog<?> dialog) {
        DialogPane pane = dialog.getDialogPane();
        // 没有 header 时用窗口标题充当标题栏文字
        if (pane.getHeaderText() == null || pane.getHeaderText().isBlank()) {
            String title = dialog.getTitle();
            if (title != null && !title.isBlank()) {
                pane.setHeaderText(title);
            }
        }
        try {
            dialog.initStyle(StageStyle.TRANSPARENT);
        } catch (IllegalStateException ignored) {
            // 已经显示过的窗口无法再改边框样式，忽略
        }
        dialog.setOnShowing(event -> {
            DialogButtons.localize(pane);
            DialogButtons.fitToText(pane);
        });
        dialog.setOnShown(event -> {
            ui.motion.Motion.dialogIn(pane);
            if (pane.getScene() != null) {
                pane.getScene().setFill(Color.TRANSPARENT);
            }
            applyAppIconToWindow(pane);
            installHeaderActions(pane, dialog);
            installHeaderDrag(pane);
            DialogButtons.localize(pane);
            javafx.application.Platform.runLater(app.WinWindowStyle::enableTaskbarMinimize);
        });
    }

    /** 标题栏右侧放一个关闭按钮（触发对话框关闭 = 取消）。 */
    private static void installHeaderActions(DialogPane pane, Dialog<?> dialog) {
        if (pane.getStyleClass().contains("welcome-dialog")) {
            return;
        }
        // 已有右下角标准按钮时只保留底部按钮，避免同一个关闭按钮出现两次
        if (!pane.getButtonTypes().isEmpty()) {
            return;
        }
        Node header = pane.lookup(".header-panel");
        if (header == null || pane.lookup(".dialog-window-close") != null) {
            return;
        }
        Button closeButton = new Button("✕");
        closeButton.getStyleClass().add("dialog-window-close");
        closeButton.setFocusTraversable(false);
        closeButton.setOnAction(event -> dialog.close());
        if (header instanceof HBox headerBox) {
            Region spacer = new Region();
            HBox.setHgrow(spacer, Priority.ALWAYS);
            headerBox.getChildren().addAll(spacer, closeButton);
        } else if (header instanceof javafx.scene.layout.GridPane grid) {
            int column = Math.max(grid.getColumnCount(), 2);
            grid.add(closeButton, column, 0);
            javafx.scene.layout.GridPane.setHalignment(closeButton, javafx.geometry.HPos.RIGHT);
            javafx.scene.layout.GridPane.setValignment(closeButton, javafx.geometry.VPos.CENTER);
        }
    }

    /** 标题栏可拖动移动窗口。 */
    private static void installHeaderDrag(DialogPane pane) {
        if (pane == null || pane.getScene() == null) {
            return;
        }
        Node header = pane.lookup(".header-panel");
        if (header == null) {
            return;
        }
        final double[] offset = new double[2];
        header.addEventFilter(MouseEvent.MOUSE_PRESSED, event -> {
            if (pane.getScene() == null || pane.getScene().getWindow() == null) {
                return;
            }
            offset[0] = event.getScreenX() - pane.getScene().getWindow().getX();
            offset[1] = event.getScreenY() - pane.getScene().getWindow().getY();
        });
        header.addEventFilter(MouseEvent.MOUSE_DRAGGED, event -> {
            if (pane.getScene() == null || pane.getScene().getWindow() == null) {
                return;
            }
            pane.getScene().getWindow().setX(event.getScreenX() - offset[0]);
            pane.getScene().getWindow().setY(event.getScreenY() - offset[1]);
        });
    }

    private static void applyAppIconToWindow(DialogPane pane) {
        Image icon = loadAppIcon();
        if (icon == null || pane.getScene() == null) {
            return;
        }
        if (pane.getScene().getWindow() instanceof Stage stage) {
            stage.getIcons().add(icon);
        }
    }

    private static void applyStylesheets(List<String> stylesheets, Scene ownerScene) {
        if (ownerScene != null && !ownerScene.getStylesheets().isEmpty()) {
            stylesheets.addAll(ownerScene.getStylesheets());
            return;
        }
        UIStyleManager styleManager = UIStyleManager.getInstance();
        Scene mainScene = styleManager.getMainScene();
        if (mainScene != null && !mainScene.getStylesheets().isEmpty()) {
            stylesheets.addAll(mainScene.getStylesheets());
            return;
        }
        applyBaseAndStyleCss(stylesheets, styleManager);
    }

    private static void applyBaseAndStyleCss(List<String> stylesheets, UIStyleManager styleManager) {
        try {
            URL baseCssUrl = resolveCss("/ui/styles.css", "ui/styles.css", "src/ui/styles.css");
            if (baseCssUrl != null) {
                stylesheets.add(baseCssUrl.toExternalForm());
            }
            String styleCssUrl = styleManager.getCurrentStyleCssUrl();
            if (styleCssUrl != null) {
                stylesheets.add(styleCssUrl);
            }
            // 3.0 设计系统（M1-01/02）：主场景建立前创建的对话框也带上 token/组件样式，
            // 顺序与 UIStyleManager 一致（token 在前、组件在后）。
            URL redesignUrl = resolveCss("/ui/styles_redesign.css", "ui/styles_redesign.css", "src/ui/styles_redesign.css");
            if (redesignUrl != null) {
                stylesheets.add(redesignUrl.toExternalForm());
            }
            appendOptionalStylesheet(stylesheets, "styles_tokens.css");
            appendOptionalStylesheet(stylesheets, "styles_components.css");
            appendOptionalStylesheet(stylesheets, "styles_v2.css");
        } catch (Exception e) {
            AppLog.warn("加载样式失败: " + e.getMessage());
        }
    }

    /** 追加一个可选的设计系统样式表；缺失时只记录而不影响对话框显示。 */
    private static void appendOptionalStylesheet(List<String> stylesheets, String fileName) {
        try {
            URL url = resolveCss("/ui/" + fileName, "ui/" + fileName, "src/ui/" + fileName);
            if (url != null) {
                stylesheets.add(url.toExternalForm());
            }
        } catch (Exception e) {
            AppLog.warn("加载样式失败 " + fileName + ": " + e.getMessage());
        }
    }

    private static URL resolveCss(String classpathAbsolute, String classpathRelative, String fileSystemPath)
            throws Exception {
        URL url = StyleSupport.class.getResource(classpathAbsolute);
        if (url == null) {
            url = StyleSupport.class.getResource(classpathRelative);
        }
        if (url == null) {
            File file = new File(fileSystemPath);
            if (file.exists()) {
                url = file.toURI().toURL();
            }
        }
        return url;
    }

    /** 为 Dialog/Alert 设置 owner（图标在 onShown 里补，避免覆盖其它 onShown 逻辑）。 */
    private static void applyDialogIcon(Dialog<?> dialog, Scene ownerScene) {
        // 二级窗口不绑定 owner，图标在 onShown 中补，避免任务栏最小化联动主窗口。
    }

    /** 加载应用图标；失败返回 null。 */
    public static Image loadAppIcon() {
        try (InputStream iconStream = resolveIconStream()) {
            return iconStream == null ? null : new Image(iconStream);
        } catch (Exception e) {
            return null;
        }
    }

    private static InputStream resolveIconStream() throws Exception {
        InputStream iconStream = StyleSupport.class.getResourceAsStream("/resources/icons/app.png");
        if (iconStream == null) {
            iconStream = StyleSupport.class.getResourceAsStream("resources/icons/app.png");
        }
        if (iconStream == null) {
            File iconFile = new File("src/resources/icons/app.png");
            if (iconFile.exists()) {
                iconStream = new java.io.FileInputStream(iconFile);
            }
        }
        return iconStream;
    }

    /** 夜间模式下给对话框/窗口根节点加作用域 class，保证样式表选择器生效。 */
    private static void applyNightModeClass(javafx.scene.Parent root) {
        if (root == null) {
            return;
        }
        UIStyleManager.UIStyle style = UIStyleManager.getInstance().getCurrentStyle();
        root.getStyleClass().remove("night-mode");
        root.getStyleClass().removeAll("theme-cool", "theme-warm", "theme-day", "theme-night");
        root.getStyleClass().add(style.getThemeClass());
    }
}
