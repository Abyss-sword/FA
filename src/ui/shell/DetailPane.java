package ui.shell;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import util.LanguageManager;

/**
 * 主从布局的详情容器。
 *
 * <p>训练页与历史记录页用它承载“选中项详情”，让高频操作留在页内而不是每次弹模态对话框。
 * 结构：标题 / 副标题 / 操作区 / 可滚动正文；没有选中项时显示空状态提示。
 */
public final class DetailPane extends VBox {

    private final LanguageManager language = LanguageManager.getInstance();
    private final Label titleLabel = new Label();
    private final Label subtitleLabel = new Label();
    private final HBox actions = new HBox(8);
    private final StackPane body = new StackPane();
    private final VBox emptyState = new VBox(8);
    private final Label emptyTitle = new Label();
    private final Label emptyHint = new Label();
    private final ScrollPane scroll;
    private Runnable onClose;
    private Button closeButton;

    public DetailPane() {
        getStyleClass().add("detail-pane");
        titleLabel.getStyleClass().add("detail-title");
        subtitleLabel.getStyleClass().add("detail-subtitle");
        subtitleLabel.setWrapText(true);
        VBox titles = new VBox(2, titleLabel, subtitleLabel);
        HBox.setHgrow(titles, Priority.ALWAYS);

        closeButton = new Button("×");
        closeButton.getStyleClass().addAll("detail-close");
        closeButton.setFocusTraversable(false);
        closeButton.setMinWidth(Region.USE_PREF_SIZE);
        closeButton.setOnAction(event -> ui.motion.Motion.detailOut(this, () -> {
            setVisible(false);
            setManaged(false);
            if (onClose != null) {
                onClose.run();
            }
        }));

        actions.setAlignment(Pos.CENTER_LEFT);
        HBox titleRow = new HBox(10, titles, closeButton);
        titleRow.setAlignment(Pos.CENTER_LEFT);
        VBox header = new VBox(8, titleRow, actions);
        header.setPadding(new Insets(14, 14, 12, 16));
        header.getStyleClass().add("detail-head");
        actions.managedProperty().bind(actions.visibleProperty());

        emptyTitle.getStyleClass().add("detail-empty-title");
        emptyHint.getStyleClass().add("detail-empty-hint");
        emptyHint.setWrapText(true);
        emptyHint.setMaxWidth(320);
        emptyState.getChildren().add(emptyHint);
        emptyState.setAlignment(Pos.CENTER_LEFT);
        emptyState.setPadding(new Insets(16));
        emptyState.getStyleClass().add("detail-empty");

        body.getStyleClass().add("detail-body");
        body.setAlignment(Pos.TOP_LEFT);
        VBox.setVgrow(body, Priority.ALWAYS);
        scroll = new ScrollPane(body);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.getStyleClass().add("detail-scroll");
        VBox.setVgrow(scroll, Priority.ALWAYS);

        getChildren().addAll(header, scroll);
        actions.setVisible(false);
        setMinWidth(280);
        setMaxWidth(Double.MAX_VALUE);
        updateTexts();
        showEmpty("detail.empty.title", "detail.empty.hint");
    }

    /** 显示详情内容与操作。 */
    public void show(String title, String subtitle, Node content, Node... actionNodes) {
        titleLabel.setText(title == null ? "" : title);
        subtitleLabel.setText(subtitle == null ? "" : subtitle);
        subtitleLabel.setVisible(subtitle != null && !subtitle.isBlank());
        subtitleLabel.setManaged(subtitle != null && !subtitle.isBlank());
        actions.getChildren().setAll(actionNodes);
        body.getChildren().setAll(content);
        setVisible(true);
        setManaged(true);
        if (closeButton != null) {
            closeButton.setVisible(true);
        }
        javafx.application.Platform.runLater(() -> ui.motion.Motion.detailIn(this));
    }

    /** 显示空状态（没有选中项）。 */
    public void showEmpty(String titleKey, String hintKey) {
        titleLabel.setText(language.getString(titleKey));
        subtitleLabel.setVisible(false);
        subtitleLabel.setManaged(false);
        actions.getChildren().clear();
        body.getChildren().setAll(emptyState);
        emptyTitle.setText(language.getString(titleKey));
        emptyHint.setText(language.getString(hintKey));
        setVisible(true);
        setManaged(true);
        if (closeButton != null) {
            closeButton.setVisible(false);
        }
        javafx.application.Platform.runLater(() -> ui.motion.Motion.detailIn(this));
    }

    /** 关闭回调（×按钮）。 */
    public void setOnClose(Runnable onClose) {
        this.onClose = onClose;
    }

    /** 语言切换：标题/副标题由调用方在下次选中时重设；空状态立即刷新。 */
    public void updateTexts() {
        if (!emptyTitle.getText().isBlank()) {
            emptyTitle.setText(language.getString("detail.empty.title"));
            emptyHint.setText(language.getString("detail.empty.hint"));
        }
    }
}
