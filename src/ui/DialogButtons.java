package ui;

import javafx.scene.Node;
import javafx.scene.control.ButtonBase;
import javafx.scene.control.ButtonBar.ButtonData;
import javafx.scene.control.ButtonType;
import javafx.scene.control.DialogPane;
import javafx.scene.layout.Region;
import javafx.stage.Window;
import util.LanguageManager;

/**
 * 标准对话框按钮的本地化工具。
 *
 * <p>JavaFX 的 {@link ButtonType#OK}/{@link ButtonType#CANCEL}/{@link ButtonType#CLOSE}
 * 常量文案在类初始化时就固定了，运行中切换语言不会更新；这里按当前语言重新设置按钮显示文字。
 */
public final class DialogButtons {

    private DialogButtons() {
    }

    /** 本地化的“关闭”按钮。 */
    public static ButtonType close() {
        return new ButtonType(LanguageManager.getInstance().getString("button.close"),
                ButtonData.CANCEL_CLOSE);
    }

    /** 把对话框里的标准按钮（确定/取消/关闭/完成）文字更新为当前语言。 */
    public static void localize(DialogPane pane) {
        if (pane == null) {
            return;
        }
        LanguageManager languageManager = LanguageManager.getInstance();
        for (ButtonType type : pane.getButtonTypes()) {
            String key = keyFor(type);
            if (key == null) {
                continue;
            }
            Node node = pane.lookupButton(type);
            if (node instanceof ButtonBase button) {
                button.setText(languageManager.getString(key));
                // 避免按钮被压窄后显示成省略号，常见于 2 字中文「确定」「取消」
                button.setMinWidth(90);
            }
        }
    }

    /**
     * 让底部按钮各自按文字定宽。
     *
     * <p>ButtonBar 默认把所有按钮设成同一固定宽度，这个宽度在主题样式生效前就算好了；样式生效后
     * 字号和内边距变大，「保存草稿退出」这类较长的自定义文案就会被截成省略号。
     */
    public static void fitToText(DialogPane pane) {
        if (pane == null) {
            return;
        }
        for (ButtonType type : pane.getButtonTypes()) {
            Node node = pane.lookupButton(type);
            if (node != null) {
                javafx.scene.control.ButtonBar.setButtonUniformSize(node, false);
            }
        }
    }

    /** 语言切换后更新所有已打开对话框/弹窗的标准按钮文字。 */
    public static void localizeAllOpenDialogs() {
        for (Window window : Window.getWindows()) {
            if (window == null || window.getScene() == null) {
                continue;
            }
            Node root = window.getScene().getRoot();
            if (root instanceof DialogPane pane) {
                localize(pane);
            }
        }
    }

    private static String keyFor(ButtonType type) {
        ButtonData data = type.getButtonData();
        if (data == ButtonData.OK_DONE) {
            return "button.ok";
        }
        if (data == ButtonData.CANCEL_CLOSE) {
            return type == ButtonType.CANCEL ? "button.cancel" : "button.close";
        }
        if (data == ButtonData.FINISH) {
            return "button.close";
        }
        return null;
    }

    /** 供 StyleSupport 判断控件是否是对话框根。 */
    static boolean isDialogRoot(Region region) {
        return region instanceof DialogPane;
    }
}
