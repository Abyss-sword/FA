package ui.design;

import java.util.List;

/**
 * FitnessAnalyzer 3.0 设计 token（M1-01）。
 *
 * <p>本类只放“只读常量 + 说明”，供 {@code ui.components} 下的组件和后续页面代码使用；
 * 真正的颜色定义在 {@code src/ui/styles_tokens.css}：用 JavaFX looked-up color
 * （{@code -fa-*}）按四套主题（theme-cool / theme-warm / theme-day / theme-night）映射。
 *
 * <p><b>约定</b>：
 * <ul>
 *   <li>Java 代码里不写死颜色值，也不写浏览器 CSS 变量（{@code var(...)} 在 JavaFX 中不支持）；
 *       需要颜色时给节点加 {@code fa-*} 样式类，由 CSS token 决定；</li>
 *   <li>布局数值（间距/圆角）优先用本类常量；字体字号以 CSS 为准，本类只做同一套刻度的说明；</li>
 *   <li>token 名与 {@link Colors#ALL} 一一对应，改动时同步 styles_tokens.css 与
 *       {@code test/ui/design/ThemeTokensTest}。</li>
 * </ul>
 *
 * <p>四套主题的根类由 {@code util.UIStyleManager} 挂在场景根节点上，
 * 对话框由 {@code ui.StyleSupport} 同步；token 只依赖这两个既有机制，不新增主题切换入口。
 */
public final class ThemeTokens {

    /** CSS looked-up color 的统一前缀。 */
    public static final String CSS_TOKEN_PREFIX = "-fa-";

    /** 四套主题的根节点样式类（与 UIStyleManager.UIStyle#getThemeClass 一致）。 */
    public static final List<String> THEME_CLASSES = List.of(
            "theme-cool", "theme-warm", "theme-day", "theme-night");

    private ThemeTokens() {
    }

    /**
     * 间距刻度（px）：4 的倍数，{@link #SCALE} 严格升序。
     *
     * <p>用途：卡片内边距、区块间距、按钮组间距。与 {@code styles_components.css} 中的
     * px 数值保持一致（CSS 不能引用 Java 常量）。
     */
    public static final class Spacing {
        /** 4px：图标与文字、紧凑间隙。 */
        public static final double XS = 4;
        /** 8px：按钮组、标签与说明。 */
        public static final double SM = 8;
        /** 12px：卡片内部行距。 */
        public static final double MD = 12;
        /** 16px：卡片内边距、组件间标准间距。 */
        public static final double LG = 16;
        /** 24px：页面区块间距。 */
        public static final double XL = 24;
        /** 32px：空状态/大区块留白。 */
        public static final double XXL = 32;

        /** 升序刻度：{@link #XS}、{@link #SM}、{@link #MD}、{@link #LG}、{@link #XL}、{@link #XXL}。 */
        public static final double[] SCALE = {XS, SM, MD, LG, XL, XXL};

        private Spacing() {
        }
    }

    /**
     * 圆角刻度（px）：{@link #SCALE} 严格升序。
     *
     * <p>小圆角用于输入框/按钮，大圆角用于卡片/对话框；CSS 侧在
     * {@code styles_components.css} 里按同样的刻度取值。
     */
    public static final class Radius {
        /** 6px：输入框、紧凑按钮。 */
        public static final double SM = 6;
        /** 8px：标准按钮、行内错误条。 */
        public static final double MD = 8;
        /** 12px：卡片、空状态。 */
        public static final double LG = 12;
        /** 16px：对话框、英雄区。 */
        public static final double XL = 16;

        /** 升序刻度：{@link #SM}、{@link #MD}、{@link #LG}、{@link #XL}。 */
        public static final double[] SCALE = {SM, MD, LG, XL};

        private Radius() {
        }
    }

    /**
     * 字号刻度（px）：{@link #SCALE} 严格降序（标题 → 正文 → 辅助说明）。
     *
     * <p>字号由 CSS 决定（{@code -fx-font-size}），本类只作为同一套刻度的文档化常量，
     * 便于测试和后续页面引用。
     */
    public static final class FontSize {
        /** 24px：页面主标题（PageHeader 标题）。 */
        public static final double DISPLAY = 24;
        /** 20px：区块大标题。 */
        public static final double HEADING = 20;
        /** 16px：卡片标题、空状态标题。 */
        public static final double SUBHEADING = 16;
        /** 14px：正文、描述。 */
        public static final double BODY = 14;
        /** 12px：标签、提示、辅助说明。 */
        public static final double CAPTION = 12;

