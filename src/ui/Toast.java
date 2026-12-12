package ui;

import javafx.animation.PauseTransition;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.stage.Popup;
import javafx.stage.Window;
import javafx.util.Duration;

/**
 * 轻量提示条：窗口底部居中显示，自动消失，用于成功/信息/出错反馈。
 *
 * <p>约定：
 * <ul>
 *   <li>成功和信息不打断操作，用提示条；</li>
 *   <li>可撤销的操作用 {@link #showWithAction} 带一个「撤销」按钮，停留更久；</li>
 *   <li>输入错误在出错的输入框旁显示，不用提示条（一闪而过看不到）；</li>
 *   <li>只有撤销不了的操作才用模态确认框。</li>
 * </ul>
 *
 * <p>提示条不抢焦点、不拦截点击：同一时间只显示一条，新的会替换旧的。</p>
 */
public final class Toast {

    /** 提示类型：决定左侧色条颜色。 */
    public enum Kind {
        /** 中性信息。 */
        INFO,
        /** 操作成功。 */
        SUCCESS,
        /** 操作失败。 */
        ERROR
    }

    private static final Duration VISIBLE = Duration.seconds(2.4);
    private static final Duration VISIBLE_ERROR = Duration.seconds(4);
    private static final Duration VISIBLE_WITH_ACTION = Duration.seconds(6);

    private static Popup current;

    private Toast() {
    }

    /** 中性提示；拿不到窗口时静默忽略。 */
    public static void show(Scene scene, String message) {
        present(scene, Kind.INFO, message, null, null);
    }

    /** 成功提示。 */
    public static void success(Scene scene, String message) {
        present(scene, Kind.SUCCESS, message, null, null);
    }

    /** 出错提示：停留更久，左侧为危险色条。 */
    public static void error(Scene scene, String message) {
        present(scene, Kind.ERROR, message, null, null);
    }

    /**
     * 带一个操作按钮的提示（典型用法：删除后「撤销」）。
     *
     * @param actionText 按钮文案
     * @param action     点击后执行一次，随后提示条关闭
     */
    public static void showWithAction(Scene scene, String message, String actionText, Runnable action) {
        present(scene, Kind.SUCCESS, message, actionText, action);
    }

    /** 立即关闭当前提示条（没有时无操作）。 */
    public static void dismiss() {
        if (current != null) {
            current.hide();
            current = null;
        }
    }

    private static void present(Scene scene, Kind kind, String message, String actionText, Runnable action) {
        if (scene == null || message == null || message.isBlank()) {
            return;
        }
        Window window = scene.getWindow();
        if (window == null || !window.isShowing()) {
            return;
        }
        dismiss();

        Popup popup = new Popup();
        popup.getContent().add(buildContent(kind, message, actionText, action, popup));
        // 不自动隐藏：自动隐藏会吃掉用户下一次点击，也会在点击别处时提前消失
        popup.setAutoHide(false);
        popup.setAutoFix(true);

        popup.show(window, window.getX() + 40, window.getY() + window.getHeight() - 120);
        Scene popupScene = popup.getScene();
        if (popupScene != null) {
            popupScene.getStylesheets().addAll(scene.getStylesheets());
            popupScene.getRoot().getStyleClass().addAll(scene.getRoot().getStyleClass());
        }
        popup.setX(window.getX() + (window.getWidth() - popup.getWidth()) / 2);
        popup.setY(window.getY() + window.getHeight() - popup.getHeight() - 64);
        current = popup;
        if (!popup.getContent().isEmpty()) {
            ui.motion.Motion.toast(popup.getContent().get(0), true);
        }

        boolean hasAction = actionText != null && action != null;
        PauseTransition close = new PauseTransition(
                hasAction ? VISIBLE_WITH_ACTION : kind == Kind.ERROR ? VISIBLE_ERROR : VISIBLE);
        close.setOnFinished(event -> {
            if (!popup.getContent().isEmpty()) {
                ui.motion.Motion.toast(popup.getContent().get(0), false);
            }
            PauseTransition fadeOut = new PauseTransition(ui.motion.Motion.reduced()
                    ? Duration.ZERO : ui.motion.MotionTokens.TOAST);
            fadeOut.setOnFinished(done -> popup.hide());
            fadeOut.play();
            if (current == popup) {
                current = null;
            }
        });
        close.play();
    }

    /** 提示条内容：色条 + 文案 + 可选操作按钮。包内可见，便于测试。 */
    static HBox buildContent(Kind kind, String message, String actionText, Runnable action, Popup owner) {
        Label label = new Label(message);
        label.getStyleClass().add("app-toast-message");
        label.setWrapText(true);
        label.setMaxWidth(520);

        HBox box = new HBox(12);
        box.setAlignment(Pos.CENTER_LEFT);
        box.getStyleClass().add("app-toast");
        if (kind != Kind.INFO) {
            Region bar = new Region();
            bar.getStyleClass().addAll("app-toast-bar",
                    kind == Kind.ERROR ? "app-toast-bar-error" : "app-toast-bar-success");
            box.getChildren().add(bar);
        }
        box.getChildren().add(label);
        if (actionText != null && action != null) {
            Button button = new Button(actionText);
            button.getStyleClass().add("app-toast-action");
            button.setMinWidth(Region.USE_PREF_SIZE);
            button.setFocusTraversable(false);
            button.setOnAction(event -> {
                if (owner != null) {
                    owner.hide();
                }
                if (current == owner) {
                    current = null;
                }
                action.run();
            });
            box.getChildren().add(button);
        }
        return box;
    }
}
