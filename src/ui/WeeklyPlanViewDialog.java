package ui;

import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Dialog;
import model.TrainingPlan;
import service.WeeklyPlanStore;
import util.LanguageManager;

import java.util.Optional;

/**
 * 周计划视图：查看最近一次生成/应用的周计划。
 */
public final class WeeklyPlanViewDialog {

    private WeeklyPlanViewDialog() {
    }

    public static void show(Scene ownerScene, TrainingPlan plan, AlertSink alertSink) {
        LanguageManager languageManager = LanguageManager.getInstance();
        Optional<String> text = WeeklyPlanStore.load(plan == null ? null : plan.getName());
        if (text.isEmpty() || text.get().isBlank()) {
            alertSink.show(Alert.AlertType.INFORMATION, "alert.title.info", "message.weekly.none");
            return;
        }
        Dialog<Void> dialog = new Dialog<>();
        dialog.setTitle(languageManager.getString("weekly.view.title"));
        dialog.setHeaderText(languageManager.getString("weekly.view.header"));
        StyleSupport.applyDialogStyles(dialog, ownerScene);
        RichTextPane pane = new RichTextPane();
        pane.setPrefHeight(420);
        pane.setText(text.get());
        dialog.getDialogPane().setContent(pane.getView());
        dialog.getDialogPane().getButtonTypes().add(DialogButtons.close());
        dialog.getDialogPane().setPrefWidth(760);
        dialog.getDialogPane().setPrefHeight(560);
        dialog.showAndWait();
    }
}
