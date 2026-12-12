package ui;

import javafx.scene.Scene;
import javafx.scene.control.Dialog;
import model.Exercise;
import service.ExerciseGuideLibrary;
import util.ExerciseDisplay;
import util.LanguageManager;

/**
 * 动作教学对话框：展示目标的肌群、协同肌群与纯文字动作要领。
 */
public final class ExerciseGuideDialog {

    private ExerciseGuideDialog() {
    }

    /** 打开某动作的教学对话框。 */
    public static void show(Scene ownerScene, Exercise exercise) {
        if (exercise == null) {
            return;
        }
        LanguageManager languageManager = LanguageManager.getInstance();
        Dialog<Void> dialog = new Dialog<>();
        dialog.setTitle(languageManager.getString("guide.dialog.title"));
        dialog.setHeaderText(ExerciseDisplay.name(exercise) + " · "
                + exercise.getMuscleGroup().getDescription() + " / "
                + exercise.getExerciseType().getDescription());
        StyleSupport.applyDialogStyles(dialog, ownerScene);

        RichTextPane content = new RichTextPane();
        content.setPrefHeight(430);
        content.setText(ExerciseGuideLibrary.toMarkdown(exercise));

        dialog.getDialogPane().setContent(content.getView());
        dialog.getDialogPane().getButtonTypes().add(DialogButtons.close());
        dialog.getDialogPane().setPrefWidth(640);
        dialog.getDialogPane().setPrefHeight(540);
        dialog.showAndWait();
    }
}
