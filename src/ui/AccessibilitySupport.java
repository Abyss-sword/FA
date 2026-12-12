package ui;

import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.ButtonBase;
import javafx.scene.control.ComboBoxBase;
import javafx.scene.control.Control;
import javafx.scene.control.Labeled;
import javafx.scene.control.TextInputControl;
import javafx.scene.control.Tooltip;

import java.util.regex.Pattern;

/**
 * 无障碍增强（全局统一处理，避免每个控件重复写）：
 *
 * <ul>
 *   <li>所有带文字的控件补 {@code accessibleText}（去掉 emoji/符号，便于读屏）；</li>
 *   <li>仅图标按钮（文字去符号后为空）补 {@link Tooltip}，避免给有文字按钮加冗余悬浮提示；</li>
 *   <li>输入框/下拉框没有 accessibleText 时用 promptText 兜底。</li>
 * </ul>
 */
public final class AccessibilitySupport {

    /** 表情、符号、变体选择符、零宽连接符等对读屏无意义的字符。 */
    private static final Pattern SYMBOLS = Pattern.compile("[\\p{So}\\p{Sk}\\p{Mn}\\uFE0F\\u200D\\u20E3]");

    private AccessibilitySupport() {
    }

    /** 遍历接口根节点，为其中控件补齐无障碍信息。 */
    public static void enhance(Parent root) {
        if (root == null) {
            return;
        }
        walk(root, 0);
    }

    private static void walk(Node node, int depth) {
        if (node == null || depth > 80) {
            return;
        }
        enhanceNode(node);
        if (node instanceof Parent parent) {
            for (Node child : parent.getChildrenUnmodifiable()) {
                walk(child, depth + 1);
            }
        }
    }

    private static void enhanceNode(Node node) {
        if (node instanceof Labeled labeled) {
            String raw = labeled.getText() == null ? "" : labeled.getText();
            String clean = stripSymbols(raw);
            if (node instanceof Control control) {
                if (isBlank(control.getAccessibleText()) && !clean.isEmpty()) {
                    control.setAccessibleText(clean);
                }
            }
            // 只有纯图标按钮才加悬浮提示
            if (node instanceof ButtonBase button && button.getTooltip() == null
                    && clean.isEmpty() && !raw.isBlank()) {
                button.setTooltip(new Tooltip(raw.trim()));
            }
        }
        if (node instanceof TextInputControl textInput
                && isBlank(textInput.getAccessibleText())
                && !isBlank(textInput.getPromptText())) {
            textInput.setAccessibleText(stripSymbols(textInput.getPromptText()));
        }
        if (node instanceof ComboBoxBase<?> comboBox
                && isBlank(comboBox.getAccessibleText())
                && !isBlank(comboBox.getPromptText())) {
            comboBox.setAccessibleText(stripSymbols(comboBox.getPromptText()));
        }
    }

    private static boolean isBlank(String text) {
        return text == null || text.isBlank();
    }

    private static String stripSymbols(String text) {
        if (text == null) {
            return "";
        }
        return SYMBOLS.matcher(text).replaceAll("").replaceAll("\\s+", " ").trim();
    }
}
