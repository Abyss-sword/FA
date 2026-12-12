package util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 报告文本 -> HTML 转换：结构、转义与空输入。 */
class ReportHtmlConverterTest {

    @Test
    void emptyReportStillProducesHtmlPage() {
        String html = ReportHtmlConverter.convertToHtml("");
        assertNotNull(html);
        assertTrue(html.contains("<html"));
        assertTrue(html.contains("</html>"));
    }

    @Test
    void nullReportIsHandled() {
        String html = ReportHtmlConverter.convertToHtml(null);
        assertNotNull(html);
        assertTrue(html.contains("<html"));
    }

    @Test
    void reportTextAppearsInHtml() {
        String html = ReportHtmlConverter.convertToHtml("训练分析报告\n深蹲 60kg x 8");
        assertTrue(html.contains("训练分析报告"));
        assertTrue(html.contains("深蹲 60kg x 8"));
    }

    @Test
    void htmlSpecialCharactersInBodyAreEscaped() {
        String html = ReportHtmlConverter.convertToHtml("标题\n<script>alert(1)</script>");
        assertFalse(html.contains("<script>alert"));
    }

    @Test
    void emojiAndReplacementCharsAreStripped() {
        String html = ReportHtmlConverter.convertToHtml("训练\uFFFD\uD83D\uDCAA完成");
        assertFalse(html.contains("\uFFFD"));
    }
}