        /** 13px：控件默认字号（按钮、表格、输入框沿用根节点字号），不属于文字层级刻度。 */
        public static final double CONTROL = 13;
        /** 32px：大号数字（休息倒计时、本周次数），只用于数字，不属于文字层级刻度。 */
        public static final double NUMERAL = 32;

        /** 降序刻度：{@link #DISPLAY}、{@link #HEADING}、{@link #SUBHEADING}、{@link #BODY}、{@link #CAPTION}。 */
        public static final double[] SCALE = {DISPLAY, HEADING, SUBHEADING, BODY, CAPTION};

        private FontSize() {
        }
    }

    /**
     * 语义颜色 token 名（CSS looked-up colors）。
     *
     * <p>每个常量即 CSS 里可直接使用的查找色名；四套主题都会定义全部 token。
     * 组件禁止写死颜色，只通过样式类引用这些 token。
     */
    public static final class Colors {
        /** 页面背景。 */
        public static final String BG = "-fa-bg";
        /** 卡片/面板等一级表面。 */
        public static final String SURFACE = "-fa-surface";
        /** 二级表面（表头、次级卡片）。 */
        public static final String SURFACE_2 = "-fa-surface-2";
        /** 输入框背景。 */
        public static final String SURFACE_INPUT = "-fa-surface-input";
        /** 主文字。 */
        public static final String TEXT = "-fa-text";
        /** 次要文字（说明、单位、标签）。 */
        public static final String TEXT_MUTED = "-fa-text-muted";
        /** 弱化文字（仅装饰/极次要信息，不用于正文）。 */
        public static final String TEXT_FAINT = "-fa-text-faint";
        /** 边框/分隔线。 */
        public static final String BORDER = "-fa-border";
        /** 主强调色（主按钮、链接、选中态）。 */
        public static final String PRIMARY = "-fa-primary";
        /** 主强调色 hover。 */
        public static final String PRIMARY_HOVER = "-fa-primary-hover";
        /** 主强调色浅底（选中背景）。 */
        public static final String PRIMARY_SOFT = "-fa-primary-soft";
        /** 主强调色上的文字（保证对比度）。 */
        public static final String ON_PRIMARY = "-fa-on-primary";
        /** 信息色。 */
        public static final String INFO = "-fa-info";
        /** 成功色。 */
        public static final String SUCCESS = "-fa-success";
        /** 警告色。 */
        public static final String WARNING = "-fa-warning";
        /** 危险/错误色。 */
        public static final String DANGER = "-fa-danger";
        /** 危险色 hover。 */
        public static final String DANGER_HOVER = "-fa-danger-hover";
        /** 危险色浅底（错误条背景）。 */
        public static final String DANGER_SOFT = "-fa-danger-soft";
        /** 危险色上的文字（保证对比度）。 */
        public static final String ON_DANGER = "-fa-on-danger";
        /** 焦点环颜色。 */
        public static final String FOCUS = "-fa-focus";
        /** hover 背景。 */
        public static final String HOVER = "-fa-hover";
        /** 选中背景。 */
        public static final String SELECTED = "-fa-selected";
        /** 进度条/滑轨底色。 */
        public static final String TRACK = "-fa-track";
        /** 阴影颜色（带 alpha，可用于 dropshadow）。 */
        public static final String SHADOW = "-fa-shadow";

        /** 全部 token 名，顺序与 styles_tokens.css 的语义分组一致。 */
        public static final List<String> ALL = List.of(
                BG, SURFACE, SURFACE_2, SURFACE_INPUT,
                TEXT, TEXT_MUTED, TEXT_FAINT, BORDER,
                PRIMARY, PRIMARY_HOVER, PRIMARY_SOFT, ON_PRIMARY,
                INFO, SUCCESS, WARNING,
                DANGER, DANGER_HOVER, DANGER_SOFT, ON_DANGER,
                FOCUS, HOVER, SELECTED, TRACK, SHADOW);

        private Colors() {
        }
    }
}