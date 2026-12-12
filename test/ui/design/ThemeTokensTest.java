package ui.design;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 设计 token 纯常量/样式文本断言（M1-01），不启动 JavaFX 工具包。
 *
 * <p>覆盖：间距/圆角/字号刻度有序且合法；语义色名完整唯一；styles_tokens.css 四套主题
 * 都定义了全部 token；token 取值与 styles_redesign.css 同主题 -theme-* 一致（防止调色板
 * 漂移）；关键文字/背景组合满足 WCAG AA 对比度（AGENT.md §0 禁止低对比度）。
 */
class ThemeTokensTest {

    private static final Pattern DECLARATION = Pattern.compile("(-[a-zA-Z0-9-]+)\\s*:\\s*([^;]+);");

    @Test
    void spacingScaleIsAscendingAndMultiplesOfFour() {
        double previous = 0;
        for (double value : ThemeTokens.Spacing.SCALE) {
            assertTrue(Double.isFinite(value), "间距必须是有限数值: " + value);
            assertTrue(value > previous, "间距刻度必须严格升序: " + value);
            assertEquals(0d, value % 4d, 1e-9, "间距必须是 4 的倍数: " + value);
            assertTrue(value >= 4d && value <= 32d, "间距应在 4..32 之间: " + value);
            previous = value;
        }
        assertEquals(6, ThemeTokens.Spacing.SCALE.length, "间距刻度应有 6 档（4/8/12/16/24/32）");
        assertEquals(ThemeTokens.Spacing.XXL, ThemeTokens.Spacing.SCALE[5], 1e-9);
    }

    @Test
    void radiusScaleIsAscendingAndWithinRange() {
        double previous = 0;
        for (double value : ThemeTokens.Radius.SCALE) {
            assertTrue(Double.isFinite(value) && value > previous, "圆角刻度必须严格升序: " + value);
            assertTrue(value >= 6d && value <= 16d, "圆角应在 6..16 之间: " + value);
            previous = value;
        }
        assertEquals(4, ThemeTokens.Radius.SCALE.length, "圆角刻度应有 4 档（6/8/12/16）");
    }

    @Test
    void fontSizeScaleIsDescendingAndWithinRange() {
        double previous = Double.MAX_VALUE;
        for (double value : ThemeTokens.FontSize.SCALE) {
            assertTrue(Double.isFinite(value) && value < previous, "字号刻度必须严格降序: " + value);
            assertTrue(value >= 12d && value <= 24d, "字号应在 12..24 之间: " + value);
            previous = value;
        }
        assertEquals(5, ThemeTokens.FontSize.SCALE.length, "字号刻度应有 5 档（24/20/16/14/12）");
        assertEquals(24d, ThemeTokens.FontSize.SCALE[0], 1e-9);
        assertEquals(12d, ThemeTokens.FontSize.SCALE[4], 1e-9);
    }

    @Test
    void colorTokensAreUniqueAndComplete() {
        List<String> all = ThemeTokens.Colors.ALL;
        Set<String> unique = new LinkedHashSet<>(all);
        assertEquals(all.size(), unique.size(), "语义色名不能重复");
        for (String token : all) {
            assertNotNull(token, "语义色名不能为 null");
            assertTrue(token.startsWith(ThemeTokens.CSS_TOKEN_PREFIX), "语义色名必须以 -fa- 开头: " + token);
            assertTrue(token.matches("-fa-[a-z0-9-]+"), "语义色名只能用小写字母/数字/短横线: " + token);
        }
        List<String> required = List.of(
                "bg", "surface", "surface-2", "text", "text-muted", "border",
                "primary", "on-primary", "info", "success", "warning", "danger", "focus");
        for (String name : required) {
            assertTrue(all.contains(ThemeTokens.CSS_TOKEN_PREFIX + name),
                    "缺少任务要求的语义 token: " + ThemeTokens.CSS_TOKEN_PREFIX + name);
        }
    }

    @Test
    void themeClassesCoverFourThemes() {
        assertEquals(4, ThemeTokens.THEME_CLASSES.size(), "必须覆盖四套主题");
        assertEquals("theme-cool", ThemeTokens.THEME_CLASSES.get(0));
        assertEquals("theme-warm", ThemeTokens.THEME_CLASSES.get(1));
        assertEquals("theme-day", ThemeTokens.THEME_CLASSES.get(2));
        assertEquals("theme-night", ThemeTokens.THEME_CLASSES.get(3));
    }

