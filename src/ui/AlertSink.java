package ui;

import javafx.scene.control.Alert;

/**
 * 统一弹窗回调，便于把 UI 组件（如表格视图）从 MainView 中解耦。
 */
@FunctionalInterface
public interface AlertSink {
    /**
     * 显示一个本地化提示框。
     *
     * @param type 弹窗类型
     * @param titleKey 标题的 i18n key
     * @param messageKey 内容的 i18n key
     * @param args 内容参数（{0}、{1} ... 替换）
     */
    void show(Alert.AlertType type, String titleKey, String messageKey, Object... args);
}
