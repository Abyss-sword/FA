package ui.components;

import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import ui.design.ThemeTokens;

/**
 * 区块小标题：左侧标题 + 右侧可选操作（按钮/链接等）。
 *
 * <p>纯 JavaFX 组合控件，文案由调用方传入；样式类 {@code fa-section-header-*}，
 * 跟随主题。页面里用于「本周完成度」「最近训练」这类区块的标题行。
 */
public class SectionHeader extends HBox {

    private final Label titleLabel = new Label();
    private final HBox actionsBox = new HBox(ThemeTokens.Spacing.SM);
    private final Region spacer = new Region();

    /** 只有标题的区块头。 */
    public SectionHeader(String title) {
        this(title, new Node[0]);
    }

    /** 标题 + 右侧操作节点。 */
    public SectionHeader(String title, Node... actions) {
        getStyleClass().add("fa-section-header");
        setAlignment(Pos.CENTER_LEFT);
        setSpacing(ThemeTokens.Spacing.SM);

        titleLabel.getStyleClass().add("fa-section-header-title");

        actionsBox.getStyleClass().add("fa-section-header-actions");
        HBox.setHgrow(spacer, Priority.ALWAYS);

        getChildren().addAll(titleLabel, spacer, actionsBox);
        setTitle(title);
        setActions(actions);
    }

    /** 设置小标题（调用方文案）。 */
    public void setTitle(String title) {
        titleLabel.setText(title == null ? "" : title);
    }

    /** 用一组操作节点替换右侧操作区。 */
    public void setActions(Node... actions) {
        actionsBox.getChildren().clear();
        if (actions != null) {
            for (Node action : actions) {
                if (action != null) {
                    actionsBox.getChildren().add(action);
                }
            }
        }
        updateActionsVisibility();
    }

    /** 追加一个右侧操作节点。 */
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

    /** 右侧操作区容器。 */
    public HBox getActionsBox() {
        return actionsBox;
    }

    /** 标题文本。 */
    public String getTitleText() {
        return titleLabel.getText();
    }
}