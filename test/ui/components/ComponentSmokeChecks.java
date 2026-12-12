package ui.components;

import java.io.File;
import java.net.URL;

import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.DialogPane;
import java.util.List;

import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.paint.Paint;
import util.UIStyleManager;

/**
 * 六个基础组件的可复用冒烟断言（M1-02）。
 *
 * <p>不依赖 JUnit，供 {@link ComponentsSmokeTest}（当前 JVM，参考 MainViewSmokeTest 模式）
 * 与 {@link ComponentsSmokeMain}（当前 JVM 的工具包已被其它测试关闭时的独立 JVM 兜底）共用。
 * 必须在 JavaFX 应用线程调用。
 */
final class ComponentSmokeChecks {

    private static final String TOKENS_CSS = "styles_tokens.css";
    private static final String COMPONENTS_CSS = "styles_components.css";

    private ComponentSmokeChecks() {
    }

    /** 构造并断言全部组件；失败抛 {@link AssertionError}。 */
    static void runAll() {
        checkPageHeader();
        checkMetricCard();
        checkSectionHeader();
        checkEmptyState();
        checkInlineError();
        checkConfirmDialog();
        checkStyleManagerMountsDesignStylesheets();
        checkTokenStylesResolve();
    }

    private static void checkPageHeader() {
        PageHeader header = new PageHeader("页面标题", "页面副标题");
        check("页面标题".equals(header.getTitleText()), "PageHeader 标题文本不一致");
        check("页面副标题".equals(header.getSubtitleText()), "PageHeader 副标题文本不一致");
        check(header.getSubtitleLabel().isVisible(), "PageHeader 副标题应可见");
        Button action = new Button("操作");
        header.setActions(action);
        check(header.getActionsBox().getChildren().size() == 1, "PageHeader 右侧操作区应有 1 个节点");
        check(header.getActionsBox().isVisible(), "PageHeader 有操作时操作区应可见");
        header.setSubtitle(null);
        check(!header.getSubtitleLabel().isVisible() && !header.getSubtitleLabel().isManaged(),
                "PageHeader 副标题为空时应隐藏并释放布局");
        check(header.getStyleClass().contains("fa-page-header"), "PageHeader 缺少 fa-page-header 样式类");
    }

    private static void checkMetricCard() {
        MetricCard card = new MetricCard("本周训练量", "12 345", "kg", "较上周 +8%");
        check("本周训练量".equals(card.getLabelText()), "MetricCard 标签文本不一致");
        check("12 345".equals(card.getValueText()), "MetricCard 数值文本不一致");
        check("kg".equals(card.getUnitText()), "MetricCard 单位文本不一致");
        check("较上周 +8%".equals(card.getHintText()), "MetricCard 提示文本不一致");
        card.setAccent(MetricCard.Accent.DANGER);
        check(card.getAccent() == MetricCard.Accent.DANGER, "MetricCard 强调色未更新");
        check(card.getAccentBar().getStyleClass().contains("fa-metric-card-accent-danger"),
                "MetricCard 缺少危险色强调条样式类");
        card.setUnit(null);
        check(!card.getUnitLabel().isVisible() && !card.getUnitLabel().isManaged(),
                "MetricCard 单位为空时应隐藏并释放布局");
        check(card.getStyleClass().contains("fa-metric-card"), "MetricCard 缺少 fa-metric-card 样式类");
    }

    private static void checkSectionHeader() {
        Button action = new Button("查看全部");
        SectionHeader header = new SectionHeader("本周完成度", action);
        check("本周完成度".equals(header.getTitleText()), "SectionHeader 标题文本不一致");
        check(header.getActionsBox().getChildren().size() == 1, "SectionHeader 应有 1 个右侧操作");
        header.addAction(new Button("更多"));
        check(header.getActionsBox().getChildren().size() == 2, "SectionHeader 追加操作失败");
        check(header.getStyleClass().contains("fa-section-header"), "SectionHeader 缺少 fa-section-header 样式类");
    }

