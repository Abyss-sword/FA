package ui.profile;

import application.profile.FitnessProfile;
import application.profile.FitnessProfileStore;
import intelligence.nutrition.ActivityLevel;
import intelligence.nutrition.MacroPreference;
import intelligence.nutrition.NutritionGoal;
import intelligence.nutrition.Sex;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;
import model.TrainingGoal;
import ui.StyleSupport;
import util.LanguageManager;

/** Fitness Profile/统一目标设置对话框：用户自愿填写，空字段保持未知，不做推断。 */
public final class FitnessProfileDialog {

    private FitnessProfileDialog() {
    }

    public static void show(Scene owner, Runnable onSaved) {
        LanguageManager language = LanguageManager.getInstance();
        FitnessProfile current = FitnessProfileStore.load();
        Dialog<Void> dialog = new Dialog<>();
        dialog.setTitle(language.getString("profile.dialog.title"));
        StyleSupport.applyDialogStyles(dialog, owner);

        TextField ageField = new TextField(current.nutrition().ageYears() == null ? ""
                : String.valueOf(current.nutrition().ageYears()));
        ageField.setPromptText(language.getString("profile.age.prompt"));
        TextField heightField = new TextField(current.nutrition().heightCm() == null ? ""
                : String.valueOf(current.nutrition().heightCm()));
        heightField.setPromptText(language.getString("profile.height.prompt"));
        ComboBox<Sex> sexBox = new ComboBox<>();
        sexBox.getItems().addAll(Sex.values());
        sexBox.setValue(current.nutrition().sex());
        ComboBox<NutritionGoal> goalBox = new ComboBox<>();
        goalBox.getItems().addAll(NutritionGoal.values());
        goalBox.setValue(current.nutrition().goal());
        ComboBox<ActivityLevel> activityBox = new ComboBox<>();
        activityBox.getItems().addAll(ActivityLevel.values());
        activityBox.setValue(current.nutrition().activityLevel());
        ComboBox<MacroPreference> macroBox = new ComboBox<>();
        macroBox.getItems().addAll(MacroPreference.values());
        macroBox.setValue(current.nutrition().macroPreference());
        ComboBox<TrainingGoal> trainingGoalBox = new ComboBox<>();
        trainingGoalBox.getItems().addAll(TrainingGoal.values());
        trainingGoalBox.setValue(current.trainingGoal());
        trainingGoalBox.setConverter(new StringConverter<>() {
            @Override public String toString(TrainingGoal goal) {
                return goal == null ? "" : language.getString("profile.trainingGoal." + goal.name());
            }
            @Override public TrainingGoal fromString(String text) { return null; }
        });
        ComboBox<String> experienceBox = new ComboBox<>();
        experienceBox.getItems().addAll(FitnessProfileStore.EXPERIENCE_BEGINNER,
                FitnessProfileStore.EXPERIENCE_INTERMEDIATE, FitnessProfileStore.EXPERIENCE_ADVANCED);
        experienceBox.setValue(current.experience());
        ComboBox<Integer> daysBox = new ComboBox<>();
        daysBox.getItems().addAll(2, 3, 4, 5, 6);
        daysBox.setValue(current.daysPerWeek());
        CheckBox pregnant = new CheckBox(language.getString("profile.flag.pregnant"));
        pregnant.setSelected(current.nutrition().pregnantOrBreastfeeding());
        CheckBox medical = new CheckBox(language.getString("profile.flag.medical"));
        medical.setSelected(current.nutrition().medicalCondition());
        CheckBox eating = new CheckBox(language.getString("profile.flag.eating"));
        eating.setSelected(current.nutrition().eatingDisorderRisk());

        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(8);
        grid.setPadding(new Insets(12));
        int row = 0;
        grid.add(new Label(language.getString("profile.age")), 0, row);
        grid.add(ageField, 1, row++);
        grid.add(new Label(language.getString("profile.sex")), 0, row);
        grid.add(sexBox, 1, row++);
        grid.add(new Label(language.getString("profile.height")), 0, row);
        grid.add(heightField, 1, row++);
        grid.add(new Label(language.getString("profile.goal")), 0, row);
        grid.add(goalBox, 1, row++);
        grid.add(new Label(language.getString("profile.activity")), 0, row);
        grid.add(activityBox, 1, row++);
        grid.add(new Label(language.getString("profile.macro")), 0, row);
        grid.add(macroBox, 1, row++);
        grid.add(new Label(language.getString("profile.trainingGoal")), 0, row);
        grid.add(trainingGoalBox, 1, row++);
        grid.add(new Label(language.getString("profile.experience")), 0, row);
        grid.add(experienceBox, 1, row++);
        grid.add(new Label(language.getString("profile.days")), 0, row);
        grid.add(daysBox, 1, row++);
        grid.add(pregnant, 1, row++);
        grid.add(medical, 1, row++);
        grid.add(eating, 1, row);
        Label note = new Label(language.getString("profile.note"));
        note.setWrapText(true);
        note.getStyleClass().add("label-info");
        dialog.getDialogPane().setContent(new VBox(8, grid, note));
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        dialog.setResultConverter(button -> {
            if (button != ButtonType.OK) {
                return null;
            }
            try {
                Integer age = ageField.getText().isBlank() ? null
                        : Integer.valueOf(ageField.getText().trim());
                Double height = heightField.getText().isBlank() ? null
                        : Double.valueOf(heightField.getText().trim());
                FitnessProfile profile = FitnessProfile.of(age, sexBox.getValue(), height,
                        goalBox.getValue(), activityBox.getValue(), macroBox.getValue(),
                        experienceBox.getValue(), daysBox.getValue(), pregnant.isSelected(),
                        medical.isSelected(), eating.isSelected(), trainingGoalBox.getValue());
                if (!FitnessProfileStore.save(profile)) {
                    throw new IllegalStateException(language.getString("profile.save.failed"));
                }
                if (onSaved != null) {
                    onSaved.run();
                }
                return null;
            } catch (RuntimeException failure) {
                Alert alert = new Alert(Alert.AlertType.ERROR);
                alert.setTitle(language.getString("profile.dialog.title"));
                alert.setHeaderText(language.getString("profile.invalid"));
                alert.setContentText(failure.getMessage());
                StyleSupport.applyAlertStyles(alert, owner);
                alert.showAndWait();
                throw new IllegalArgumentException("invalid profile");
            }
        });
        try {
            dialog.showAndWait();
        } catch (IllegalArgumentException ignored) {
            // 参数非法时已提示用户；不保存，用户可重新打开修正。
        }
    }
}