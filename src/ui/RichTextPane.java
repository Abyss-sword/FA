package ui;

import javafx.scene.Node;
import javafx.scene.web.WebView;
import util.UIStyleManager;

/**
 * 富文本展示组件（替代大段纯文本 TextArea）。
 *
 * <p>把应用内现有的纯文本内容渲染成排版更好的 HTML：
 * <ul>
 *   <li>支持 `## 标题`、`**加粗**`、`- / · / •` 列表、`1.` 有序列表、`---`/`════` 分隔线；</li>
 *   <li>标题与内容按分节卡片排版，行高、间距、字号更舒展，不再是等宽纯文本块；</li>
 *   <li>颜色跟随白天/黑夜主题，主题切换时自动重绘。</li>
 * </ul>
 */
public final class RichTextPane {

    private final WebView webView = new WebView();
    private String rawText = "";
    private boolean autoHeight;

    public RichTextPane() {
        webView.setContextMenuEnabled(false);
        webView.setZoom(1.0);
        webView.setPrefHeight(320);
        UIStyleManager.getInstance().currentStyleProperty().addListener((obs, oldStyle, newStyle) -> render());
        webView.getEngine().getLoadWorker().stateProperty().addListener((obs, oldState, newState) -> {
            if (newState == javafx.concurrent.Worker.State.SUCCEEDED) {
                fitHeightToContent();
            }
        });
        webView.widthProperty().addListener((obs, oldWidth, newWidth) -> fitHeightToContent());
    }

    /** 让内容撑满自身高度，滚动交给外层 ScrollPane。 */
    public void setAutoHeight(boolean autoHeight) {
        this.autoHeight = autoHeight;
        render();
    }

    private void fitHeightToContent() {
        if (!autoHeight) {
            return;
        }
        javafx.application.Platform.runLater(() -> {
            try {
                Object result = webView.getEngine().executeScript(
                        "(function(){var b=document.body;var d=document.documentElement;"
                                + "return Math.max(b?b.scrollHeight:0,d?d.scrollHeight:0);})()");
                if (result instanceof Number number) {
                    double height = Math.max(120, number.doubleValue() + 2);
                    if (Math.abs(webView.getPrefHeight() - height) > 2) {
                        webView.setPrefHeight(height);
                        webView.setMinHeight(height);
                        webView.setMaxHeight(height);
                    }
                }
            } catch (Exception ignored) {
                // 尚未加载完成时忽略
            }
        });
    }

    /** WebView 节点。 */
    public Node getView() {
        return webView;
    }

    /** 设置要展示的纯文本/轻量标记文本。 */
    public void setText(String text) {
        this.rawText = text == null ? "" : text;
        render();
    }

    /** 调整展示高度。 */
    public void setPrefHeight(double height) {
        webView.setPrefHeight(height);
    }

    /** 主题切换后重新渲染。 */
    public void applyTheme() {
        render();
    }

    private boolean isNightMode() {
        return UIStyleManager.getInstance().getCurrentStyle() != UIStyleManager.UIStyle.DAY_MODE;
    }

    private void render() {
        webView.getEngine().loadContent(toHtml(rawText));
    }

    private String toHtml(String text) {
        boolean night = isNightMode();
        UIStyleManager.UIStyle style = UIStyleManager.getInstance().getCurrentStyle();
        String bg;
        String textColor;
        String mutedColor;
        String cardBg;
        String cardBorder;
        String accent;
        String hrColor;
        switch (style) {
            case COOL_TONE -> {
                bg = "#223247"; textColor = "#f4f8ff"; mutedColor = "#bccbde";
                cardBg = "#2b3e55"; cardBorder = "#4a617d"; accent = "#9ac5ff"; hrColor = "#4a617d";
            }
            case WARM_TONE -> {
                bg = "#33271e"; textColor = "#fff7ee"; mutedColor = "#d8c5ae";
                cardBg = "#403126"; cardBorder = "#6a5540"; accent = "#f7c183"; hrColor = "#6a5540";
            }
            case NIGHT_MODE -> {
                bg = "#12161b"; textColor = "#eef2f7"; mutedColor = "#95a1b2";
                cardBg = "#1a2027"; cardBorder = "#2b343f"; accent = "#7bdcb5"; hrColor = "#2b343f";
            }
            default -> {
                bg = "#f1ede6"; textColor = "#2a251f"; mutedColor = "#69635a";
                cardBg = "#fbf8f2"; cardBorder = "#dcd4c7"; accent = "#326b55"; hrColor = "#dcd4c7";
            }
        }
        return "<html><head><meta charset='UTF-8'><style>"
                + "html,body{margin:0;padding:0;background:" + bg + ";color:" + textColor + ";"
                + "font-family:'Microsoft YaHei UI','Segoe UI Variable','Segoe UI',sans-serif;}"
                + ".doc{padding:18px 24px 26px 24px;max-width:920px;}"
                + (autoHeight ? "html,body{overflow:hidden !important;}" : "")
                + "h2{font-size:18px;font-weight:600;line-height:1.4;margin:0 0 10px 0;"
                + "padding-left:12px;border-left:4px solid " + accent + ";color:" + textColor + ";}"
                + "p{margin:8px 0;line-height:1.8;}"
                + ".intro p{color:" + mutedColor + ";}"
                + "html::-webkit-scrollbar,body::-webkit-scrollbar{width:0;height:0;display:none;}"
                + ".card{background:" + cardBg + ";border:1px solid " + cardBorder + ";"
                + "border-radius:10px;padding:16px 20px;margin:14px 0;}"
                + "ul,ol{margin:6px 0 10px 0;padding-left:22px;}"
                + "li{margin:5px 0;line-height:1.75;}"
                + "ul li::marker{color:" + accent + ";}"
                + "ol li::marker{color:" + accent + ";font-weight:600;}"
                + "hr{border:none;border-top:1px solid " + hrColor + ";margin:14px 0;}"
                + "strong{font-weight:600;color:" + textColor + ";}"
                + "code{background:" + cardBg + ";border:1px solid " + cardBorder + ";border-radius:4px;padding:1px 4px;}"
                + "</style></head><body><div class='doc'>" + renderBody(text) + "</div></body></html>";
    }

