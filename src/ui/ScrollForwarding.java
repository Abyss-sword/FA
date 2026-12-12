package ui;

import javafx.scene.Node;
import javafx.scene.control.ScrollPane;
import javafx.scene.input.ScrollEvent;

/**
 * 把 WebView 上的滚轮事件转交给外层 ScrollPane。
 * <p>报告 WebView 已按正文撑高且禁用内部滚动，但 WebView 仍会吞掉滚轮事件；
 * 在它上面加过滤器，让整个报告页面可以正常上下滑动。</p>
 */
public final class ScrollForwarding {

    private ScrollForwarding() {
    }

    public static void install(Node node, ScrollPane scrollPane) {
        if (node == null || scrollPane == null) {
            return;
        }
        node.addEventFilter(ScrollEvent.SCROLL, event -> {
            double contentHeight = scrollPane.getContent() == null
                    ? 0 : scrollPane.getContent().getBoundsInLocal().getHeight();
            double viewportHeight = scrollPane.getViewportBounds().getHeight();
            double scrollable = contentHeight - viewportHeight;
            if (scrollable <= 0) {
                return;
            }
            double delta = -event.getDeltaY() / scrollable;
            scrollPane.setVvalue(Math.max(0, Math.min(1, scrollPane.getVvalue() + delta)));
            event.consume();
        });
    }
}
