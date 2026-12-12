package util;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.regex.Matcher;

/**
 * 报告HTML转换器
 * 将ASCII文本格式的报告转换为美化的HTML格式
 */
public class ReportHtmlConverter {
    
    /**
     * 将文本报告转换为HTML格式
     * 
     * @param textReport 原始文本报告
     * @return HTML格式的报告
     */
    public static String convertToHtml(String textReport) {
        if (textReport == null || textReport.trim().isEmpty()) {
            return createEmptyHtml();
        }
        
        // 彻底过滤掉所有替换字符和不可见字符
        textReport = cleanInvalidChars(textReport);
        // 移除所有emoji字符
        textReport = removeEmojis(textReport);
        
        StringBuilder html = new StringBuilder();
        
        // HTML头部和样式
        html.append("<!DOCTYPE html>\n");
        html.append("<html>\n");
        html.append("<head>\n");
        html.append("    <meta charset='UTF-8'>\n");
        html.append("    <style>\n");
        html.append(getReportStyles());
        html.append("    </style>\n");
        html.append("</head>\n");
        html.append("<body>\n");
        html.append("    <div class='report-container'>\n");
        
        // 转换文本内容
        String htmlContent = convertTextToHtml(textReport);
        html.append(htmlContent);
        
        html.append("    </div>\n");
        html.append("</body>\n");
        html.append("</html>");
        
        return html.toString();
    }
    
