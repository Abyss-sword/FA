package ui.components;

import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import ui.design.ThemeTokens;

/**
 * 行内错误条：错误文案 + 可选重试按钮，用于页面内联错误而不是阻塞式弹窗。
 *
 * <p>纯 JavaFX 组合控件，文案与按钮文字全部由调用方传入。
 * 样式类 {@code fa-inline-error-*}：浅危险色背景 + 危险色边框/左侧色条，
 * 主文字使用 {@code -fa-text} 保证四套主题下都有足够对比度。
 */
public class InlineError extends HBox {

    private final Region bar = new Region();
    private final Label messageLabel = new Label();
    private final Button retryButton = new Button();
    private Runnable onRetry;

    /** 只有错误文案的行内错误。 */
    public InlineError(String message) {
        this(message, null, null);
    }

    /**
     * 错误文案 + 重试按钮。
     *
     * @param message    错误文案（调用方负责本地化）
     * @param retryLabel 重试按钮文字；为空白时不出按钮
     * @param onRetry    点击重试时执行的回调，可为 {@code null}
     */
    public InlineError(String message, String retryLabel, Runnable onRetry) {
        getStyleClass().add("fa-inline-error");
        setAlignment(Pos.CENTER_LEFT);
        setSpacing(ThemeTokens.Spacing.SM);

        bar.getStyleClass().add("fa-inline-error-bar");

        messageLabel.getStyleClass().add("fa-inline-error-message");
        messageLabel.setWrapText(true);
        HBox.setHgrow(messageLabel, Priority.ALWAYS);

        retryButton.getStyleClass().add("fa-inline-error-retry");
        retryButton.setMinWidth(Region.USE_PREF_SIZE);
        retryButton.setOnAction(event -> {
            Runnable callback = this.onRetry;
            if (callback != null) {
                callback.run();
            }
        });

        getChildren().addAll(bar, messageLabel, retryButton);
        setMessage(message);
        setRetryAction(retryLabel, onRetry);
    }

    /** 设置错误文案（调用方文案）。 */
    public void setMessage(String message) {
        messageLabel.setText(message == null ? "" : message);
    }

    /**
     * 设置重试按钮；{@code retryLabel} 为空白时隐藏按钮并释放布局空间。
     */
    public void setRetryAction(String retryLabel, Runnable onRetry) {
        this.onRetry = onRetry;
        boolean visible = retryLabel != null && !retryLabel.isBlank();
        if (visible) {
            retryButton.setText(retryLabel);
        }
        retryButton.setVisible(visible);
        retryButton.setManaged(visible);
    }

    /** 移除重试按钮。 */
    public void clearRetryAction() {
        setRetryAction(null, null);
    }

    /** 错误文案标签。 */
    public Label getMessageLabel() {
        return messageLabel;
    }

    /** 重试按钮（即使隐藏也返回实例，便于测试/无障碍配置）。 */
    public Button getRetryButton() {
        return retryButton;
    }

    /** 错误文案文本。 */
    public String getMessageText() {
        return messageLabel.getText();
    }
}