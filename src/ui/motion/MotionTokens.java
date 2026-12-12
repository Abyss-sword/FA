package ui.motion;

import javafx.util.Duration;

/**
 * 3.2.1 动效 token：时长与位移统一在这里，页面/组件不得散落魔法数字。
 *
 * <p>所有动效都是解释性的：只表现状态变化，不决定业务是否成功。</p>
 */
public final class MotionTokens {

    /** 一级/二级页面切换。 */
    public static final Duration PAGE = Duration.millis(160);
    /** 详情面板打开/关闭。 */
    public static final Duration DETAIL = Duration.millis(220);
    /** 侧栏展开/收起。 */
    public static final Duration SIDEBAR = Duration.millis(200);
    /** 控件 hover/pressed 底色过渡。 */
    public static final Duration HOVER = Duration.millis(100);
    /** 弹窗淡入 + 轻微缩放。 */
    public static final Duration DIALOG = Duration.millis(180);
    /** 折叠区展开/收起。 */
    public static final Duration COLLAPSE = Duration.millis(180);
    /** 训练组完成反馈。 */
    public static final Duration SET_COMPLETE = Duration.millis(220);
    /** 指标/进度条更新。 */
    public static final Duration METRIC = Duration.millis(300);
    /** Toast 进出。 */
    public static final Duration TOAST = Duration.millis(180);
    /** AI 工具步骤/证据卡进入。 */
    public static final Duration TOOL_STEP = Duration.millis(180);

    public static final double PAGE_SHIFT = 6;
    public static final double DETAIL_SHIFT = 8;
    public static final double TOOL_SHIFT = 4;
    public static final double DIALOG_SCALE_FROM = 0.98;

    private MotionTokens() {
    }
}
