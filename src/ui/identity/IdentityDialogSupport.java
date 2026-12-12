package ui.identity;

import javafx.application.Platform;
import javafx.event.ActionEvent;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.VBox;
import javafx.stage.Window;
import ui.StyleSupport;
import util.LanguageManager;

import java.text.MessageFormat;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;

/**
 * 本地模式/账号对话框的共用小工具：i18n、主题样式、owner、提示与时间格式化。
 *
 * <p>只服务 {@link WorkspaceLaunchDialog} 与 {@link AccountCenterDialog}；不承载业务逻辑。</p>
 */
final class IdentityDialogSupport {

    private IdentityDialogSupport() {
    }

    /** 当前语言的文案；缺键时返回键名（LanguageManager 的约定）。 */
    static String text(String key) {
        return LanguageManager.getInstance().getString(key);
    }

    /** 带 {0}/{1} 占位符的文案；格式非法时退回原始模板，避免界面抛异常。 */
    static String message(String key, Object... args) {
        String pattern = text(key);
        if (pattern == null || pattern.isEmpty()) {
            return pattern;
        }
        if (args == null || args.length == 0) {
            return pattern;
        }
        try {
            return MessageFormat.format(pattern, args);
        } catch (IllegalArgumentException invalidPattern) {
            return pattern;
        }
    }

    /** 统一套用对话框主题样式与 owner（owner 为空时仍能构造/显示）。 */
    static void prepare(Dialog<?> dialog, Window owner) {
        if (dialog == null) {
            return;
        }
        // 首启场景下 owner（主 Stage）可能尚未挂 Scene；此时不绑定 owner，
        // 否则 JavaFX HeavyweightDialog 在 updateStageBindings 里会 NPE。
        if (owner != null && owner.getScene() != null) {
            dialog.initOwner(owner);
        }
        StyleSupport.applyDialogStyles(dialog, owner == null ? null : owner.getScene());
    }

    /** 统一套用 Alert 主题样式与 owner。 */
    static void prepare(Alert alert, Window owner) {
        if (alert == null) {
            return;
        }
        if (owner != null && owner.getScene() != null) {
            alert.initOwner(owner);
        }
        StyleSupport.applyAlertStyles(alert, owner == null ? null : owner.getScene());
    }

    /** 错误提示（不可恢复的失败用模态框）。 */
    static void showError(Window owner, String titleKey, String messageKey, Object... args) {
        Alert alert = new Alert(Alert.AlertType.ERROR);
        prepare(alert, owner);
        alert.setTitle(text(titleKey));
        alert.setHeaderText(null);
        alert.setContentText(message(messageKey, args));
        alert.showAndWait();
    }

    /** 二次确认；返回 true 表示用户确认。 */
    static boolean confirm(Window owner, String titleKey, String messageKey, Object... args) {
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
        prepare(alert, owner);
        alert.setTitle(text(titleKey));
        alert.setHeaderText(null);
        alert.setContentText(message(messageKey, args));
        return alert.showAndWait().orElse(ButtonType.CANCEL) == ButtonType.OK;
    }

    /**
     * 输入一段名称。
     *
     * @param requiredErrorKey 非空时名称不能为空，校验失败就地显示该文案；为 null 时允许空串
     * @return 用户确认后的名称（已 trim）；取消返回 null
     */
    static String promptName(Window owner, String titleKey, String headerKey,
                             String initialValue, String requiredErrorKey) {
        LanguageManager languageManager = LanguageManager.getInstance();
        Dialog<String> dialog = new Dialog<>();
        prepare(dialog, owner);
        dialog.setTitle(languageManager.getString(titleKey));
        dialog.setHeaderText(languageManager.getString(headerKey));

        TextField field = new TextField(initialValue == null ? "" : initialValue);
        field.setId("identity-name-field");
        field.setPrefWidth(380);
        Label error = new Label();
        error.getStyleClass().add("field-error-text");
        error.setVisible(false);
        error.setManaged(false);
        error.setWrapText(true);

        VBox content = new VBox(8, field, error);
        content.setPadding(new Insets(14, 16, 10, 16));
        dialog.getDialogPane().setContent(content);

        ButtonType ok = new ButtonType(languageManager.getString("button.ok"),
                ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(ok, ButtonType.CANCEL);
        Button okButton = dialog.getDialogPane().lookupButton(ok) instanceof Button button
                ? button : null;
        if (okButton != null) {
            okButton.setMinWidth(90);
            okButton.addEventFilter(ActionEvent.ACTION, event -> {
                if (requiredErrorKey != null && field.getText() != null
                        && field.getText().isBlank()) {
                    error.setText(IdentityDialogSupport.text(requiredErrorKey));
                    error.setVisible(true);
                    error.setManaged(true);
                    field.getStyleClass().add("field-invalid");
                    event.consume();
                }
            });
        }
        field.textProperty().addListener((obs, oldText, newText) -> {
            error.setVisible(false);
            error.setManaged(false);
            field.getStyleClass().remove("field-invalid");
        });
        dialog.setResultConverter(button -> button == ok
                ? (field.getText() == null ? "" : field.getText().trim())
                : null);
        Platform.runLater(() -> {
            field.requestFocus();
            field.selectAll();
        });
        return dialog.showAndWait().orElse(null);
    }

    /** 把身份库里的 ISO 时间显示为当前语言的短日期时间；解析失败时原样返回。 */
    static String formatTimestamp(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        try {
            Instant instant = Instant.parse(value);
            return DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)
                    .withLocale(LanguageManager.getInstance().getCurrentLanguage().getLocale())
                    .format(instant.atZone(ZoneId.systemDefault()));
        } catch (RuntimeException unparsable) {
            return value;
        }
    }

    /** Toast 需要已显示的窗口；测试/未显示时静默跳过。 */
    static Scene sceneOf(javafx.scene.Node node) {
        return node == null ? null : node.getScene();
    }

    /** 给对话框内容按钮统一最小宽度（不少于 90px，长文案按首选宽度），避免被压成省略号。 */
    static Button actionButton(String key, String... styleClasses) {
        Button button = new Button(text(key));
        button.getStyleClass().addAll(styleClasses);
        button.setMinWidth(90);
        return button;
    }

}