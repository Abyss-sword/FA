package ui.anatomy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 人体肌群图的样式契约检查：本包只输出 CSS 类，不得写死颜色或内联样式。
 *
 * <p>真正的颜色由 lead 在 {@code styles_components.css} 用这些类定义；本测试扫描
 * {@code src/ui/anatomy} 源码与文件列表，防止后续提交把颜色/内联 style 混进来。
 */
class BodyMapStyleContractTest {

    private static final Pattern HEX_COLOR = Pattern.compile("#[0-9a-fA-F]{3,8}\\b");
    private static final Pattern COLOR_CLASS = Pattern.compile("\\bColor\\b");
    private static final Pattern RGB_FUNCTION = Pattern.compile("\\brgba?\\s*\\(");
    private static final Pattern INLINE_STYLE = Pattern.compile("\\bsetStyle\\s*\\(");
    private static final Pattern STYLE_PROPERTY = Pattern.compile("-fx-");
    private static final Pattern PAINT_IMPORT = Pattern.compile("javafx\\.scene\\.paint");

    @Test
    void sourceContainsNoHardcodedColorsOrInlineStyles() throws IOException {
        List<Path> sources = javaSources();
        assertFalse(sources.isEmpty(), "应能在 src/ui/anatomy 找到源码");
        for (Path source : sources) {
            String text = Files.readString(source, StandardCharsets.UTF_8);
            assertFalse(HEX_COLOR.matcher(text).find(), source + " 出现了十六进制颜色");
            assertFalse(RGB_FUNCTION.matcher(text).find(), source + " 出现了 rgb()/rgba() 颜色");
            assertFalse(INLINE_STYLE.matcher(text).find(), source + " 出现了内联 setStyle(...)");
            assertFalse(STYLE_PROPERTY.matcher(text).find(), source + " 出现了 -fx- 样式属性");
            assertFalse(PAINT_IMPORT.matcher(text).find(), source + " 直接依赖了 javafx.scene.paint 颜色");
            assertFalse(COLOR_CLASS.matcher(text).find(), source + " 出现了 Color 类引用");
        }
    }

    @Test
    void packageContainsNoStylesheet() throws IOException {
        try (Stream<Path> files = Files.list(Path.of("src", "ui", "anatomy"))) {
            List<String> css = new ArrayList<>();
            files.filter(path -> path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".css"))
                    .forEach(path -> css.add(path.toString()));
            assertTrue(css.isEmpty(), "本包不新增 CSS 文件，颜色样式由 lead 统一补: " + css);
        }
    }

    @Test
    void requiredStyleClassContractIsStable() throws IOException {
        assertEquals("body-map-view", BodyMuscleMapView.STYLE_CLASS);
        assertEquals("body-map-muscle", BodyMuscleMapView.MUSCLE_STYLE_CLASS);
        assertEquals("body-map-level-", BodyMuscleMapView.LEVEL_STYLE_PREFIX);
        assertEquals("body-map-planned", BodyMuscleMapView.PLANNED_STYLE_CLASS);
        assertEquals("body-map-planned-only", BodyMuscleMapView.PLANNED_ONLY_STYLE_CLASS);
        assertEquals("body-map-recent", BodyMuscleMapView.RECENT_STYLE_CLASS);
        assertEquals("body-map-target", BodyMuscleMapView.TARGET_STYLE_CLASS);
        assertEquals("body-map-selected", BodyMuscleMapView.SELECTED_STYLE_CLASS);
        // 视图使用的结构性样式类也必须是稳定契约（CSS 由 lead 补）。
        String viewSource = Files.readString(Path.of("src", "ui", "anatomy", "BodyMuscleMapView.java"),
                StandardCharsets.UTF_8);
        for (String required : List.of("body-map-level-0", "body-map-level-1", "body-map-level-2",
                "body-map-level-3", "body-map-level-4", "body-map-legend", "body-map-disclaimer",
                "body-map-data-source", "body-map-text-list", "body-map-caption", "body-map-canvas",
                "body-map-silhouette", "body-map-aux-item", "body-map-tooltip")) {
            assertTrue(viewSource.contains(required), "视图缺少样式类契约: " + required);
        }
    }

    private static List<Path> javaSources() throws IOException {
        List<Path> sources = new ArrayList<>();
        try (Stream<Path> files = Files.list(Path.of("src", "ui", "anatomy"))) {
            files.filter(path -> path.getFileName().toString().endsWith(".java"))
                    .sorted()
                    .forEach(sources::add);
        }
        return sources;
    }
}

