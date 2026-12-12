package util;

import javafx.scene.Node;

/**
 * 全局字体：与 DSH / 现代 Web UI 接近的无衬线字体。
 *
 * <p>优先使用系统已安装的 Noto Sans SC（中文与拉丁字形统一、现代感强）；
 * 若机器未安装则由 JavaFX 回退到系统默认字体。对话框 / 独立窗口需显式调用
 * {@link #apply(Node)}，主窗口通过 CSS 的 .root 规则继承。
 */
public final class AppFont {

    public static final String FAMILY = chooseFamily();

    /** WebView / 报告 HTML 使用的字体栈（浏览器支持多字体回退）。 */
    public static final String HTML_STACK =
            "'Microsoft YaHei UI','Segoe UI Variable','Segoe UI',sans-serif";

    private AppFont() {
    }

    /** 选择本机可用的最佳 UI 字体；Noto Sans SC Medium 在 JavaFX 下渲染正确且更现代。 */
    private static String chooseFamily() {
        try {
            java.util.List<String> families = javafx.scene.text.Font.getFamilies();
            for (String candidate : new String[]{"Noto Sans SC Medium", "Microsoft YaHei UI",
                    "Segoe UI Variable", "Segoe UI", "Microsoft YaHei"}) {
                if (families.contains(candidate)) {
                    return candidate;
                }
            }
        } catch (Throwable ignored) {
            // 字体枚举失败时交给 JavaFX 默认字体
        }
        return "System";
    }

    /** 给节点追加字体设置（保留已有内联样式）。 */
    public static void apply(Node node) {
        if (node == null) {
            return;
        }
        String style = node.getStyle() == null ? "" : node.getStyle().trim();
        if (!style.endsWith(";")) {
            style = style.isEmpty() ? "" : style + ";";
        }
        node.setStyle(style + " -fx-font-family: '" + FAMILY + "';");
    }
}
