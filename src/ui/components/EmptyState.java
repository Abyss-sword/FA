package ui.components;

import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import ui.design.ThemeTokens;

/**
 * 空状态：标题 + 说明 + 可选操作按钮。
 *
 * <p>纯 JavaFX 组合控件，文案由调用方传入；样式类 {@code fa-empty-state-*}，
 * 跟随主题。用于「暂无数据」「还没有计划」等占位，按钮文字也由调用方提供。
 */
public class EmptyState extends VBox {

    private final Label titleLabel = new Label();
    private final Label descriptionLabel = new Label();
    private final HBox actionsBox = new HBox(ThemeTokens.Spacing.SM);
    private Button actionButton;

    /** 只有标题 + 说明的空状态。 */
    public EmptyState(String title, String description) {
        getStyleClass().add("fa-empty-state");
        setAlignment(Pos.CENTER);
        setSpacing(ThemeTokens.Spacing.SM);

        titleLabel.getStyleClass().add("fa-empty-state-title");
        titleLabel.setWrapText(true);
        titleLabel.setMaxWidth(560);
        descriptionLabel.getStyleClass().add("fa-empty-state-description");
        descriptionLabel.setWrapText(true);
        descriptionLabel.setMaxWidth(560);

        actionsBox.getStyleClass().add("fa-empty-state-actions");
        actionsBox.setAlignment(Pos.CENTER);

        getChildren().addAll(titleLabel, descriptionLabel, actionsBox);
        setTitle(title);
        setDescription(description);
        updateActionsVisibility();
    }

    /** 带操作按钮的空状态。 */
    public EmptyState(String title, String description, Button action) {
        this(title, description);
        setActionButton(action);
    }

    /** 设置标题（调用方文案）。 */
    public void setTitle(String title) {
        titleLabel.setText(title == null ? "" : title);
    }

    /** 设置说明；{@code null}/空白时隐藏并释放布局空间。 */
    public void setDescription(String description) {
        boolean visible = description != null && !description.isBlank();
        descriptionLabel.setText(visible ? description : "");
        descriptionLabel.setVisible(visible);
        descriptionLabel.setManaged(visible);
    }

    /** 设置/替换操作按钮；传 {@code null} 表示移除。 */
    public void setActionButton(Button action) {
        actionButton = action;
        actionsBox.getChildren().clear();
        if (action != null) {
            // 避免按钮被压窄后显示省略号（AGENT.md §0）
            action.setMinWidth(90);
            actionsBox.getChildren().add(action);
        }
        updateActionsVisibility();
    }

    /** 追加一个操作节点（不限于按钮）。 */
    public void addAction(Node action) {
        if (action == null) {
            return;
        }
        actionsBox.getChildren().add(action);
        updateActionsVisibility();
    }

    private void updateActionsVisibility() {
        boolean visible = !actionsBox.getChildren().isEmpty();
        actionsBox.setVisible(visible);
        actionsBox.setManaged(visible);
    }

    /** 标题标签。 */
    public Label getTitleLabel() {
        return titleLabel;
    }

    /** 说明标签。 */
    public Label getDescriptionLabel() {
        return descriptionLabel;
    }

    /** 当前操作按钮（未设置时为 {@code null}）。 */
    public Button getActionButton() {
        return actionButton;
    }

    /** 操作区容器。 */
    public HBox getActionsBox() {
        return actionsBox;
    }

    /** 标题文本。 */
    public String getTitleText() {
        return titleLabel.getText();
    }

    /** 说明文本（未设置时为空串）。 */
    public String getDescriptionText() {
        return descriptionLabel.getText();
    }
}