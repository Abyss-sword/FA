package ui;

import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import util.LanguageManager;

import java.util.Optional;

/**
 * 自定义动作输入对话框（从 MainView 抽出，供“动作管理”与其它入口复用）。
 *
 * <p>只负责收集动作名称/肌群/类型并返回 {@link Exercise}；是否加入计划由宿主决定。
 */
public final class CustomExerciseDialog {

    private final Scene ownerScene;
    private final AlertSink alertSink;
    private final LanguageManager languageManager = LanguageManager.getInstance();

    private CustomExerciseDialog(Scene ownerScene, AlertSink alertSink) {
        this.ownerScene = ownerScene;
        this.alertSink = alertSink;
    }

    /** 打开自定义动作对话框。 */
    public static Optional<Exercise> show(Scene ownerScene, AlertSink alertSink) {
        return new CustomExerciseDialog(ownerScene, alertSink).showDialog();
    }

    private Optional<Exercise> showDialog() {
        Dialog<Exercise> dialog = new Dialog<>();
        dialog.setTitle(languageManager.getString("dialog.custom.exercise.title"));
        dialog.setHeaderText(languageManager.getString("dialog.custom.exercise.header"));
        StyleSupport.applyDialogStyles(dialog, ownerScene);

        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(10);
        grid.setPadding(new Insets(20));

        TextField nameField = new TextField();
        nameField.setPromptText(languageManager.getString("exercise.name.prompt"));
        ComboBox<MuscleGroup> muscleGroupCombo = new ComboBox<>();
        muscleGroupCombo.setItems(javafx.collections.FXCollections.observableArrayList(MuscleGroup.values()));
        muscleGroupCombo.getSelectionModel().selectFirst();
        ComboBox<ExerciseType> exerciseTypeCombo = new ComboBox<>();
        exerciseTypeCombo.setItems(javafx.collections.FXCollections.observableArrayList(ExerciseType.values()));
        exerciseTypeCombo.getSelectionModel().selectFirst();

        int row = 0;
        grid.add(new Label(languageManager.getString("label.exercise.name")), 0, row);
        grid.add(nameField, 1, row++);
        grid.add(new Label(languageManager.getString("label.exercise.muscle")), 0, row);
        grid.add(muscleGroupCombo, 1, row++);
        grid.add(new Label(languageManager.getString("label.exercise.type")), 0, row);
        grid.add(exerciseTypeCombo, 1, row);

        dialog.getDialogPane().setContent(grid);
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);

        // 确保 ComboBox 正确初始化并聚焦名称输入
        Platform.runLater(nameField::requestFocus);

        dialog.setResultConverter(button -> {
            if (button != ButtonType.OK) {
                return null;
            }
            try {
                String name = nameField.getText().trim();
                if (name.isEmpty()) {
                    alertSink.show(Alert.AlertType.ERROR, "alert.title.error", "message.exercise.name.empty");
                    return null;
                }
                MuscleGroup muscleGroup = muscleGroupCombo.getValue();
                ExerciseType exerciseType = exerciseTypeCombo.getValue();
                if (muscleGroup == null || exerciseType == null) {
                    alertSink.show(Alert.AlertType.ERROR, "alert.title.error", "message.select.muscle.and.type");
                    return null;
                }
                Exercise newExercise = new Exercise(name, muscleGroup, exerciseType);
                alertSink.show(Alert.AlertType.INFORMATION, "alert.title.success",
                        "message.exercise.created", name);
                return newExercise;
            } catch (IllegalArgumentException ex) {
                alertSink.show(Alert.AlertType.ERROR, "alert.title.error",
                        "message.body.data.invalid.value", ex.getMessage());
                return null;
            }
        });
        return dialog.showAndWait();
    }
}
