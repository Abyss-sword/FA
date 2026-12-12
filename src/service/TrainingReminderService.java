package service;

import javafx.application.Platform;
import javafx.scene.control.Alert;
import model.TrainingPlan;
import model.TrainingSession;
import util.AppPreferences;
import util.LanguageManager;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * 训练提醒：超过设定天数没有训练时，在启动后弹一次提示（每天最多一次）。
 */
public final class TrainingReminderService {

    public static final String KEY_ENABLED = "reminder.enabled";
    public static final String KEY_INTERVAL_DAYS = "reminder.interval.days";
    public static final String KEY_LAST_SHOWN = "reminder.lastShown";
    public static final int DEFAULT_INTERVAL_DAYS = 7;

    private TrainingReminderService() {
    }

    public static boolean shouldRemind(TrainingPlan plan, LocalDate today, int intervalDays) {
        if (plan == null) {
            return false;
        }
        LocalDate latest = null;
        for (TrainingSession session : plan.getSessions()) {
            if (session == null || session.isEmpty()) {
                continue;
            }
            if (latest == null || session.getDate().isAfter(latest)) {
                latest = session.getDate();
            }
        }
        if (latest == null) {
            return false;
        }
        return ChronoUnit.DAYS.between(latest, today) >= Math.max(1, intervalDays);
    }

    /** 启动时调用：满足条件则弹窗一次。 */
    public static void maybeShowOnStartup(TrainingPlan plan, javafx.scene.Scene ownerScene) {
        if (!AppPreferences.getBoolean(KEY_ENABLED, true)) {
            return;
        }
        int interval = AppPreferences.getInt(KEY_INTERVAL_DAYS, DEFAULT_INTERVAL_DAYS);
        LocalDate today = LocalDate.now();
        if (!shouldRemind(plan, today, interval)) {
            return;
        }
        if (today.toString().equals(AppPreferences.getString(KEY_LAST_SHOWN, ""))) {
            return;
        }
        AppPreferences.setString(KEY_LAST_SHOWN, today.toString());
        LanguageManager lang = LanguageManager.getInstance();
        String title = lang.getString("reminder.title");
        String message = String.format(lang.getString("reminder.message"), interval);
        if (TrayService.isInstalled()) {
            TrayService.notifyMessage(title, message);
            return;
        }
        Platform.runLater(() -> {
            Alert alert = new Alert(Alert.AlertType.INFORMATION);
            ui.StyleSupport.applyAlertStyles(alert, ownerScene);
            alert.setTitle(title);
            alert.setHeaderText(lang.getString("reminder.header"));
            alert.setContentText(message);
            alert.showAndWait();
        });
    }
}
