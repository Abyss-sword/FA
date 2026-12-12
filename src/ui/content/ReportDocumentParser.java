package ui.content;

import util.LanguageManager;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * 3.2.1 报告文本 → ContentDocument。
 *
 * <p>报告生成器输出的是带框线的纯文本（═ / ║ / ╠）；这里只做结构化，
 * 不改变任何结论，也不伪造缺失数据。框线、重复标题和空行被移除。</p>
 */
public final class ReportDocumentParser {

    private ReportDocumentParser() {
    }

    public static ContentDocument parse(String text, LanguageManager language) {
        ContentDocument.Builder builder = ContentDocument.builder();
        if (text == null || text.isBlank()) {
            return builder.build();
        }
        String[] lines = text.replace("\r\n", "\n").replace('\r', '\n').split("\n");
        boolean titleTaken = false;
        List<String> paragraph = new ArrayList<>();
        List<String> list = new ArrayList<>();
        List<String> meta = new ArrayList<>();

        for (String raw : lines) {
            String line = raw == null ? "" : raw.strip();
            if (line.isEmpty()) {
                flushParagraph(builder, paragraph);
                flushList(builder, list);
                continue;
            }
            if (isRule(line)) {
                flushParagraph(builder, paragraph);
                flushList(builder, list);
                continue;
            }
            if (line.startsWith("║")) {
                String content = cleanBox(line);
                if (content.isEmpty()) {
                    continue;
                }
                flushParagraph(builder, paragraph);
                flushList(builder, list);
                if (!titleTaken) {
                    titleTaken = true;
                    builder.title(content);
                } else {
                    builder.add(new ContentDocument.Heading(2, content));
                }
                continue;
            }
            line = cleanBox(line);
            if (line.isEmpty()) {
                continue;
            }
            String source = line;
            if (!titleTaken) {
                titleTaken = true;
                builder.title(source);
                continue;
            }
            if (source.startsWith("· ") || source.startsWith("- ") || source.startsWith("* ")) {
                flushParagraph(builder, paragraph);
                list.add(source.substring(2).trim());
                continue;
            }
            if (source.matches("^\\d+[.、]\\s+.*")) {
                flushParagraph(builder, paragraph);
                list.add(source.replaceFirst("^\\d+[.、]\\s+", "").trim());
                continue;
            }
            flushList(builder, list);
            paragraph.add(source);
        }
        flushParagraph(builder, paragraph);
        flushList(builder, list);

        builder.add(new ContentDocument.Divider());
        builder.add(new ContentDocument.Evidence(List.of(
                language == null ? "" : language.getString("report3.evidence.local"),
                language == null ? "" : language.getString("report3.evidence.incomplete"))));
        return builder.build();
    }

    private static boolean isRule(String line) {
        int box = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '═' || c == '╠' || c == '╣' || c == '╔' || c == '╗' || c == '╚' || c == '╝'
                    || c == '─' || c == '-' || c == '|' || c == '║' || c == ' ') {
                box++;
            }
        }
        return box == line.length() && line.length() >= 3;
    }

    private static String cleanBox(String line) {
        String value = line.strip();
        while (value.startsWith("║") || value.startsWith("│") || value.startsWith("|")) {
            value = value.substring(1).strip();
        }
        while (value.endsWith("║") || value.endsWith("│") || value.endsWith("|")) {
            value = value.substring(0, value.length() - 1).strip();
        }
        return value.replaceAll("[ ]{2,}", " ");
    }

    private static void flushParagraph(ContentDocument.Builder builder, List<String> lines) {
        if (lines.isEmpty()) {
            return;
        }
        // 3.2.2：历史报告兼容路径也逐行成段，绝不再用空格把数据行拼成大段
        for (String line : lines) {
            String value = line == null ? "" : line.strip();
            if (!value.isEmpty()) {
                builder.add(new ContentDocument.Paragraph(value));
            }
        }
        lines.clear();
    }

    private static void flushList(ContentDocument.Builder builder, List<String> items) {
        if (items.isEmpty()) {
            return;
        }
        builder.add(new ContentDocument.BulletList(List.copyOf(items)));
        items.clear();
    }
}