    @Test
    void tokenStylesheetDefinesAllTokensForAllFourThemes() throws IOException {
        String css = readCss("styles_tokens.css");
        for (String themeClass : ThemeTokens.THEME_CLASSES) {
            Map<String, String> declarations = declarationsOf(css, "." + themeClass);
            for (String token : ThemeTokens.Colors.ALL) {
                assertTrue(declarations.containsKey(token),
                        "styles_tokens.css 的 ." + themeClass + " 缺少 token " + token);
            }
        }
    }

    @Test
    void tokenStylesheetOnlyDefinesFaTokensAndNoBrowserVars() throws IOException {
        String css = readCss("styles_tokens.css");
        assertFalse(stripComments(css).contains("var("), "JavaFX 不支持浏览器 var()，token 必须用 looked-up colors");
        Matcher matcher = DECLARATION.matcher(stripComments(css));
        while (matcher.find()) {
            String property = matcher.group(1);
            assertTrue(property.startsWith(ThemeTokens.CSS_TOKEN_PREFIX),
                    "tokens 文件只应定义 -fa-* 属性，避免影响现有样式: " + property);
        }
    }

    @Test
    void tokenValuesKeepInSyncWithRedesignThemePalette() throws IOException {
        String tokensCss = readCss("styles_tokens.css");
        String redesignCss = readCss("styles_redesign.css");
        Map<String, String> mapping = themeMapping();
        assertEquals(ThemeTokens.Colors.ALL.size() - 1, mapping.size(),
                "除了派生的 -fa-danger-hover，所有 token 都应有对应的 -theme-* 映射");

        for (String themeClass : ThemeTokens.THEME_CLASSES) {
            Map<String, String> tokenValues = declarationsOf(tokensCss, "." + themeClass);
            Map<String, String> themeValues = declarationsOf(redesignCss, "." + themeClass);
            for (Map.Entry<String, String> entry : mapping.entrySet()) {
                String faToken = entry.getKey();
                String themeToken = entry.getValue();
                String actual = normalizeCssValue(tokenValues.get(faToken));
                String expected = normalizeCssValue(themeValues.get(themeToken));
                assertNotNull(actual, themeClass + " 缺少 " + faToken);
                assertNotNull(expected, "styles_redesign.css 的 " + themeClass + " 缺少 " + themeToken);
                assertEquals(expected, actual,
                        themeClass + " 的 " + faToken + " 应与 " + themeToken
                                + " 一致（改调色板时同步 styles_tokens.css）");
            }
        }
    }

    @Test
    void textContrastPassesWcagAaInAllFourThemes() throws IOException {
        String css = readCss("styles_tokens.css");
        for (String themeClass : ThemeTokens.THEME_CLASSES) {
            Map<String, String> tokens = declarationsOf(css, "." + themeClass);
            // 正文/次要文字在各种表面上（含错误条浅底）
            assertContrast(themeClass, tokens, "text", "bg", 4.5);
            assertContrast(themeClass, tokens, "text", "surface", 4.5);
            assertContrast(themeClass, tokens, "text", "surface-2", 4.5);
            assertContrast(themeClass, tokens, "text", "surface-input", 4.5);
            assertContrast(themeClass, tokens, "text", "danger-soft", 4.5);
            assertContrast(themeClass, tokens, "text-muted", "surface", 4.5);
            assertContrast(themeClass, tokens, "text-muted", "bg", 4.5);
            assertContrast(themeClass, tokens, "text-muted", "surface-2", 4.5);
            // 语义色上的文字（主按钮/危险按钮不能白底白字）
            assertContrast(themeClass, tokens, "on-primary", "primary", 4.5);
            assertContrast(themeClass, tokens, "on-danger", "danger", 4.5);
            assertContrast(themeClass, tokens, "on-danger", "danger-hover", 4.5);
            // 强调色文字/图标放在普通表面上
            assertContrast(themeClass, tokens, "primary", "surface", 4.5);
            assertContrast(themeClass, tokens, "danger", "surface", 4.5);
        }
    }

