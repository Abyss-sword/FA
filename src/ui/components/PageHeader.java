package ui.components;

import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import ui.design.ThemeTokens;

/**
 * 页面头部：主标题 + 可选副标题 + 右侧操作区。
 *
 * <p>纯 JavaFX 组合控件，文案全部由调用方传入（组件内部没有 i18n 文案）。
 * 颜色/字号由 {@code styles_components.css} 的 {@code fa-page-header-*} 样式类决定，
 * 跟随四套主题；布局间距使用 {@link ThemeTokens.Spacing} 刻度。
 *
 * <p>典型用法：
 * <pre>{@code
 * PageHeader header = new PageHeader("今日", "2026-11-29 周六");
 * header.addAction(primaryButton);
 * }</pre>
 */
public class PageHeader extends HBox {

    private final Label eyebrowLabel = new Label();
    private final Label titleLabel = new Label();
    private final Label subtitleLabel = new Label();
    private final VBox textBox;
    private final HBox actionsBox = new HBox(ThemeTokens.Spacing.SM);

    /** 只有标题的页头。 */
    public PageHeader(String title) {
        this(title, null);
    }

    /** 标题 + 副标题的页头；{@code subtitle} 为空时副标题不占位。 */
    public PageHeader(String title, String subtitle) {
        getStyleClass().add("fa-page-header");
        setAlignment(Pos.CENTER_LEFT);
        setSpacing(ThemeTokens.Spacing.LG);

        eyebrowLabel.getStyleClass().add("fa-page-header-eyebrow");
        eyebrowLabel.setVisible(false);
        eyebrowLabel.setManaged(false);

        titleLabel.getStyleClass().add("fa-page-header-title");
        titleLabel.setWrapText(true);

        subtitleLabel.getStyleClass().add("fa-page-header-subtitle");
        subtitleLabel.setWrapText(true);

        textBox = new VBox(ThemeTokens.Spacing.XS, eyebrowLabel, titleLabel, subtitleLabel);
        textBox.getStyleClass().add("fa-page-header-text");
        HBox.setHgrow(textBox, Priority.ALWAYS);

        actionsBox.getStyleClass().add("fa-page-header-actions");

        getChildren().addAll(textBox, actionsBox);
        setTitle(title);
        setSubtitle(subtitle);
    }

    /** 设置页头上方的小字（日期/分组），空串时隐藏。 */
    public void setEyebrow(String eyebrow) {
        boolean visible = eyebrow != null && !eyebrow.isBlank();
        eyebrowLabel.setText(visible ? eyebrow : "");
        eyebrowLabel.setVisible(visible);
        eyebrowLabel.setManaged(visible);
    }

    /** 设置主标题（由调用方提供文案）。 */
    public void setTitle(String title) {
        titleLabel.setText(title == null ? "" : title);
    }

    /** 设置副标题；{@code null}/空白时隐藏并释放布局空间。 */
    public void setSubtitle(String subtitle) {
        boolean visible = subtitle != null && !subtitle.isBlank();
        subtitleLabel.setText(visible ? subtitle : "");
        subtitleLabel.setVisible(visible);
        subtitleLabel.setManaged(visible);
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

    /** 标题标签（测试/无障碍可读）。 */
    public Label getTitleLabel() {
        return titleLabel;
    }

    /** 副标题标签。 */
    public Label getSubtitleLabel() {
        return subtitleLabel;
    }

    /** 右侧操作区容器。 */
    public HBox getActionsBox() {
        return actionsBox;
    }

    /** 标题文本。 */
    public String getTitleText() {
        return titleLabel.getText();
    }

    /** 副标题文本（未设置时为空串）。 */
    public String getSubtitleText() {
        return subtitleLabel.getText();
    }
}