package ui;

import javafx.scene.text.TextFlow;
import javafx.scene.text.Text;

import java.util.ArrayList;
import java.util.List;

/**
 * 把 AI 返回的 Markdown 渲染成可读文本（TextFlow）：标题、列表、加粗/代码、表格压缩为文本，
 * 不把 **、#、| 等标记直接展示给用户。
 */
public final class MarkdownTextFlow {

    private MarkdownTextFlow() {
    }

    public static TextFlow create(String markdown) {
        TextFlow flow = new TextFlow();
        flow.getStyleClass().add("chat-md");
        if (markdown == null || markdown.isBlank()) {
            flow.getChildren().add(text("", "chat-md-text"));
            return flow;
        }
        String[] lines = markdown.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        boolean inCode = false;
        double maxWidth = 140;
        for (String raw : lines) {
            String line = raw == null ? "" : raw;
            if (line.trim().startsWith("```")) {
                inCode = !inCode;
                continue;
            }
            if (inCode) {
                appendPlain(flow, line, "chat-md-code");
                maxWidth = Math.max(maxWidth, displayWidth(line) + 16);
                continue;
            }
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                flow.getChildren().add(text("\n", "chat-md-text"));
                continue;
            }
            if (trimmed.matches("^[-*_]{3,}$")) {
                appendPlain(flow, "────────", "chat-md-muted");
                continue;
            }
            if (trimmed.startsWith("|")) {
                if (trimmed.matches("^\\|?[\\s:|-]+\\|?$")) {
                    continue;
                }
                List<String> cells = new ArrayList<>();
                for (String cell : trimmed.split("\\|")) {
                    String value = cell.trim();
                    if (!value.isEmpty()) {
                        cells.add(value);
                    }
                }
                if (cells.isEmpty()) {
                    continue;
                }
                String joined = String.join("  ·  ", cells);
                appendInline(flow, joined);
                maxWidth = Math.max(maxWidth, displayWidth(joined) + 16);
                continue;
            }
            if (trimmed.matches("^#{1,6}\\s+.*")) {
                String heading = trimmed.replaceFirst("^#{1,6}\\s+", "").replaceAll("\\s+#+$", "");
                appendPlain(flow, heading, "chat-md-heading");
                maxWidth = Math.max(maxWidth, displayWidth(heading) + 16);
                continue;
            }
            if (trimmed.startsWith(">")) {
                String quote = trimmed.replaceFirst("^>\\s?", "");
                appendPlain(flow, "│ " + quote, "chat-md-muted");
                maxWidth = Math.max(maxWidth, displayWidth(quote) + 24);
                continue;
            }
            if (trimmed.matches("^[-*+]\\s+.*")) {
                String item = trimmed.replaceFirst("^[-*+]\\s+", "");
                flow.getChildren().add(text("• ", "chat-md-text"));
                appendInline(flow, item);
                maxWidth = Math.max(maxWidth, displayWidth(item) + 24);
                continue;
            }
            if (trimmed.matches("^\\d+[.)]\\s+.*")) {
                int index = trimmed.indexOf(' ');
                String prefix = trimmed.substring(0, index + 1);
                String item = trimmed.substring(index + 1);
                flow.getChildren().add(text(prefix, "chat-md-text"));
                appendInline(flow, item);
                maxWidth = Math.max(maxWidth, displayWidth(item) + 24);
                continue;
            }
            appendInline(flow, trimmed);
            maxWidth = Math.max(maxWidth, displayWidth(trimmed) + 16);
        }
        flow.setMaxWidth(640);
        flow.setPrefWidth(Math.min(640, maxWidth));
        return flow;
    }

    /** 解析行内 markdown：**加粗**、`代码`、[文字](链接)、单 * 下划线斜体等。 */
    private static void appendInline(TextFlow flow, String line) {
        int i = 0;
        StringBuilder plain = new StringBuilder();
        while (i < line.length()) {
            if (line.startsWith("**", i) || line.startsWith("__", i)) {
                flush(flow, plain);
                String marker = line.substring(i, i + 2);
                int end = line.indexOf(marker, i + 2);
                if (end > i + 2) {
                    flow.getChildren().add(text(line.substring(i + 2, end), "chat-md-bold"));
                    i = end + 2;
                    continue;
                }
                plain.append(marker);
                i += 2;
                continue;
            }
            if (line.charAt(i) == '`') {
                flush(flow, plain);
                int end = line.indexOf('`', i + 1);
                if (end > i + 1) {
                    flow.getChildren().add(text(line.substring(i + 1, end), "chat-md-code"));
                    i = end + 1;
                    continue;
                }
                plain.append('`');
                i++;
                continue;
            }
            if (line.charAt(i) == '[') {
                int close = line.indexOf(']', i + 1);
                int openParen = close >= 0 ? line.indexOf('(', close + 1) : -1;
                int closeParen = openParen >= 0 ? line.indexOf(')', openParen + 1) : -1;
                if (close > i && openParen == close + 1 && closeParen > openParen) {
                    flush(flow, plain);
                    String label = line.substring(i + 1, close);
                    String url = line.substring(openParen + 1, closeParen);
                    flow.getChildren().add(text(label, "chat-md-text"));
                    flow.getChildren().add(text(" (" + url + ")", "chat-md-muted"));
                    i = closeParen + 1;
                    continue;
                }
            }
            if (line.charAt(i) == '*' || line.charAt(i) == '_' || line.charAt(i) == '~') {
                // 单星号/下划线/删除线：去掉标记，保留文字
                i++;
                continue;
            }
            plain.append(line.charAt(i));
            i++;
        }
        flush(flow, plain);
        flow.getChildren().add(text("\n", "chat-md-text"));
    }

    private static void flush(TextFlow flow, StringBuilder plain) {
        if (plain.length() > 0) {
            flow.getChildren().add(text(plain.toString(), "chat-md-text"));
            plain.setLength(0);
        }
    }

    private static void appendPlain(TextFlow flow, String value, String styleClass) {
        flow.getChildren().add(text(value, styleClass));
        flow.getChildren().add(text("\n", "chat-md-text"));
    }

    private static Text text(String value, String styleClass) {
        Text text = new Text(value == null ? "" : value);
        text.getStyleClass().add(styleClass);
        return text;
    }

    private static int displayWidth(String value) {
        int width = 0;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            width += c > 0x2E80 ? 13 : 7;
        }
        return width;
    }

    /** 供外部判断文本是否包含 Markdown 标记（如“是否已重新渲染”）。 */
    public static boolean looksLikeMarkdown(String text) {
        return text != null && text.matches("(?s).*([*#]|\\[.*\\]\\(.*\\)|`).*");
    }
}
