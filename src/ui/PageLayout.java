package ui;

import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;

/**
 * 页面外层布局：内容定宽居中。
 *
 * <p>大屏上不把卡片拉成超长行，小屏自动收窄；四种主题都不改背景，只改内容宽度。</p>
 */
public final class PageLayout {

    /** 内容区最大宽度。超过这个宽度留白，而不是继续拉宽。 */
    public static final double CONTENT_MAX_WIDTH = 1240;
    /** 工作空间页（训练/教练）最大宽度。 */
    public static final double WIDE_MAX_WIDTH = 1560;

    private PageLayout() {
    }

    /** 把页面内容包进定宽居中的滚动容器。 */
    public static ScrollPane scroll(Node content) {
        return scroll(content, CONTENT_MAX_WIDTH);
    }

    /** 工作空间页（主从布局/宽表）用更宽的容器。 */
    public static ScrollPane scrollWide(Node content) {
        return scroll(content, WIDE_MAX_WIDTH);
    }

    /** 把页面内容包进指定最大宽度的居中滚动容器。 */
    public static ScrollPane scroll(Node content, double maxWidth) {
        if (content instanceof Region region) {
            region.setMaxWidth(maxWidth);
        }
        StackPane holder = new StackPane(content);
        StackPane.setAlignment(content, Pos.TOP_CENTER);
        ScrollPane scroll = new ScrollPane(holder);
        scroll.setFitToWidth(true);
        scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        scroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        scroll.getStyleClass().add("page-scroll");
        return scroll;
    }
}
