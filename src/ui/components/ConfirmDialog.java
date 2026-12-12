package ui.components;

import java.util.Optional;

import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import ui.StyleSupport;

/**
 * 确认对话框：封装 {@link Dialog}&lt;{@link Boolean}&gt;，统一无边框标题栏与主题样式。
 *
 * <p>复用 {@link StyleSupport#applyDialogStyles(Dialog, Scene)}（图标、主题样式表、
 * 自定义标题栏）与 {@code DialogButtons.localize} 的本地化机制：
 * <ul>
 *   <li>传入自定义按钮文案时使用 {@link ButtonBar.ButtonData#OTHER}，保证调用方文案不被
 *       标准按钮本地化覆盖；</li>
 *   <li>按钮文案传 {@code null}/空白时回退为 {@link ButtonType#OK}/{@link ButtonType#CANCEL}，
 *       由 {@code DialogButtons.localize} 按当前语言显示「确定/取消」等。</li>
 * </ul>
 *
 * <p>全部文案（标题、正文、按钮）由调用方传入，组件自身不含 i18n 文案。
 * 危险操作（删除/清空）用 {@link #showDanger} 或 {@code create(..., true)} 渲染危险色按钮。
 *
 * <p><b>注意</b>：{@link #show} 内部调用 {@link Dialog#showAndWait()}，
 * 必须从 JavaFX 应用线程的事件回调中调用；不要在动画或布局回调里直接弹（AGENT.md §8.3），
 * 需要时用 {@code Platform.runLater} 延迟。
 */
public final class ConfirmDialog {

    private ConfirmDialog() {
    }

    /**
     * 显示确认对话框并等待结果。
     *
     * @return 用户点确认返回 {@code true}；取消/关闭/按 ESC 返回 {@code false}
     */
    public static boolean show(Scene ownerScene, String title, String message,
            String confirmLabel, String cancelLabel) {
        return ask(ownerScene, title, message, confirmLabel, cancelLabel, false);
    }

    /**
     * 显示危险操作确认对话框（确认按钮使用危险色）并等待结果。
     *
     * @return 用户点确认返回 {@code true}；取消/关闭/按 ESC 返回 {@code false}
     */
    public static boolean showDanger(Scene ownerScene, String title, String message,
            String confirmLabel, String cancelLabel) {
        return ask(ownerScene, title, message, confirmLabel, cancelLabel, true);
    }

    /** 创建普通确认对话框（不显示，便于测试或自定义显示方式）。 */
    public static Dialog<Boolean> create(Scene ownerScene, String title, String message,
            String confirmLabel, String cancelLabel) {
        return create(ownerScene, title, message, confirmLabel, cancelLabel, false);
    }

    /**
     * 创建确认对话框（不显示）。
     *
     * @param danger {@code true} 时确认按钮使用危险色（删除/清空等破坏性操作）
     */
    public static Dialog<Boolean> create(Scene ownerScene, String title, String message,
            String confirmLabel, String cancelLabel, boolean danger) {
        Dialog<Boolean> dialog = new Dialog<>();
        dialog.setTitle(title == null ? "" : title);
        dialog.setResizable(false);

        DialogPane pane = dialog.getDialogPane();
        pane.getStyleClass().add("fa-confirm-dialog");
        if (danger) {
            pane.getStyleClass().add("fa-confirm-danger");
        }
        pane.setMinWidth(360);

        Label messageLabel = new Label(message == null ? "" : message);
        messageLabel.getStyleClass().add("fa-confirm-message");
        messageLabel.setWrapText(true);
        messageLabel.setMaxWidth(460);
        pane.setContent(messageLabel);

        ButtonType confirmType = resolveButtonType(confirmLabel, true);
        ButtonType cancelType = resolveButtonType(cancelLabel, false);
        pane.getButtonTypes().setAll(cancelType, confirmType);
        decorateButton(pane, confirmType, danger ? "fa-button-danger" : "fa-button-primary", true);
        decorateButton(pane, cancelType, null, false);

        dialog.setResultConverter(buttonType -> buttonType == confirmType);

        // 统一主题、无边框标题栏、按钮本地化（DialogButtons.localize 在 onShowing 时执行）
        StyleSupport.applyDialogStyles(dialog, ownerScene);
        return dialog;
    }

    private static boolean ask(Scene ownerScene, String title, String message,
            String confirmLabel, String cancelLabel, boolean danger) {
        Optional<Boolean> result = create(ownerScene, title, message,
                confirmLabel, cancelLabel, danger).showAndWait();
        return result.isPresent() && Boolean.TRUE.equals(result.get());
    }

    /**
     * 自定义文案用 OTHER（避免被 DialogButtons 本地化覆盖）；
     * 文案为空时回退到标准按钮，交给 DialogButtons.localize 处理多语言。
     */
    private static ButtonType resolveButtonType(String label, boolean confirm) {
        if (label == null || label.isBlank()) {
            return confirm ? ButtonType.OK : ButtonType.CANCEL;
        }
        return new ButtonType(label, ButtonBar.ButtonData.OTHER);
    }

    private static void decorateButton(DialogPane pane, ButtonType type, String styleClass, boolean primary) {
        if (!(pane.lookupButton(type) instanceof Button button)) {
            return;
        }
        if (styleClass != null) {
            button.getStyleClass().add(styleClass);
        }
        // 标准按钮最小宽度 90，避免「确定/取消」被压成省略号（AGENT.md §0）
        button.setMinWidth(90);
        if (primary) {
            button.setDefaultButton(true);
        } else {
            button.setCancelButton(true);
        }
    }
}