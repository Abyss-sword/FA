package ui.planning;

import application.DomainError;
import application.planning.CycleService;
import intelligence.ProgressionRule;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DatePicker;
import javafx.scene.control.Dialog;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import model.TrainingPlan;
import ui.AlertSink;
import ui.StyleSupport;
import util.LanguageManager;

import java.text.MessageFormat;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.List;

/**
 * M2 周期计划对话框（TR-01 用户入口）：生成多周具体日期、先预览冲突再确认写入。
 *
 * <p>生成只写未来的 planned_workout 快照与 cycle，不改历史训练；进阶策略仅作为处方元数据，
 * 实际应用仍由教练页建议 + 提案确认闭环完成（不自动改计划）。
 */
public final class CyclePlanDialog {

    private static final LanguageManager LANGUAGE = LanguageManager.getInstance();

    private CyclePlanDialog() {
    }

    /** 打开对话框；成功后由调用方刷新日程。 */
    public static void show(Scene ownerScene, TrainingPlan plan, AlertSink alertSink) {
        if (plan == null || plan.getExercises() == null || plan.getExercises().isEmpty()) {
            alertSink.show(javafx.scene.control.Alert.AlertType.WARNING, "alert.title.warning",
                    "cycle.error.no.plan");
            return;
        }
        Dialog<Void> dialog = new Dialog<>();
        dialog.setTitle(text("cycle.dialog.title"));
        StyleSupport.applyDialogStyles(dialog, ownerScene);

        TextField nameField = new TextField(plan.getName() + "-周期");
        ComboBox<Integer> weeksBox = new ComboBox<>();
        weeksBox.getItems().addAll(4, 8, 12);
        weeksBox.setValue(8);
        ComboBox<Integer> daysBox = new ComboBox<>();
        daysBox.getItems().addAll(2, 3, 4, 5, 6);
        daysBox.setValue(3);
        DatePicker startPicker = new DatePicker(nextMonday(LocalDate.now()));
        TextField focusField = new TextField();
        focusField.setPromptText(text("cycle.field.focus.prompt"));
        ComboBox<ProgressionRule> ruleBox = new ComboBox<>();
        ruleBox.getItems().addAll(ProgressionRule.values());
        ruleBox.setValue(ProgressionRule.DOUBLE_PROGRESSION);

        GridPane form = new GridPane();
        form.setHgap(10);
        form.setVgap(8);
        form.addRow(0, new Label(text("cycle.field.name")), nameField);
        form.addRow(1, new Label(text("cycle.field.weeks")), weeksBox);
        form.addRow(2, new Label(text("cycle.field.days")), daysBox);
        form.addRow(3, new Label(text("cycle.field.start")), startPicker);
        form.addRow(4, new Label(text("cycle.field.focus")), focusField);
        form.addRow(5, new Label(text("cycle.field.rule")), ruleBox);

        TextArea preview = new TextArea(text("cycle.preview.empty"));
        preview.setEditable(false);
        preview.setWrapText(true);
        preview.setPrefRowCount(8);
        VBox.setVgrow(preview, Priority.ALWAYS);

        CycleService service = new CycleService();
        Runnable previewAction = () -> {
            try {
                CycleService.CycleDraft draft = buildDraft(service, plan, nameField, weeksBox,
                        daysBox, startPicker, focusField, ruleBox);
                List<CycleService.ScheduleConflict> conflicts = service.previewConflicts(draft);
                if (conflicts.isEmpty()) {
                    LocalDate first = draft.workouts().isEmpty() ? null
                            : draft.workouts().get(0).date();
                    LocalDate last = draft.workouts().isEmpty() ? null
                            : draft.workouts().get(draft.workouts().size() - 1).date();
                    preview.setText(format("cycle.preview.ok", draft.workouts().size(),
                            first, last));
                } else {
                    StringBuilder sb = new StringBuilder(
                            format("cycle.preview.conflicts", conflicts.size()));
                    for (CycleService.ScheduleConflict conflict : conflicts) {
                        sb.append('\n').append(conflict.date() == null ? "" : conflict.date() + " ")
                                .append(conflict.message());
                    }
                    preview.setText(sb.toString());
                }
            } catch (DomainError error) {
                preview.setText(error.getMessage());
            }
        };

        ButtonType previewType = new ButtonType(text("cycle.button.preview"),
                ButtonBar.ButtonData.LEFT);
        ButtonType applyType = new ButtonType(text("cycle.button.apply"),
                ButtonBar.ButtonData.OK_DONE);
        ButtonType closeType = new ButtonType(text("cycle.button.close"),
                ButtonBar.ButtonData.CANCEL_CLOSE);
        DialogPane pane = dialog.getDialogPane();
        pane.getButtonTypes().addAll(previewType, applyType, closeType);
        pane.setContent(new VBox(10, form, preview));
        pane.setPadding(new Insets(12));

        Button previewButton = (Button) pane.lookupButton(previewType);
        previewButton.setOnAction(event -> previewAction.run());
        Button applyButton = (Button) pane.lookupButton(applyType);
        applyButton.setOnAction(event -> {
            try {
                CycleService.CycleDraft draft = buildDraft(service, plan, nameField, weeksBox,
                        daysBox, startPicker, focusField, ruleBox);
                List<CycleService.ScheduleConflict> conflicts = service.previewConflicts(draft);
                if (!conflicts.isEmpty()) {
                    previewAction.run();
                    alertSink.show(javafx.scene.control.Alert.AlertType.WARNING,
                            "alert.title.warning", "cycle.warning.conflicts");
                    return;
                }
                var cycle = service.applyCycle(draft);
                alertSink.show(javafx.scene.control.Alert.AlertType.INFORMATION,
                        "alert.title.success", "cycle.apply.success", cycle.name(),
                        draft.workouts().size());
                dialog.setResult(null);
                dialog.close();
            } catch (DomainError error) {
                alertSink.show(javafx.scene.control.Alert.AlertType.ERROR, "alert.title.error",
                        "message.cycle.plan.failed", error.getMessage());
            }
        });
        dialog.showAndWait();
    }

    private static CycleService.CycleDraft buildDraft(CycleService service, TrainingPlan plan,
            TextField nameField, ComboBox<Integer> weeksBox, ComboBox<Integer> daysBox,
            DatePicker startPicker, TextField focusField, ComboBox<ProgressionRule> ruleBox) {
        int weeks = weeksBox.getValue() == null ? 8 : weeksBox.getValue();
        int days = daysBox.getValue() == null ? 3 : daysBox.getValue();
        LocalDate start = startPicker.getValue() == null ? LocalDate.now() : startPicker.getValue();
        String name = nameField.getText() == null || nameField.getText().isBlank()
                ? plan.getName() : nameField.getText().trim();
        ProgressionRule rule = ruleBox.getValue() == null
                ? ProgressionRule.DOUBLE_PROGRESSION : ruleBox.getValue();
        return service.draft(plan, name, weeks, start, days, focusField.getText(), rule);
    }

    private static LocalDate nextMonday(LocalDate today) {
        return today.getDayOfWeek() == DayOfWeek.MONDAY ? today
                : today.with(TemporalAdjusters.next(DayOfWeek.MONDAY));
    }

    private static String text(String key) {
        return LANGUAGE.getString(key);
    }

    private static String format(String key, Object... args) {
        return MessageFormat.format(text(key), args);
    }
}