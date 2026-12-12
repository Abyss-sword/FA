package ui.content;

import java.util.ArrayList;
import java.util.List;

/**
 * 轻量 Markdown → ContentDocument：只覆盖产品内实际使用的标题、段落、列表、表格、引用与提示。
 *
 * <p>不做完整 Markdown 兼容；无法识别的行按段落保留，绝不丢内容。</p>
 */
public final class MarkdownContentParser {

    private MarkdownContentParser() {
    }

    public static ContentDocument parse(String markdown, String title) {
        ContentDocument.Builder builder = ContentDocument.builder().title(title);
        if (markdown == null || markdown.isBlank()) {
            return builder.build();
        }
        String[] lines = markdown.replace("\r\n", "\n").replace('\r', '\n').split("\n");
        List<String> paragraph = new ArrayList<>();
        List<String> bullets = new ArrayList<>();
        List<String> numbered = new ArrayList<>();
        List<List<String>> tableRows = new ArrayList<>();
        int index = 0;

        while (index < lines.length) {
            String raw = lines[index];
            String line = raw == null ? "" : raw.trim();
            if (line.isEmpty()) {
                flushParagraph(builder, paragraph);
                flushList(builder, bullets, false);
                flushList(builder, numbered, true);
                index++;
                continue;
            }
            if (line.startsWith("|")) {
                flushParagraph(builder, paragraph);
                flushList(builder, bullets, false);
                flushList(builder, numbered, true);
                tableRows.clear();
                while (index < lines.length && lines[index].trim().startsWith("|")) {
                    List<String> cells = splitRow(lines[index]);
                    if (!isSeparator(cells)) {
                        tableRows.add(cells);
                    }
                    index++;
                }
                if (!tableRows.isEmpty()) {
                    List<String> headers = tableRows.get(0);
                    List<List<String>> rows = tableRows.size() > 1
                            ? new ArrayList<>(tableRows.subList(1, tableRows.size())) : List.of();
                    builder.add(new ContentDocument.Table(headers, rows, 0));
                }
                continue;
            }
            if (line.startsWith("#")) {
                flushParagraph(builder, paragraph);
                flushList(builder, bullets, false);
                flushList(builder, numbered, true);
                int level = 2;
                while (level < line.length() && line.charAt(level - 1) == '#') {
                    level++;
                }
                String text = line.substring(Math.min(level - 1, line.length())).trim();
                builder.add(new ContentDocument.Heading(level <= 3 ? 2 : 3, text));
                index++;
                continue;
            }
            if (line.startsWith("- ") || line.startsWith("* ") || line.startsWith("· ")) {
                flushParagraph(builder, paragraph);
                flushList(builder, numbered, true);
                bullets.add(cleanInline(line.substring(2).trim()));
                index++;
                continue;
            }
            if (line.matches("^\\d+[.、]\\s+.*")) {
                flushParagraph(builder, paragraph);
                flushList(builder, bullets, false);
                numbered.add(cleanInline(line.replaceFirst("^\\d+[.、]\\s+", "")));
                index++;
                continue;
            }
            if (line.startsWith(">")) {
                flushParagraph(builder, paragraph);
                flushList(builder, bullets, false);
                flushList(builder, numbered, true);
                builder.add(new ContentDocument.Quote(cleanInline(line.substring(1).trim()), null));
                index++;
                continue;
            }
            if (line.startsWith("提示") || line.startsWith("注意") || line.startsWith("警告")) {
                flushParagraph(builder, paragraph);
                flushList(builder, bullets, false);
                flushList(builder, numbered, true);
                ContentDocument.CalloutKind kind = line.startsWith("警告")
                        ? ContentDocument.CalloutKind.WARNING
                        : line.startsWith("提示") ? ContentDocument.CalloutKind.TIP
                        : ContentDocument.CalloutKind.INFO;
                builder.add(new ContentDocument.Callout(kind, null, cleanInline(line)));
                index++;
                continue;
            }
            flushList(builder, bullets, false);
            flushList(builder, numbered, true);
            paragraph.add(cleanInline(line));
            index++;
        }
        flushParagraph(builder, paragraph);
        flushList(builder, bullets, false);
        flushList(builder, numbered, true);
        return builder.build();
    }

    private static void flushParagraph(ContentDocument.Builder builder, List<String> lines) {
        if (lines.isEmpty()) {
            return;
        }
        StringBuilder text = new StringBuilder();
        for (String line : lines) {
            if (text.length() > 0) {
                text.append(' ');
            }
            text.append(line);
        }
        builder.add(new ContentDocument.Paragraph(text.toString()));
        lines.clear();
    }

    private static void flushList(ContentDocument.Builder builder, List<String> items, boolean numbered) {
        if (items.isEmpty()) {
            return;
        }
        builder.add(numbered ? new ContentDocument.NumberedList(List.copyOf(items))
                : new ContentDocument.BulletList(List.copyOf(items)));
        items.clear();
    }

    private static List<String> splitRow(String line) {
        String trimmed = line.trim();
        if (trimmed.startsWith("|")) {
            trimmed = trimmed.substring(1);
        }
        if (trimmed.endsWith("|")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        List<String> cells = new ArrayList<>();
        for (String cell : trimmed.split("\\|")) {
            cells.add(cleanInline(cell.trim()));
        }
        return cells;
    }

    private static boolean isSeparator(List<String> cells) {
        if (cells.isEmpty()) {
            return false;
        }
        for (String cell : cells) {
            if (!cell.matches("^:?-{3,}:?$")) {
                return false;
            }
        }
        return true;
    }

    /** 去掉最常见的内联标记；不改变文字内容。 */
    public static String cleanInline(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("**", "").replace("__", "").replace("`", "").trim();
    }
}