    private static void checkEmptyState() {
        Button action = new Button("建立计划");
        EmptyState empty = new EmptyState("还没有训练记录", "完成第一次训练后，这里会显示趋势。", action);
        check("还没有训练记录".equals(empty.getTitleText()), "EmptyState 标题文本不一致");
        check("完成第一次训练后，这里会显示趋势。".equals(empty.getDescriptionText()),
                "EmptyState 说明文本不一致");
        check(empty.getActionButton() == action, "EmptyState 操作按钮实例不一致");
        check(action.getMinWidth() >= 90, "EmptyState 操作按钮最小宽度应 >= 90，避免省略号");
        empty.setDescription(null);
        check(!empty.getDescriptionLabel().isVisible() && !empty.getDescriptionLabel().isManaged(),
                "EmptyState 说明为空时应隐藏并释放布局");
        check(empty.getStyleClass().contains("fa-empty-state"), "EmptyState 缺少 fa-empty-state 样式类");
    }

    private static void checkInlineError() {
        int[] retries = {0};
        InlineError error = new InlineError("保存失败，请重试", "重试", () -> retries[0]++);
        check("保存失败，请重试".equals(error.getMessageText()), "InlineError 文案不一致");
        check(error.getRetryButton().isVisible(), "InlineError 重试按钮应可见");
        check("重试".equals(error.getRetryButton().getText()), "InlineError 重试按钮文本不一致");
        error.getRetryButton().fire();
        check(retries[0] == 1, "InlineError 重试回调应执行 1 次，实际=" + retries[0]);
        error.clearRetryAction();
        check(!error.getRetryButton().isVisible() && !error.getRetryButton().isManaged(),
                "InlineError 清除重试后按钮应隐藏并释放布局");
        check(error.getStyleClass().contains("fa-inline-error"), "InlineError 缺少 fa-inline-error 样式类");
    }

    private static void checkConfirmDialog() {
        Dialog<Boolean> dialog = ConfirmDialog.create(null, "删除训练记录", "此操作不可撤销。", "删除", "取消", true);
        DialogPane pane = dialog.getDialogPane();
        check(pane.getStyleClass().contains("fa-confirm-dialog"), "ConfirmDialog 缺少 fa-confirm-dialog 样式类");
        check(pane.getStyleClass().contains("fa-confirm-danger"), "危险确认框缺少 fa-confirm-danger 样式类");
        check(pane.getButtonTypes().size() == 2, "ConfirmDialog 应有 2 个按钮");
        ButtonType confirmType = pane.getButtonTypes().get(1);
        ButtonType cancelType = pane.getButtonTypes().get(0);
        check("删除".equals(confirmType.getText()), "确认按钮文案应由调用方决定");
        check("取消".equals(cancelType.getText()), "取消按钮文案应由调用方决定");
        check(dialog.getResultConverter() != null, "ConfirmDialog 必须设置结果转换器");
        Node confirmNode = pane.lookupButton(confirmType);
        check(confirmNode instanceof Button, "找不到确认按钮节点");
        Button confirmButton = (Button) confirmNode;
        check(confirmButton.getStyleClass().contains("fa-button-danger"), "危险确认按钮缺少危险色样式类");
        check(confirmButton.isDefaultButton(), "确认按钮应为默认按钮（回车触发）");
        check(confirmButton.getMinWidth() >= 90, "确认按钮最小宽度应 >= 90");
        Node cancelNode = pane.lookupButton(cancelType);
        check(cancelNode instanceof Button && ((Button) cancelNode).isCancelButton(),
                "取消按钮应响应 ESC/取消");

        Dialog<Boolean> plain = ConfirmDialog.create(null, "提示", "正文", null, null);
        check(plain.getDialogPane().getButtonTypes().contains(ButtonType.OK),
                "按钮文案为空时应回退到标准 OK 按钮（由 DialogButtons 本地化）");
        check(plain.getDialogPane().getButtonTypes().contains(ButtonType.CANCEL),
                "按钮文案为空时应回退到标准 CANCEL 按钮（由 DialogButtons 本地化）");

        // 主场景尚未建立时，StyleSupport 的回退路径也应挂上 token/组件样式表
        check(plain.getDialogPane().getStylesheets().stream()
                .anyMatch(sheet -> sheet.contains(TOKENS_CSS)),
                "StyleSupport 回退路径未挂载 " + TOKENS_CSS);
        check(plain.getDialogPane().getStylesheets().stream()
                .anyMatch(sheet -> sheet.contains(COMPONENTS_CSS)),
                "StyleSupport 回退路径未挂载 " + COMPONENTS_CSS);
    }