    /**
     * 清理无效字符
     * 彻底移除所有替换字符（U+FFFD，菱形问号符号），但保留所有有效的emoji字符
     */
    private static String cleanInvalidChars(String text) {
        if (text == null) return "";
        
        // 方法1: 直接移除所有U+FFFD字符（Unicode替换字符，菱形问号）
        text = text.replace("\uFFFD", "");
        text = text.replace("\ufffd", ""); // 小写形式
        
        // 方法2: 使用正则表达式移除所有替换字符
        text = text.replaceAll("[\uFFFD\ufffd]", "");
        
        // 方法3: 使用codePoint方式逐字符检查，正确处理emoji（代理对）
        StringBuilder cleaned = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); ) {
            int codePoint = text.codePointAt(i);
            int charCount = Character.charCount(codePoint);
            
            // 跳过Unicode替换字符 (U+FFFD)
            if (codePoint == 0xFFFD) {
                i += charCount; // 跳过这个字符（可能是单个char或代理对）
                continue;
            }
            
            // 如果是单个char
            if (charCount == 1) {
                char c = text.charAt(i);
                // 跳过控制字符（保留换行、制表、回车）
                if (c >= 0x0000 && c <= 0x001F && c != 0x000A && c != 0x000D && c != 0x0009) {
                    i++;
                    continue;
                }
                // 跳过DEL字符
                if (c == 0x007F) {
                    i++;
                    continue;
                }
                // 保留所有其他字符
                cleaned.append(c);
                i++;
            } else {
                // 代理对（通常是emoji），直接追加
                cleaned.appendCodePoint(codePoint);
                i += charCount;
            }
        }
        
        return cleaned.toString();
    }
    
    /**
     * 移除所有emoji字符
     */
    private static String removeEmojis(String text) {
        if (text == null) return "";
        
        // 使用codePoint方式移除emoji字符
        StringBuilder cleaned = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); ) {
            int codePoint = text.codePointAt(i);
            int charCount = Character.charCount(codePoint);
            
            // 检查是否是emoji字符，如果是则跳过
            if (isEmoji(codePoint)) {
                i += charCount; // 跳过emoji字符
                continue;
            }
            
            // 保留非emoji字符
            if (charCount == 1) {
                cleaned.append(text.charAt(i));
            } else {
                cleaned.appendCodePoint(codePoint);
            }
            i += charCount;
        }
        
        return cleaned.toString();
    }
    
    /**
     * 判断是否是emoji字符
     */
    private static boolean isEmoji(int codePoint) {
        return (codePoint >= 0x1F300 && codePoint <= 0x1F9FF) ||  // 各种符号和象形文字
               (codePoint >= 0x2600 && codePoint <= 0x26FF) ||   // 杂项符号
               (codePoint >= 0x2700 && codePoint <= 0x27BF) ||   // 装饰符号
               (codePoint >= 0x1F600 && codePoint <= 0x1F64F) ||  // 表情符号
               (codePoint >= 0x1F680 && codePoint <= 0x1F6FF) || // 交通和地图符号
               (codePoint >= 0x1F900 && codePoint <= 0x1F9FF) ||  // 补充符号和象形文字
               (codePoint >= 0x1FA00 && codePoint <= 0x1FAFF) ||  // 扩展-A
               (codePoint == 0x2B50) ||  // ⭐
               (codePoint == 0x1F31F) ||  // 🌟
               (codePoint == 0x1F44D) ||  // 👍
               (codePoint == 0x1F4CA) ||  // 📊
               (codePoint == 0x26A0) ||   // ⚠
               (codePoint == 0x1F680) ||  // 🚀
               (codePoint == 0x1F4AA) ||  // 💪
               (codePoint == 0x27A1) ||   // ➡
               (codePoint == 0x1F60A) ||  // 😊
               (codePoint == 0x1F610) ||  // 😐
               (codePoint == 0x1F634) ||  // 😴
               (codePoint == 0x1F4C8) ||  // 📈
               (codePoint == 0x1F4A1) ||  // 💡
               (codePoint == 0x2705) ||   // ✅
               (codePoint == 0x1F6A8) ||  // 🚨
               (codePoint == 0xFE0F);     // 变体选择器-16（用于某些emoji）
    }
    
    /**
     * 获取报告样式CSS
     */
    private static String getReportStyles() {
        return """
            :root {
                --bg: #F5F3EE; --surface: #FFFFFF; --surface-2: #EFEBE3;
                --text: #1F2429; --muted: #5A646E; --border: #DED8CC;
                --accent: #2C6B53; --warning: #9A6414; --danger: #A8433A; --info: #2F6272;
            }
            * { box-sizing: border-box; }
            html, body { margin: 0; padding: 0; background: var(--bg); color: var(--text); }
            body {
                padding: 4px 6px 10px 6px;
                font-family: 'Noto Sans SC', 'Microsoft YaHei UI', 'Segoe UI', sans-serif;
                font-size: 14.5px;
                line-height: 1.8;
                -webkit-font-smoothing: antialiased;
            }
            .report-container { max-width: 820px; margin: 0 auto; padding: 0; background: transparent; box-shadow: none; border: none; }
            .report-header { padding: 0 0 14px 0; margin: 0 0 16px 0; border-bottom: 1px solid var(--border); }
            .report-eyebrow { font-size: 10.5px; letter-spacing: 1.2px; font-weight: 700; color: var(--accent); margin-bottom: 6px; text-transform: uppercase; }
            .report-title { text-align: left; font-size: 24px; line-height: 1.35; margin: 0; padding: 0; border: none; color: var(--text); font-weight: 700; }
            .report-title::after { display: none; }
            .report-meta { display: flex; flex-wrap: wrap; gap: 6px; margin-top: 10px; }
            .meta-chip { display: inline-block; padding: 3px 9px; border-radius: 999px; background: var(--surface); border: 1px solid var(--border); color: var(--muted); font-size: 11.5px; }
            .report-body { display: block; }
            .report-section { margin: 12px 0; padding: 15px 18px; background: var(--surface); border: 1px solid var(--border); border-left: 2px solid var(--border); border-radius: 12px; box-shadow: none; transform: none; }
            .report-section:hover { transform: none; box-shadow: none; border-color: var(--border); }
            .section-title { font-size: 17px; line-height: 1.4; margin: 0 0 8px 0; color: var(--text); font-weight: 700; }
            .section-content { font-size: 14.5px; line-height: 1.8; color: var(--text); }
            .paragraph { margin: 9px 0; line-height: 1.8; white-space: pre-wrap; word-wrap: break-word; }
            h1 { font-size: 24px; margin: 8px 0 12px 0; }
            h2 { font-size: 17px; margin: 16px 0 8px 0; }
            h3 { font-size: 15px; margin: 12px 0 6px 0; }
            p { margin: 8px 0; }
            ul, ol { margin: 8px 0 8px 20px; padding: 0; }
            li { margin: 3px 0; }
            .info-line { padding: 6px 0; margin: 0; border-bottom: 1px solid var(--border); display: flex; gap: 10px; justify-content: space-between; }
            .info-line:last-child { border-bottom: none; }
            .metric-item { padding: 6px 0; margin: 0; border-bottom: 1px dashed var(--border); display: flex; gap: 10px; justify-content: space-between; }
            .metric-item:last-child { border-bottom: none; }
            .metric-label { color: var(--muted); font-size: 12px; }
            .metric-value { font-size: 14px; color: var(--text); font-weight: 600; font-variant-numeric: tabular-nums; }
            .highlight, .warning, .success, .info, .advice-item, .text-block { background: var(--surface-2); border: 1px solid var(--border); border-left: 3px solid var(--border); border-radius: 10px; padding: 10px 12px; margin: 10px 0; white-space: pre-wrap; word-wrap: break-word; box-shadow: none; }
            .highlight { border-left-color: var(--warning); }
            .warning { border-left-color: var(--danger); }
            .success { border-left-color: var(--accent); }
            .info { border-left-color: var(--info); }
            .advice-item { border-left-color: var(--accent); }
            .sub-section { margin: 10px 0; padding: 10px 12px; background: var(--surface-2); border: 1px solid var(--border); border-radius: 8px; }
            .sub-section-title { font-weight: 600; color: var(--text); margin-bottom: 6px; font-size: 14px; }
            .divider { margin: 12px 0; height: 1px; background: var(--border); }
            table { width: 100%; border-collapse: collapse; margin: 10px 0; font-size: 13px; }
            th, td { text-align: left; padding: 7px 9px; border-bottom: 1px solid var(--border); }
            th { font-size: 11.5px; color: var(--muted); font-weight: 700; background: var(--surface-2); }
            td.num, th.num { text-align: right; font-variant-numeric: tabular-nums; }
            pre, code { background: var(--surface-2); border: 1px solid var(--border); border-radius: 8px; padding: 10px; font-size: 12px; white-space: pre-wrap; word-break: break-word; }
            .data-basis, .algorithm, .hash { color: var(--muted); font-size: 11.5px; font-family: 'Consolas', monospace; }
            @media (max-width: 720px) { body { padding: 10px; } .report-section { padding: 12px 14px; } }
            """;
    }
    
    /**
     * 将文本内容转换为HTML
     */
    private static String convertTextToHtml(String text) {
        String[] lines = text.split("\n");
        List<Section> sections = parseSections(lines);
        String title = extractTitle(sections);

        String planName = null;
        String sessionCount = null;
        java.util.regex.Pattern namePattern = java.util.regex.Pattern.compile(
                "^(?:训练名称|计划名称|Training Name|Plan Name)\\s*[:：]\\s*(.+)$");
        java.util.regex.Pattern sessionPattern = java.util.regex.Pattern.compile(
                "^(?:训练会话数|会话数|Training Sessions?|Sessions?)\\s*[:：]?\\s*(\\d+).*$",
                java.util.regex.Pattern.CASE_INSENSITIVE);
        List<Section> explanations = new ArrayList<>();

        for (Section section : sections) {
            if (section.title != null) {
                java.util.regex.Matcher titleName = namePattern.matcher(section.title);
                if (titleName.matches()) {
                    if (planName == null) planName = titleName.group(1).trim();
                    section.title = null;
                } else if (title != null && title.equals(section.title)) {
                    section.title = null;
                }
            }
            List<String> cleaned = new ArrayList<>();
            for (String block : section.lines) {
                StringBuilder kept = new StringBuilder();
                for (String line : block.split("\n")) {
                    String trimmed = line.trim();
                    java.util.regex.Matcher nameMatcher = namePattern.matcher(trimmed);
                    if (nameMatcher.matches()) {
                        if (planName == null) planName = nameMatcher.group(1).trim();
                        continue;
                    }
                    java.util.regex.Matcher sessionMatcher = sessionPattern.matcher(trimmed);
                    if (sessionMatcher.matches()) {
                        if (sessionCount == null) sessionCount = sessionMatcher.group(1);
                        continue;
                    }
                    kept.append(line).append("\n");
                }
                String content = kept.toString().trim();
                if (!content.isEmpty()) cleaned.add(content);
            }
            section.lines = cleaned;
            extractInlineExplanations(section, explanations);
        }

        // 解释性内容：什么是疲劳 / 伤害风险、疲劳等级标准、强度分类标准、计算方法说明
        List<Section> bodySections = new ArrayList<>();
        for (Section section : sections) {
            String explanationTerm = explanationTerm(section.title);
            if (explanationTerm != null) {
                section.title = explanationTerm;
                explanations.add(section);
            } else if (isExplanationSection(section.title)) {
                explanations.add(section);
            } else {
                bodySections.add(section);
            }
        }
        bodySections = mergeUntitledSections(bodySections);

        java.util.LinkedHashMap<String, StringBuilder> glossary = new java.util.LinkedHashMap<>();
        for (Section explanation : explanations) {
            String key = glossaryKey(explanation.title);
            if (key == null) {
                continue;
            }
            StringBuilder content = glossary.computeIfAbsent(key, ignored -> new StringBuilder());
            if (content.length() > 0) {
                content.append("<div class='term-sep'></div>");
            }
            if (explanation.title != null && !explanation.title.isBlank()) {
                content.append("<div class='term-sub'>").append(escapeHtml(explanation.title)).append("</div>");
            }
            for (String block : explanation.lines) {
                String cleaned = cleanInvalidChars(block).trim();
                if (!cleaned.isEmpty()) {
                    content.append("<p>").append(escapeHtml(cleaned).replace("\n", "<br>")).append("</p>");
                }
            }
        }

        StringBuilder html = new StringBuilder();
        html.append("        <div class='report-header'>\n");
        html.append("            <div class='report-eyebrow'>FITNESSANALYZER</div>\n");
        if (title != null && !title.isEmpty()) {
            html.append("            <div class='report-title'>").append(escapeHtml(title)).append("</div>\n");
        }
        StringBuilder meta = new StringBuilder();
        if (planName != null) {
            meta.append("<span class='meta-chip'>")
                    .append(escapeHtml(util.LanguageManager.getInstance().getString("report.plan.name")))
                    .append(" ").append(escapeHtml(planName)).append("</span>");
        }
        if (sessionCount != null) {
            meta.append("<span class='meta-chip'>")
                    .append(escapeHtml(util.LanguageManager.getInstance().getString("report.session.count.label")))
                    .append(" ").append(escapeHtml(sessionCount)).append("</span>");
        }
        if (meta.length() > 0) {
            html.append("            <div class='report-meta'>").append(meta).append("</div>\n");
        }
        html.append("        </div>\n");
        html.append("        <div class='report-body'>\n");

        StringBuilder bodyHtml = new StringBuilder();
        List<String> sectionTitleHtml = new ArrayList<>();
        for (Section section : bodySections) {
            if (section.isEmpty()) continue;
            if ((section.title == null || section.title.isEmpty()) && section.lines.isEmpty()) continue;
            bodyHtml.append("            <div class='report-section'>\n");
            if (section.title != null && !section.title.isEmpty()) {
                String titlePlaceholder = "@@SECTION_TITLE_" + sectionTitleHtml.size() + "@@";
                sectionTitleHtml.add(escapeHtml(section.title));
                bodyHtml.append("                <div class='section-title'>")
                        .append(titlePlaceholder).append("</div>\n");
            }
            bodyHtml.append("                <div class='section-content'>\n");
            for (String content : section.lines) {
                if (content == null || content.trim().isEmpty()) continue;
                content = cleanInvalidChars(content);
                String[] contentLines = content.split("\n");
                if (contentLines.length > 1) {
                    StringBuilder paragraph = new StringBuilder();
                    for (String line : contentLines) {
                        line = line.trim();
                        if (!line.isEmpty()) paragraph.append(line).append("\n");
                    }
                    if (paragraph.length() > 0) {
                        bodyHtml.append("                    ")
                                .append(convertLineToHtml(paragraph.toString().trim(), true)).append("\n");
                    }
                } else {
                    bodyHtml.append("                    ")
                            .append(convertLineToHtml(content.trim(), false)).append("\n");
                }
            }
            bodyHtml.append("                </div>\n");
            bodyHtml.append("            </div>\n");
        }

        java.util.LinkedHashMap<String, String> termIds = new java.util.LinkedHashMap<>();
        int termIndex = 0;
        for (String key : glossary.keySet()) {
            termIds.put(key, "term-" + termIndex);
            termIndex++;
        }
        String linkedBody = linkTerms(bodyHtml.toString(), termIds);
        for (int i = 0; i < sectionTitleHtml.size(); i++) {
            linkedBody = linkedBody.replace("@@SECTION_TITLE_" + i + "@@", sectionTitleHtml.get(i));
        }
        html.append(linkedBody);
        html.append("        </div>\n");

        if (!glossary.isEmpty()) {
            html.append("        <div class='term-panels'>\n");
            for (var entry : glossary.entrySet()) {
                html.append("            <div id='").append(termIds.get(entry.getKey()))
                        .append("' class='term-panel'>")
                        .append(entry.getValue()).append("</div>\n");
            }
            html.append("        </div>\n");
        }
        html.append("<script>")
                .append("function showTerm(id,ev){ev.stopPropagation();")
                .append("var panel=document.getElementById(id);")
                .append("var wasOpen=panel.style.display==='block';")
                .append("document.querySelectorAll('.term-panel').forEach(function(p){p.style.display='none';});")
                .append("if(!wasOpen){panel.style.display='block';")
                .append("var x=ev.clientX+12,y=ev.clientY+12;")
                .append("x=Math.min(window.innerWidth-440,Math.max(8,x));")
                .append("y=Math.min(window.innerHeight-180,Math.max(8,y));")
                .append("panel.style.left=x+'px';panel.style.top=y+'px';}}")
                .append("document.addEventListener('click',function(e){")
                .append("if(!e.target.closest('.term-link')&&!e.target.closest('.term-panel')){")
                .append("document.querySelectorAll('.term-panel').forEach(function(p){p.style.display='none';});}});")
                .append("</script>");
        return html.toString();
    }

    private static List<Section> mergeUntitledSections(List<Section> sections) {
        List<Section> merged = new ArrayList<>();
        for (Section section : sections) {
            if (section.title == null || section.title.isBlank()) {
                if (merged.isEmpty()) {
                    merged.add(section);
                } else {
                    merged.get(merged.size() - 1).lines.addAll(section.lines);
                }
            } else {
                merged.add(section);
            }
        }
        return merged;
    }

    private static String linkTerms(String html, java.util.LinkedHashMap<String, String> termIds) {
        if (termIds.isEmpty() || html.isEmpty()) {
            return html;
        }
        StringBuilder out = new StringBuilder();
        java.util.regex.Matcher tagMatcher = java.util.regex.Pattern.compile("<[^>]*>").matcher(html);
        int last = 0;
        while (tagMatcher.find()) {
            out.append(linkTermsInSegment(html.substring(last, tagMatcher.start()), termIds));
            out.append(tagMatcher.group());
            last = tagMatcher.end();
        }
        out.append(linkTermsInSegment(html.substring(last), termIds));
        return out.toString();
    }

    private static String linkTermsInSegment(String segment, java.util.LinkedHashMap<String, String> termIds) {
        String result = segment;
        for (var entry : termIds.entrySet()) {
            String term = entry.getKey();
            if (term.isEmpty()) {
                continue;
            }
            String escapedTerm = term.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
            String replacement = "<span class='term-link' data-term='" + escapedTerm
                    + "' onclick=\"showTerm('" + entry.getValue() + "', event)\">" + escapedTerm + "</span>";
            result = result.replaceFirst(java.util.regex.Pattern.quote(escapedTerm), replacement);
        }
        return result;
    }

    private static boolean isExplanationSection(String title) {
        if (title == null) {
            return false;
        }
        return title.contains("等级标准") || title.contains("分类标准")
                || title.contains("计算方法说明") || title.contains("计算方法");
    }

    private static void extractInlineExplanations(Section section, List<Section> explanations) {
        List<String> keptBlocks = new ArrayList<>();
        for (String block : section.lines) {
            String[] lines = block.split("\n", -1);
            StringBuilder normal = new StringBuilder();
            for (int i = 0; i < lines.length; i++) {
                String line = lines[i].trim();
                String term = explanationTerm(line);
                if (term == null) {
                    term = standardsTerm(line);
                }
                if (term == null) {
                    normal.append(lines[i]).append("\n");
                    continue;
                }
                StringBuilder body = new StringBuilder();
                int j = i + 1;
                while (j < lines.length && !isExplanationStop(lines[j])) {
                    String next = lines[j].trim();
                    if (!next.isEmpty()) {
                        body.append(next).append("\n");
                    }
                    j++;
                }
                if (body.length() > 0) {
                    Section glossary = new Section();
                    glossary.title = term;
                    glossary.lines.add(body.toString().trim());
                    explanations.add(glossary);
                }
                i = j - 1;
            }
            String content = normal.toString().trim();
            if (!content.isEmpty()) {
                keptBlocks.add(content);
            }
        }
        section.lines = keptBlocks;
    }

    private static String standardsTerm(String line) {
        String value = line == null ? "" : line.trim();
        if (value.matches("^(疲劳等级标准|风险等级标准|强度分类标准|计算方法说明|计算方法).*$")) {
            if (value.contains("疲劳")) {
                return "疲劳等级标准";
            }
            if (value.contains("风险")) {
                return "风险等级标准";
            }
            return "强度分类标准";
        }
        return null;
    }

    private static boolean isExplanationStop(String rawLine) {
        String line = rawLine == null ? "" : rawLine.trim();
        if (line.isEmpty()) {
            return false;
        }
        return line.matches(".*(标准|等级|建议|分析报告|参考|风险因素|计算方法|训练会话|训练记录|综合评分|评分等级|总体强度).*")
                || line.matches("^(训练|风险|疲劳|强度|进度).*[:：].*$");
    }

    private static String explanationTerm(String title) {
        if (title == null) {
            return null;
        }
        String value = title.trim();
        for (String prefix : new String[] {"什么是", "什么叫", "何为"}) {
            if (value.startsWith(prefix)) {
                value = value.substring(prefix.length()).replaceAll("[？?：:]+$", "").trim();
                return value.isEmpty() ? null : value;
            }
        }
        return null;
    }

    private static String glossaryKey(String title) {
        if (title == null) {
            return null;
        }
        if (title.contains("疲劳")) {
            return "疲劳";
        }
        if (title.contains("风险") || title.contains("伤害")) {
            return "风险";
        }
        if (title.contains("强度") || title.contains("计算方法")) {
            return "强度";
        }
        return null;
    }

    /**
     * 解析节
     */
    private static List<Section> parseSections(String[] lines) {
        List<Section> sections = new ArrayList<>();
        Section currentSection = new Section();
        List<String> currentContentLines = new ArrayList<>();
        
        for (String line : lines) {
            // 先清理行中的无效字符
            line = cleanInvalidChars(line);
            
            // 检测框边界，跳过
            if (line.matches(".*[╔╗╚╝].*")) {
                continue;
            }
            
            // 跳过纯框字符行（分隔线）
            if (line.matches("^[╠╣║═│┌┐└┘─\\s]*$")) {
                // 如果遇到分隔线（╠╣），开始新节
                if (line.contains("╠") || line.contains("╣")) {
                    if (!currentContentLines.isEmpty()) {
                        currentSection.lines.add(String.join("\n", currentContentLines));
                        currentContentLines.clear();
                    }
                    if (!currentSection.isEmpty()) {
                        sections.add(currentSection);
                        currentSection = new Section();
                    }
                }
                continue;
            }
            
            // 移除框字符
            String cleanLine = line.replaceAll("[╔╗╚╝╠╣║═│┌┐└┘─]", "").trim();
            
            if (cleanLine.isEmpty()) {
                // 空行，如果有内容则保存
                if (!currentContentLines.isEmpty()) {
                    currentSection.lines.add(String.join("\n", currentContentLines));
                    currentContentLines.clear();
                }
                continue;
            }
            
            // 检测标题（包含特定关键词且较短）
            if (isTitleLine(cleanLine) && currentSection.title == null && currentContentLines.isEmpty()) {
                if (!currentSection.isEmpty()) {
                    sections.add(currentSection);
                    currentSection = new Section();
                }
                currentSection.title = cleanLine;
            } else {
                // 添加到当前内容
                currentContentLines.add(cleanLine);
            }
        }
        
        // 处理剩余内容
        if (!currentContentLines.isEmpty()) {
            currentSection.lines.add(String.join("\n", currentContentLines));
        }
        
        if (!currentSection.isEmpty()) {
            sections.add(currentSection);
        }
        
        return sections;
    }
    
    /**
     * 提取标题
     */
    private static String extractTitle(List<Section> sections) {
        if (sections.isEmpty()) return null;
        Section first = sections.get(0);
        if (first.title != null && first.title.length() < 50) {
            return first.title;
        }
        return null;
    }
    
    /**
     * 判断是否是标题行
     */
    private static boolean isTitleLine(String line) {
        // “训练总体疲劳: 1020 疲劳单位”这类指标行不是标题，即使包含“疲劳/强度”等关键词
        if (line.matches(".*[:：].*\\d.*") || line.matches(".*\\d.*[:：].*")) {
            return false;
        }
        String[] titleKeywords = {"报告", "分析", "评估", "评分", "建议", "风险", "疲劳", 
                                  "Report", "Analysis", "Assessment", "Score", "Suggestion", "小结", 
                                  "Risk", "Fatigue", "Progress", "进度", "强度", "Intensity",
                                  "计划", "Plan", "训练", "Training"};
        for (String keyword : titleKeywords) {
            if (line.contains(keyword) && line.length() < 60) {
                return true;
            }
        }
        return false;
    }
    
    /**
     * 将单行文本转换为HTML
     * @param line 文本行
     * @param isMultiLine 是否为多行文本
     */
    private static String convertLineToHtml(String line, boolean isMultiLine) {
        if (line == null || line.trim().isEmpty()) {
            return "<div class='divider'></div>";
        }
        
        line = line.trim();
        // 再次清理，确保没有无效字符
        line = cleanInvalidChars(line);
        String escaped = escapeHtml(line);
        
        // 如果是多行，将换行符转换为<br>
        if (isMultiLine) {
            escaped = escaped.replace("\n", "<br>");
        }
        
        // 检测分数行（包含 / 100）
        Pattern scorePattern = Pattern.compile("(.+?)\\s+(\\d+\\.?\\d*)\\s*/\\s*100");
        Matcher scoreMatcher = scorePattern.matcher(line);
        if (scoreMatcher.find()) {
            String label = scoreMatcher.group(1).trim();
            String value = scoreMatcher.group(2) + " / 100";
            return "<div class='metric-item'><span class='metric-label'>" + 
                   escapeHtml(cleanInvalidChars(label)) + "</span><span class='metric-value'>" + value + "</span></div>";
        }
        
        // 检测列表项
        if (line.matches("^[•\\-*→▶].*") || line.matches("^\\s+[•\\-*→▶].*")) {
            String content = line.replaceFirst("^[•\\-*→▶\\s]+", "").trim();
            if (!content.isEmpty()) {
                content = escapeHtml(cleanInvalidChars(content));
                if (isMultiLine) {
                    content = content.replace("\n", "<br>");
                }
                return "<div class='advice-item'>" + content + "</div>";
            }
        }
        
        // 检测警告/提示信息
        if (line.contains("⚠") || line.contains("⚠️") || line.contains("警告") || 
            line.contains("Warning") || line.contains("注意")) {
            return "<div class='warning'>" + escaped + "</div>";
        }
        
        if (line.contains("✓") || line.contains("✅") || line.contains("成功") || 
            line.contains("Success")) {
            return "<div class='success'>" + escaped + "</div>";
        }
        
        if (line.contains("ℹ") || line.contains("ℹ️") || line.contains("提示") || 
            line.contains("Info") || line.contains("💡")) {
            return "<div class='info'>" + escaped + "</div>";
        }
        
        // 普通文本行
        return "<div class='info-line'>" + escaped + "</div>";
    }
    
    /**
     * HTML转义
     */
    private static String escapeHtml(String text) {
        if (text == null) return "";
        // 先清理无效字符
        text = cleanInvalidChars(text);
        return text.replace("&", "&amp;")
                   .replace("<", "&lt;")
                   .replace(">", "&gt;")
                   .replace("\"", "&quot;")
                   .replace("'", "&#39;");
    }
    
    /**
     * 创建空HTML
     */
    private static String createEmptyHtml() {
        return """
            <!DOCTYPE html>
            <html>
            <head>
                <meta charset='UTF-8'>
                <style>
                    body {
                        font-family:'Microsoft YaHei UI','Segoe UI Variable','Segoe UI',sans-serif;
                        display: flex;
                        justify-content: center;
                        align-items: center;
                        height: 100vh;
                        background: linear-gradient(135deg, #f5f7fa 0%, #c3cfe2 100%);
                        color: #7f8c8d;
                    }
                </style>
            </head>
            <body>
                <div>暂无报告数据</div>
            </body>
            </html>
            """;
    }
    
    /**
     * 节数据类
     */
    private static class Section {
        String title;
        List<String> lines;
        
        Section() {
            this.title = null;
            this.lines = new ArrayList<>();
        }
        
        boolean isEmpty() {
            return (title == null || title.isEmpty()) && lines.isEmpty();
        }
    }
}