    private static Map<String, String> themeMapping() {
        Map<String, String> mapping = new LinkedHashMap<>();
        mapping.put(ThemeTokens.Colors.BG, "-theme-bg");
        mapping.put(ThemeTokens.Colors.SURFACE, "-theme-surface");
        mapping.put(ThemeTokens.Colors.SURFACE_2, "-theme-surface-2");
        mapping.put(ThemeTokens.Colors.SURFACE_INPUT, "-theme-input");
        mapping.put(ThemeTokens.Colors.TEXT, "-theme-text");
        mapping.put(ThemeTokens.Colors.TEXT_MUTED, "-theme-muted");
        mapping.put(ThemeTokens.Colors.TEXT_FAINT, "-theme-faint");
        mapping.put(ThemeTokens.Colors.BORDER, "-theme-border");
        mapping.put(ThemeTokens.Colors.PRIMARY, "-theme-accent");
        mapping.put(ThemeTokens.Colors.PRIMARY_HOVER, "-theme-accent-hover");
        mapping.put(ThemeTokens.Colors.PRIMARY_SOFT, "-theme-accent-soft");
        mapping.put(ThemeTokens.Colors.ON_PRIMARY, "-theme-accent-contrast");
        mapping.put(ThemeTokens.Colors.INFO, "-theme-info");
        mapping.put(ThemeTokens.Colors.SUCCESS, "-theme-success");
        mapping.put(ThemeTokens.Colors.WARNING, "-theme-warning");
        mapping.put(ThemeTokens.Colors.DANGER, "-theme-danger");
        mapping.put(ThemeTokens.Colors.DANGER_SOFT, "-theme-danger-soft");
        mapping.put(ThemeTokens.Colors.ON_DANGER, "-theme-accent-contrast");
        mapping.put(ThemeTokens.Colors.FOCUS, "-theme-accent");
        mapping.put(ThemeTokens.Colors.HOVER, "-theme-hover");
        mapping.put(ThemeTokens.Colors.SELECTED, "-theme-selected");
        mapping.put(ThemeTokens.Colors.TRACK, "-theme-track");
        mapping.put(ThemeTokens.Colors.SHADOW, "-theme-shadow");
        return mapping;
    }

    private static void assertContrast(String themeClass, Map<String, String> tokens,
            String foregroundToken, String backgroundToken, double minimum) {
        RGB foreground = parseColor(tokens.get("-fa-" + foregroundToken));
        RGB background = parseColor(tokens.get("-fa-" + backgroundToken));
        assertNotNull(foreground, themeClass + " 缺少 -fa-" + foregroundToken);
        assertNotNull(background, themeClass + " 缺少 -fa-" + backgroundToken);
        double ratio = contrast(foreground, background);
        assertTrue(ratio >= minimum, () -> String.format(Locale.ROOT,
                "%s 的 -fa-%s 与 -fa-%s 对比度 %.2f:1 < %.1f:1（禁止低对比度文字）",
                themeClass, foregroundToken, backgroundToken, ratio, minimum));
    }

    private static double contrast(RGB a, RGB b) {
        double la = relativeLuminance(a);
        double lb = relativeLuminance(b);
        double lighter = Math.max(la, lb);
        double darker = Math.min(la, lb);
        return (lighter + 0.05) / (darker + 0.05);
    }

    private static double relativeLuminance(RGB color) {
        return 0.2126 * channel(color.red()) + 0.7152 * channel(color.green()) + 0.0722 * channel(color.blue());
    }

    private static double channel(int value) {
        double normalized = value / 255.0;
        return normalized <= 0.03928 ? normalized / 12.92 : Math.pow((normalized + 0.055) / 1.055, 2.4);
    }

    private static RGB parseColor(String value) {
        String trimmed = normalizeCssValue(value);
        if (trimmed == null || !trimmed.startsWith("#") || trimmed.length() != 7) {
            return null;
        }
        try {
            int red = Integer.parseInt(trimmed.substring(1, 3), 16);
            int green = Integer.parseInt(trimmed.substring(3, 5), 16);
            int blue = Integer.parseInt(trimmed.substring(5, 7), 16);
            return new RGB(red, green, blue);
        } catch (NumberFormatException invalidHex) {
            return null;
        }
    }

    private static Map<String, String> declarationsOf(String css, String selector) {
        Matcher block = Pattern.compile(Pattern.quote(selector) + "\\s*\\{([^}]*)}")
                .matcher(stripComments(css));
        assertTrue(block.find(), "样式表中缺少主题块 " + selector);
        Map<String, String> declarations = new LinkedHashMap<>();
        Matcher declaration = DECLARATION.matcher(block.group(1));
        while (declaration.find()) {
            declarations.put(declaration.group(1), declaration.group(2).trim());
        }
        return declarations;
    }

    private static String normalizeCssValue(String value) {
        if (value == null) {
            return null;
        }
        return value.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }

    private static String stripComments(String css) {
        return css.replaceAll("(?s)/\\*.*?\\*/", "");
    }

    private static String readCss(String fileName) throws IOException {
        try (InputStream stream = ThemeTokensTest.class.getResourceAsStream("/ui/" + fileName)) {
            if (stream != null) {
                return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            }
        }
        Path file = Path.of("src", "ui", fileName);
        if (Files.isRegularFile(file)) {
            return Files.readString(file, StandardCharsets.UTF_8);
        }
        throw new AssertionError("找不到样式文件: " + fileName);
    }

    /** 极简 RGB 记录（避免在纯常量测试中依赖 JavaFX Color）。 */
    private record RGB(int red, int green, int blue) {
    }
}