    /** 真实加载 token/组件样式表，确认主题 token 能解析到组件节点上（无渲染断言）。 */
    private static void checkTokenStylesResolve() {
        URL tokens = resolveCss(TOKENS_CSS);
        URL components = resolveCss(COMPONENTS_CSS);
        check(tokens != null, "找不到 " + TOKENS_CSS + "（classpath 与 src/ui 回退均失败）");
        check(components != null, "找不到 " + COMPONENTS_CSS + "（classpath 与 src/ui 回退均失败）");

        PageHeader header = new PageHeader("标题", null);
        MetricCard card = new MetricCard("标签", "1");
        VBox root = new VBox(header, card);
        root.getStyleClass().add("theme-night");
        Scene scene = new Scene(root);
        scene.getStylesheets().add(tokens.toExternalForm());
        scene.getStylesheets().add(components.toExternalForm());
        root.applyCss();

        check(header.getTitleLabel().getTextFill() instanceof Color, "PageHeader 标题文字颜色未被 CSS 解析为颜色");
        Color titleFill = (Color) header.getTitleLabel().getTextFill();
        check(colorHex(titleFill).equals("#eef2f7"),
                "夜间主题 PageHeader 标题应使用 -fa-text=#eef2f7，实际=" + colorHex(titleFill));
        check(card.getBackground() != null && !card.getBackground().getFills().isEmpty(),
                "MetricCard 背景未被 CSS 解析");
        Paint fill = card.getBackground().getFills().get(0).getFill();
        check(fill instanceof Color, "MetricCard 背景不是纯色");
        check(colorHex((Color) fill).equals("#1a2027"),
                "夜间主题 MetricCard 背景应使用 -fa-surface=#1a2027，实际=" + fill);
    }

    /** 验证 UIStyleManager 在真实 JavaFX 场景上按顺序挂载 token/组件样式表，且切换主题后保持。 */
    private static void checkStyleManagerMountsDesignStylesheets() {
        UIStyleManager manager = UIStyleManager.getInstance();
        UIStyleManager.UIStyle original = manager.getCurrentStyle();
        UIStyleManager.UIStyle alternate = original == UIStyleManager.UIStyle.COOL_TONE
                ? UIStyleManager.UIStyle.NIGHT_MODE
                : UIStyleManager.UIStyle.COOL_TONE;
        try {
            StackPane root = new StackPane();
            Scene scene = new Scene(root, 320, 200);
            manager.setMainScene(scene);
            assertDesignStylesheetsMounted(scene.getStylesheets(), "setMainScene");
            check(root.getStyleClass().contains(original.getThemeClass()),
                    "场景根节点应挂当前主题类 " + original.getThemeClass());

            manager.setCurrentStyle(alternate);
            assertDesignStylesheetsMounted(scene.getStylesheets(), "切换主题后");
            check(root.getStyleClass().contains(alternate.getThemeClass()),
                    "切换主题后根节点应挂 " + alternate.getThemeClass());
        } finally {
            manager.setCurrentStyle(original);
        }
    }

    private static void assertDesignStylesheetsMounted(List<String> stylesheets, String phase) {
        int redesign = indexOfStylesheet(stylesheets, "styles_redesign.css");
        int tokens = indexOfStylesheet(stylesheets, TOKENS_CSS);
        int components = indexOfStylesheet(stylesheets, COMPONENTS_CSS);
        check(tokens >= 0, phase + " 未挂载 " + TOKENS_CSS);
        check(components >= 0, phase + " 未挂载 " + COMPONENTS_CSS);
        check(redesign >= 0, phase + " 未挂载 styles_redesign.css");
        check(redesign < tokens && tokens < components,
                phase + " 样式表顺序错误：应为 redesign < tokens < components，实际 redesign="
                        + redesign + " tokens=" + tokens + " components=" + components);
    }

    private static int indexOfStylesheet(List<String> stylesheets, String fileName) {
        for (int i = 0; i < stylesheets.size(); i++) {
            if (stylesheets.get(i).contains(fileName)) {
                return i;
            }
        }
        return -1;
    }

    private static String colorHex(Color color) {
        return String.format("#%02x%02x%02x",
                Math.round(color.getRed() * 255),
                Math.round(color.getGreen() * 255),
                Math.round(color.getBlue() * 255));
    }

    private static URL resolveCss(String fileName) {
        URL url = ComponentSmokeChecks.class.getResource("/ui/" + fileName);
        if (url != null) {
            return url;
        }
        File file = new File("src/ui/" + fileName);
        if (file.isFile()) {
            try {
                return file.toURI().toURL();
            } catch (Exception ignored) {
                return null;
            }
        }
        return null;
    }

    static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}