    /** 轻量文本 → HTML：标题/列表/分隔线/加粗/代码。 */
    private String renderBody(String text) {
        StringBuilder intro = new StringBuilder();
        StringBuilder sections = new StringBuilder();
        StringBuilder current = null;
        boolean inList = false;
        boolean ordered = false;
        String[] lines = text.replace("\r\n", "\n").split("\n", -1);

        for (String rawLine : lines) {
            String line = rawLine == null ? "" : rawLine;
            String trimmed = line.trim();
            StringBuilder active = current != null ? current : intro;

            if (trimmed.isEmpty()) {
                if (inList) {
                    active.append(ordered ? "</ol>" : "</ul>");
                    inList = false;
                }
                continue;
            }
            // 分隔线
            if (trimmed.matches("[─═\\-]{3,}")) {
                if (inList) {
                    active.append(ordered ? "</ol>" : "</ul>");
                    inList = false;
                }
                active.append("<hr>");
                continue;
            }
            // 标题
            String heading = headingText(trimmed);
            if (heading != null) {
                if (inList) {
                    active.append(ordered ? "</ol>" : "</ul>");
                    inList = false;
                }
                if (current != null) {
                    sections.append("<div class='card'>").append(current).append("</div>");
                }
                current = new StringBuilder();
                current.append("<h2>").append(inline(heading)).append("</h2>");
                continue;
            }
            // 有序列表
            java.util.regex.Matcher orderedMatcher = java.util.regex.Pattern
                    .compile("^(\\d+)\\.\\s+(.*)$").matcher(trimmed);
            if (orderedMatcher.matches()) {
                if (!inList || !ordered) {
                    if (inList) {
                        active.append(ordered ? "</ol>" : "</ul>");
                    }
                    active.append("<ol>");
                    inList = true;
                    ordered = true;
                }
                active.append("<li>").append(inline(orderedMatcher.group(2))).append("</li>");
                continue;
            }
            // 无序列表（缩进行作为二级要点）
            java.util.regex.Matcher bulletMatcher = java.util.regex.Pattern
                    .compile("^[\\-·•]\\s+(.*)$").matcher(trimmed);
            if (bulletMatcher.matches()) {
                int indent = line.indexOf(trimmed);
                if (!inList || ordered) {
                    if (inList) {
                        active.append(ordered ? "</ol>" : "</ul>");
                    }
                    active.append("<ul>");
                    inList = true;
                    ordered = false;
                }
                String item = inline(bulletMatcher.group(1));
                if (indent >= 2) {
                    item = "<span style='margin-left:14px;'>◦ " + item + "</span>";
                }
                active.append("<li>").append(item).append("</li>");
                continue;
            }
            // 普通段落
            if (inList) {
                active.append(ordered ? "</ol>" : "</ul>");
                inList = false;
            }
            active.append("<p>").append(inline(trimmed)).append("</p>");
        }
        if (inList) {
            StringBuilder active = current != null ? current : intro;
            active.append(ordered ? "</ol>" : "</ul>");
        }
        if (current != null) {
            sections.append("<div class='card'>").append(current).append("</div>");
        }
        StringBuilder result = new StringBuilder();
        if (intro.length() > 0) {
            result.append("<div class='intro'>").append(intro).append("</div>");
        }
        result.append(sections);
        return result.toString();
    }

    /** 识别标题行：`## 标题`、`一、标题`、`1、标题`。 */
    private String headingText(String trimmed) {
        if (trimmed.startsWith("##")) {
            return trimmed.replaceFirst("^#+\\s*", "");
        }
        if (trimmed.matches("^[一二三四五六七八九十百]+、.*")) {
            return trimmed;
        }
        if (trimmed.matches("^\\d+、.*")) {
            return trimmed;
        }
        return null;
    }

    /** 行内标记：**加粗**、`代码`。 */
    private String inline(String text) {
        String escaped = escapeHtml(text);
        escaped = escaped.replaceAll("\\*\\*(.+?)\\*\\*", "<strong>$1</strong>");
        escaped = escaped.replaceAll("`([^`]+)`", "<code>$1</code>");
        return escaped;
    }

    private String escapeHtml(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
