package ui;

import javafx.geometry.Orientation;
import javafx.scene.control.ScrollBar;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

/**
 * 动作库部位标签条：横向滚动条固定在标签上方，使用 ScrollPane 的 hvalue 驱动。
 */
public final class ActionTabScroller extends VBox {

    private final ScrollPane scroll;
    private final ScrollBar bar = new ScrollBar();

    public ActionTabScroller(HBox content) {
        setSpacing(2);
        getStyleClass().add("action-tab-scroller");
        content.setMinWidth(Region.USE_PREF_SIZE);

        scroll = new ScrollPane(content);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setFitToHeight(true);
        scroll.setPannable(true);
        scroll.setPrefViewportHeight(44);

        bar.setOrientation(Orientation.HORIZONTAL);
        bar.getStyleClass().add("action-tab-scrollbar");
        bar.setMin(0);
        bar.setMax(1);
        bar.setUnitIncrement(0.05);
        bar.setBlockIncrement(0.2);
        bar.setMinHeight(16);
        bar.setPrefHeight(16);
        bar.setMaxHeight(16);
        bar.valueProperty().bindBidirectional(scroll.hvalueProperty());
        scroll.viewportBoundsProperty().addListener((obs, oldBounds, bounds) -> updateThumb());
        content.widthProperty().addListener((obs, oldValue, newValue) -> updateThumb());

        getChildren().addAll(bar, scroll);
        updateThumb();
    }

    private void updateThumb() {
        javafx.application.Platform.runLater(() -> {
            double viewportWidth = scroll.getViewportBounds() == null ? 0 : scroll.getViewportBounds().getWidth();
            double contentWidth = Math.max(1, scroll.getContent().prefWidth(-1));
            bar.setVisibleAmount(Math.min(1, viewportWidth / contentWidth));
            bar.setVisible(true);
            bar.setManaged(true);
        });
    }
}
