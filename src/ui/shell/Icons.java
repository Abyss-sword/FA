package ui.shell;

import javafx.scene.Node;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.shape.SVGPath;

import java.util.Map;

/**
 * 3.2 图标集：24×24 viewBox 的线性图标，用 {@link SVGPath} 绘制。
 *
 * <p>不依赖字体或 emoji（Noto Sans SC 没有 emoji 字形，会显示成方框）；
 * 颜色和线宽由 CSS 决定（{@code .nav-icon} / {@code .btn-icon} 等），因此图标始终跟随主题文字色。
 * 图标显示尺寸固定，缩放只会改变整体大小而不会破坏笔画比例。
 */
public final class Icons {

    private static final Map<String, String> PATHS = Map.ofEntries(
            Map.entry("today", "M4 10.5 12 4l8 6.5M6.5 9.5V20h11V9.5M10 20v-5h4v5"),
            Map.entry("training", "M3 9h3v6H3zM18 9h3v6h-3zM6 12h12M8 7v10M16 7v10"),
            Map.entry("diet", "M4 11h16a8 8 0 0 1-16 0ZM9 8c0-2 1.5-2.5 1.5-4M14 8c0-2 1.5-2.5 1.5-4"),
            Map.entry("progress", "M4 19V5M4 19h16M7 15l4-5 3 3 5-6"),
            Map.entry("coach", "M12 3v3M5.5 6.5l2 2M3 13h3M18.5 8.5l-2 2M21 13h-3M8 21h8M9 17h6a5 5 0 0 0 0-10H9a5 5 0 0 0 0 10Z"),
            Map.entry("trash", "M4 7h16M9 7V5h6v2M6 7l1 13h10l1-13M10 11v5M14 11v5"),
            Map.entry("backup", "M4 7c0-1.7 3.6-3 8-3s8 1.3 8 3-3.6 3-8 3-8-1.3-8-3ZM4 7v5c0 1.7 3.6 3 8 3s8-1.3 8-3V7M4 12v5c0 1.7 3.6 3 8 3s8-1.3 8-3v-5"),
            Map.entry("log", "M6 4h9l3 3v13H6zM9 9h6M9 13h6M9 17h4"),
            Map.entry("settings", "M12 9a3 3 0 1 0 0 6 3 3 0 0 0 0-6ZM12 3v2.5M12 18.5V21M3 12h2.5M18.5 12H21M5.6 5.6l1.8 1.8M16.6 16.6l1.8 1.8M18.4 5.6l-1.8 1.8M7.4 16.6l-1.8 1.8"),
            Map.entry("spark", "M12 3l1.8 5.2L19 10l-5.2 1.8L12 17l-1.8-5.2L5 10l5.2-1.8Z"),
            Map.entry("play", "M8 5v14l11-7Z"),
            Map.entry("arrow", "M5 12h14M13 6l6 6-6 6"),
            Map.entry("plus", "M12 5v14M5 12h14"),
            Map.entry("search", "M10.5 17a6.5 6.5 0 1 0 0-13 6.5 6.5 0 0 0 0 13ZM15.2 15.2 20 20"),
            Map.entry("chevron", "M9 6l6 6-6 6"),
            Map.entry("check", "M5 12.5 10 17l9-10"),
            Map.entry("warning", "M12 4 3 20h18L12 4ZM12 10v5M12 17.5v.5"),
            Map.entry("error", "M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18ZM12 7v6M12 16.5v.5"),
            Map.entry("info", "M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18ZM12 11v5M12 7.5v.5"),
            Map.entry("clock", "M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18ZM12 7v5l3 2"),
            Map.entry("photo", "M4 6h16v12H4zM4 15l5-4 4 3 3-2 4 3M15 8.5v.5"),
            Map.entry("refresh", "M20 12a8 8 0 1 1-2.34-5.66M20 4v5h-5")
    );

    private Icons() {
    }

    /** 图标原始路径数据；未知名称返回 null。 */
    public static String pathData(String name) {
        return PATHS.get(name);
    }

    /** 按显示尺寸生成图标节点（StackPane 固定尺寸，便于放进按钮/导航项）。 */
    public static Node of(String name, double size) {
        String data = PATHS.get(name);
        if (data == null) {
            Region fallback = new Region();
            fallback.setMinSize(size, size);
            fallback.setPrefSize(size, size);
            return fallback;
        }
        SVGPath path = new SVGPath();
        path.setContent(data);
        path.getStyleClass().add("nav-icon");
        double scale = size / 24.0;
        path.setScaleX(scale);
        path.setScaleY(scale);
        StackPane box = new StackPane(path);
        box.setMinSize(size, size);
        box.setPrefSize(size, size);
        box.setMaxSize(size, size);
        return box;
    }
}
