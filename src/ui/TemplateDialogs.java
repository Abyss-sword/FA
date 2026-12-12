package ui;

import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Window;
import model.Exercise;
import model.TrainingPlan;
import model.TrainingPlanTemplate;
import service.TemplateManager;
import storage.DatabaseTrainingPlanStorage;
import util.LanguageManager;

import java.util.function.Supplier;

/**
 * 训练模板相关对话框（从 MainView 抽出）。
 *
 * <p>包含：从模板创建计划、自定义模板的新增/编辑/查看/删除、模板应用（写数据库/文件并刷新）。
 */
public final class TemplateDialogs {

    private final LanguageManager languageManager = LanguageManager.getInstance();
    private final Scene ownerScene;
    private final TrainingPlan plan;
    private final TemplateManager templateManager;
    private final DatabaseTrainingPlanStorage databaseStorage;
    private final AlertSink alertSink;
    private final Runnable onApplied;
    private final Supplier<Exercise> customExerciseSupplier;

    private TemplateDialogs(Scene ownerScene, TrainingPlan plan, TemplateManager templateManager,
                            DatabaseTrainingPlanStorage databaseStorage,
                            AlertSink alertSink, Runnable onApplied, Supplier<Exercise> customExerciseSupplier) {
        this.ownerScene = ownerScene;
        this.plan = plan;
        this.templateManager = templateManager;
        this.databaseStorage = databaseStorage;
        this.alertSink = alertSink;
        this.onApplied = onApplied;
        this.customExerciseSupplier = customExerciseSupplier;
    }

    /** 打开“从模板创建训练计划”对话框。 */
    public static void showCreatePlanFromTemplate(Scene ownerScene, TrainingPlan plan,
                                                  TemplateManager templateManager,
                                                  DatabaseTrainingPlanStorage databaseStorage,
                                                  AlertSink alertSink, Runnable onApplied,
                                                  Supplier<Exercise> customExerciseSupplier) {
        new TemplateDialogs(ownerScene, plan, templateManager, databaseStorage,
                alertSink, onApplied, customExerciseSupplier).showCreatePlanDialog();
    }

    private void showCreatePlanDialog() {
        try {
            Dialog<TrainingPlanTemplate> dialog = new Dialog<>();
            dialog.setTitle(languageManager.getString("dialog.template.title"));
            dialog.setHeaderText(languageManager.getString("dialog.template.header"));
            StyleSupport.applyDialogStyles(dialog, ownerScene);

            VBox content = new VBox(15);
            content.setPadding(new Insets(20));

            Label presetLabel = new Label(languageManager.getString("template.category.preset"));
            presetLabel.getStyleClass().add("label-subtitle");
            ListView<TrainingPlanTemplate> presetList = new ListView<>();
            presetList.setItems(FXCollections.observableArrayList(templateManager.getPresetTemplates()));
            presetList.setPrefHeight(150);
            presetList.setCellFactory(lv -> templateCell());

            Label customLabel = new Label(languageManager.getString("template.category.custom"));
            customLabel.getStyleClass().add("label-subtitle");
            ListView<TrainingPlanTemplate> customList = new ListView<>();
            customList.setItems(FXCollections.observableArrayList(templateManager.getCustomTemplates()));
            customList.setPrefHeight(150);
            customList.setCellFactory(lv -> templateCell());

            HBox customTemplateButtons = new HBox(10);
            Button btnCreateTemplate = new Button(languageManager.getString("button.save.template"));
            btnCreateTemplate.getStyleClass().addAll("modern-button", "button-success");
            btnCreateTemplate.setOnAction(e -> {
                Window ownerWindow = dialog.getDialogPane().getScene().getWindow();
                createCustomTemplate(ownerWindow);
                customList.setItems(FXCollections.observableArrayList(templateManager.getCustomTemplates()));
            });
            Button btnEditTemplate = new Button(languageManager.getString("button.edit.template"));
            btnEditTemplate.getStyleClass().addAll("modern-button", "button-primary");
            btnEditTemplate.setOnAction(e -> {
                TrainingPlanTemplate selected = customList.getSelectionModel().getSelectedItem();
                if (selected != null) {
                    Window ownerWindow = dialog.getDialogPane().getScene().getWindow();
                    editCustomTemplate(selected, ownerWindow);
                    customList.setItems(FXCollections.observableArrayList(templateManager.getCustomTemplates()));
                } else {
                    alertSink.show(Alert.AlertType.WARNING, "alert.title.warning", "message.select.template.first");
                }
            });
            Button btnViewTemplate = new Button(languageManager.getString("button.view.template"));
            btnViewTemplate.getStyleClass().addAll("modern-button", "button-purple");
            btnViewTemplate.setOnAction(e -> {
                TrainingPlanTemplate selected = presetList.getSelectionModel().getSelectedItem();
                if (selected == null) {
                    selected = customList.getSelectionModel().getSelectedItem();
                }
                if (selected != null) {
                    viewTemplateContent(selected);
                } else {
                    alertSink.show(Alert.AlertType.WARNING, "alert.title.warning", "message.select.template");
                }
            });
            Button btnDeleteTemplate = new Button(languageManager.getString("button.delete.template"));
            btnDeleteTemplate.getStyleClass().addAll("modern-button", "button-danger");
            btnDeleteTemplate.setOnAction(e -> {
                TrainingPlanTemplate selected = customList.getSelectionModel().getSelectedItem();
                if (selected != null) {
                    deleteCustomTemplate(selected.getName());
                    customList.setItems(FXCollections.observableArrayList(templateManager.getCustomTemplates()));
                } else {
                    alertSink.show(Alert.AlertType.WARNING, "alert.title.warning", "message.select.template.first");
                }
            });
            customTemplateButtons.getChildren().addAll(btnCreateTemplate, btnEditTemplate, btnViewTemplate, btnDeleteTemplate);

            Label descriptionLabel = new Label();
            descriptionLabel.setWrapText(true);
            descriptionLabel.setPrefHeight(60);
            descriptionLabel.getStyleClass().add("label-info");

            presetList.getSelectionModel().selectedItemProperty().addListener((obs, oldVal, newVal) -> {
                if (newVal != null) {
                    descriptionLabel.setText(newVal.getDescription());
                }
            });
            customList.getSelectionModel().selectedItemProperty().addListener((obs, oldVal, newVal) -> {
                if (newVal != null) {
                    descriptionLabel.setText(newVal.getDescription());
                    presetList.getSelectionModel().clearSelection();
                }
            });
            presetList.getSelectionModel().selectedItemProperty().addListener((obs, oldVal, newVal) -> {
                if (newVal != null) {
                    customList.getSelectionModel().clearSelection();
                }
            });

            GridPane nameGrid = new GridPane();
            nameGrid.setHgap(10);
            nameGrid.setVgap(10);
            TextField planNameField = new TextField();
            planNameField.setPromptText(languageManager.getString("label.plan.name"));
            nameGrid.add(new Label(languageManager.getString("label.plan.name")), 0, 0);
            nameGrid.add(planNameField, 1, 0);

            content.getChildren().addAll(presetLabel, presetList, customLabel, customList,
                    customTemplateButtons, descriptionLabel, nameGrid);
            dialog.getDialogPane().setContent(content);
            dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
            dialog.getDialogPane().setPrefWidth(500);

            dialog.setResultConverter(button -> {
                if (button != ButtonType.OK) {
                    return null;
                }
                TrainingPlanTemplate selectedTemplate = presetList.getSelectionModel().getSelectedItem();
                if (selectedTemplate == null) {
                    selectedTemplate = customList.getSelectionModel().getSelectedItem();
                }
                if (selectedTemplate == null) {
                    alertSink.show(Alert.AlertType.WARNING, "alert.title.warning", "message.select.template");
                    return null;
                }
                String planName = planNameField.getText();
                if (planName == null || planName.trim().isEmpty()) {
                    alertSink.show(Alert.AlertType.WARNING, "alert.title.warning", "message.plan.name.empty");
                    return null;
                }
                return selectedTemplate;
            });

            dialog.showAndWait().ifPresent(template -> {
                if (template != null) {
                    applyTemplateToPlan(template, planNameField.getText().trim());
                }
            });
        } catch (Exception ex) {
            alertSink.show(Alert.AlertType.ERROR, "alert.title.error", "message.template.load.failed", ex.getMessage());
        }
    }

    private ListCell<TrainingPlanTemplate> templateCell() {
        return new ListCell<>() {
            @Override
            protected void updateItem(TrainingPlanTemplate item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                } else {
                    setText(item.getName() + " (" + item.getExercises().size() + " "
                            + languageManager.getString("template.exercises.count") + ")");
                }
            }
        };
    }

    /** 应用模板到当前计划（必要时确认覆盖）。 */
    private void applyTemplateToPlan(TrainingPlanTemplate template, String planName) {
        try {
            if (databaseStorage.planExists(planName)) {
                Alert confirmAlert = new Alert(Alert.AlertType.CONFIRMATION);
                StyleSupport.applyAlertStyles(confirmAlert, ownerScene);
                confirmAlert.setTitle(languageManager.getString("dialog.confirm.overwrite.title"));
                confirmAlert.setHeaderText(null);
                confirmAlert.setContentText(languageManager.getString("message.confirm.overwrite").replace("{0}", planName));
                confirmAlert.showAndWait().ifPresent(response -> {
                    if (response == ButtonType.OK) {
                        performTemplateApply(template, planName);
                    }
                });
            } else {
                performTemplateApply(template, planName);
            }
        } catch (Exception ex) {
            alertSink.show(Alert.AlertType.ERROR, "alert.title.error", "message.template.apply.failed", ex.getMessage());
        }
    }

    /** 执行模板应用：替换当前计划内容并持久化。 */
    private void performTemplateApply(TrainingPlanTemplate template, String planName) {
        try {
            TrainingPlan newPlan = template.createPlan(planName);
            plan.clearSessions();
            plan.clearExercises();
            for (Exercise exercise : newPlan.getExercises()) {
                plan.addExercise(exercise);
            }
            String description = template.getDescription();
            int planId = databaseStorage.savePlan(planName, description);
            databaseStorage.savePlanDefinition(plan);
            if (planId <= 0) {
                util.AppLog.warn("训练计划保存到数据库失败：" + planName);
            }
            onApplied.run();
            alertSink.show(Alert.AlertType.INFORMATION, "alert.title.success",
                    "message.plan.created.from.template", planName);
        } catch (Exception ex) {
            alertSink.show(Alert.AlertType.ERROR, "alert.title.error", "message.template.apply.failed", ex.getMessage());
        }
    }

    /** 创建自定义模板（基于当前计划的动作列表，可增删）。 */
    private void createCustomTemplate(Window ownerWindow) {
        if (plan.getExercises().isEmpty()) {
            alertSink.show(Alert.AlertType.WARNING, "alert.title.warning", "message.template.no.exercises");
            return;
        }
        Dialog<TrainingPlanTemplate> dialog = new Dialog<>();
        dialog.setTitle(languageManager.getString("dialog.create.template.title"));
        dialog.setHeaderText(languageManager.getString("dialog.create.template.header"));
        if (ownerWindow != null) {
        }
        StyleSupport.applyDialogStyles(dialog, ownerScene);

        VBox content = new VBox(15);
        content.setPadding(new Insets(20));
        GridPane nameGrid = new GridPane();
        nameGrid.setHgap(10);
        nameGrid.setVgap(10);
        TextField nameField = new TextField();
        nameField.setPromptText(languageManager.getString("label.template.name"));
        TextArea descriptionArea = new TextArea();
        descriptionArea.setPromptText(languageManager.getString("label.template.description"));
        descriptionArea.setPrefRowCount(3);
        descriptionArea.setWrapText(true);
        nameGrid.add(new Label(languageManager.getString("label.template.name")), 0, 0);
        nameGrid.add(nameField, 1, 0);
        nameGrid.add(new Label(languageManager.getString("label.template.description")), 0, 1);
        nameGrid.add(descriptionArea, 1, 1);

        Label exercisesLabel = new Label(languageManager.getString("label.template.exercises") + ":");
        exercisesLabel.getStyleClass().add("label-subtitle");
        ObservableList<Exercise> selectedExercises = FXCollections.observableArrayList(service.ExerciseCatalog.displayList(plan));
        ListView<Exercise> exercisesList = new ListView<>(selectedExercises);
        exercisesList.setPrefHeight(200);
        exercisesList.setCellFactory(lv -> new ListCell<>() {
            @Override
            protected void updateItem(Exercise item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null
                        : util.ExerciseDisplay.name(item) + " - " + item.getMuscleGroup().getDescription());
            }
        });
        HBox exerciseButtons = new HBox(10);
        Button btnAddExercise = new Button(languageManager.getString("button.add"));
        btnAddExercise.getStyleClass().addAll("modern-button", "button-default");
        btnAddExercise.setOnAction(e -> ExercisePickerDialog.showSingle(ownerScene, plan, alertSink)
                .ifPresent(newExercise -> {
                    boolean exists = selectedExercises.stream()
                            .anyMatch(ex -> ex.getName().equals(newExercise.getName()));
                    if (!exists) {
                        selectedExercises.add(newExercise);
                    } else {
                        alertSink.show(Alert.AlertType.WARNING, "alert.title.warning",
                                "message.exercise.exists", newExercise.getName());
                    }
                }));
        Button btnRemoveExercise = new Button(languageManager.getString("button.delete"));
        btnRemoveExercise.getStyleClass().addAll("modern-button", "button-danger");
        btnRemoveExercise.setOnAction(e -> {
            Exercise selected = exercisesList.getSelectionModel().getSelectedItem();
            if (selected != null) {
                selectedExercises.remove(selected);
            } else {
                alertSink.show(Alert.AlertType.WARNING, "alert.title.warning", "message.select.exercise");
            }
        });
        exerciseButtons.getChildren().addAll(btnAddExercise, btnRemoveExercise);
        content.getChildren().addAll(nameGrid, exercisesLabel, exercisesList, exerciseButtons);

        dialog.getDialogPane().setContent(content);
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        dialog.getDialogPane().setPrefWidth(550);
        dialog.getDialogPane().setPrefHeight(600);
        Platform.runLater(nameField::requestFocus);

        dialog.setResultConverter(button -> {
            if (button != ButtonType.OK) {
                return null;
            }
            String templateName = nameField.getText();
            if (templateName == null || templateName.trim().isEmpty()) {
                alertSink.show(Alert.AlertType.WARNING, "alert.title.warning", "message.template.name.empty");
                return null;
            }
            if (selectedExercises.isEmpty()) {
                alertSink.show(Alert.AlertType.WARNING, "alert.title.warning", "message.template.no.exercises");
                return null;
            }
            String description = descriptionArea.getText();
            TrainingPlanTemplate template = new TrainingPlanTemplate(templateName.trim(),
                    description != null ? description.trim() : "",
                    TrainingPlanTemplate.TemplateType.CUSTOM);
            for (Exercise exercise : selectedExercises) {
                template.addExercise(exercise);
            }
            return template;
        });

        dialog.showAndWait().ifPresent(template -> {
            if (templateManager.saveCustomTemplate(template)) {
                alertSink.show(Alert.AlertType.INFORMATION, "alert.title.success", "message.template.created");
            } else {
                alertSink.show(Alert.AlertType.ERROR, "alert.title.error", "message.template.create.failed", "");
            }
        });
    }

    private void deleteCustomTemplate(String templateName) {
        Alert confirmAlert = new Alert(Alert.AlertType.CONFIRMATION);
        StyleSupport.applyAlertStyles(confirmAlert, ownerScene);
        confirmAlert.setTitle(languageManager.getString("dialog.confirm.delete.template.title"));
        confirmAlert.setHeaderText(null);
        confirmAlert.setContentText(languageManager.getString("message.confirm.delete.template").replace("{0}", templateName));
        confirmAlert.showAndWait().ifPresent(response -> {
            if (response == ButtonType.OK) {
                if (templateManager.deleteCustomTemplate(templateName)) {
                    alertSink.show(Alert.AlertType.INFORMATION, "alert.title.success", "message.template.deleted");
                } else {
                    alertSink.show(Alert.AlertType.ERROR, "alert.title.error", "message.template.delete.failed", "");
                }
            }
        });
    }

    private void editCustomTemplate(TrainingPlanTemplate template, Window ownerWindow) {
        Dialog<TrainingPlanTemplate> dialog = new Dialog<>();
        dialog.setTitle(languageManager.getString("dialog.edit.template.title"));
        dialog.setHeaderText(languageManager.getString("dialog.edit.template.header"));
        if (ownerWindow != null) {
        }
        StyleSupport.applyDialogStyles(dialog, ownerScene);

        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(10);
        grid.setPadding(new Insets(20));
        TextField nameField = new TextField(template.getName());
        nameField.setPromptText(languageManager.getString("label.template.name"));
        TextArea descriptionArea = new TextArea(template.getDescription());
        descriptionArea.setPromptText(languageManager.getString("label.template.description"));
        descriptionArea.setPrefRowCount(3);
        descriptionArea.setWrapText(true);
        Label exercisesLabel = new Label(languageManager.getString("label.template.exercises") + ":");
        exercisesLabel.getStyleClass().add("label-subtitle");
        ListView<Exercise> exercisesList = new ListView<>();
        exercisesList.setItems(FXCollections.observableArrayList(template.getExercises()));
        exercisesList.setPrefHeight(150);
        exercisesList.setEditable(false);
        exercisesList.setCellFactory(list -> new javafx.scene.control.ListCell<>() {
            @Override
            protected void updateItem(Exercise item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null
                        : util.ExerciseDisplay.name(item) + " - "
                        + item.getMuscleGroup().getDescription());
            }
        });
        int row = 0;
        grid.add(new Label(languageManager.getString("label.template.name")), 0, row);
        grid.add(nameField, 1, row++);
        grid.add(new Label(languageManager.getString("label.template.description")), 0, row);
        grid.add(descriptionArea, 1, row++);
        grid.add(exercisesLabel, 0, row);
        grid.add(exercisesList, 1, row);
        dialog.getDialogPane().setContent(grid);
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);
        dialog.getDialogPane().setPrefWidth(500);
        Platform.runLater(nameField::selectAll);

        String oldTemplateName = template.getName();
        Button okButton = (Button) dialog.getDialogPane().lookupButton(ButtonType.OK);
        if (okButton != null) {
            okButton.setOnAction(e -> {
                String templateName = nameField.getText();
                if (templateName == null || templateName.trim().isEmpty()) {
                    alertSink.show(Alert.AlertType.WARNING, "alert.title.warning", "message.template.name.empty");
                    e.consume();
                }
            });
        }
        dialog.setResultConverter(button -> {
            if (button != ButtonType.OK) {
                return null;
            }
            String templateName = nameField.getText();
            if (templateName == null || templateName.trim().isEmpty()) {
                return null;
            }
            String description = descriptionArea.getText();
            TrainingPlanTemplate updated = new TrainingPlanTemplate(templateName.trim(),
                    description != null ? description.trim() : "",
                    TrainingPlanTemplate.TemplateType.CUSTOM);
            updated.setExercises(template.getExercises());
            return updated;
        });
        dialog.showAndWait().ifPresent(updatedTemplate -> {
            if (templateManager.updateCustomTemplate(oldTemplateName, updatedTemplate)) {
                alertSink.show(Alert.AlertType.INFORMATION, "alert.title.success", "message.template.updated");
            } else {
                alertSink.show(Alert.AlertType.ERROR, "alert.title.error", "message.template.update.failed", "");
            }
        });
    }

    private void viewTemplateContent(TrainingPlanTemplate template) {
        Dialog<Void> dialog = new Dialog<>();
        dialog.setTitle(languageManager.getString("dialog.view.template.title"));
        dialog.setHeaderText(languageManager.getString("dialog.view.template.header") + ": " + template.getName());
        StyleSupport.applyDialogStyles(dialog, ownerScene);
        VBox content = new VBox(15);
        content.setPadding(new Insets(20));
        Label descriptionLabel = new Label(template.getDescription());
        descriptionLabel.setWrapText(true);
        descriptionLabel.getStyleClass().add("label-info");
        Label exercisesLabel = new Label(languageManager.getString("label.template.exercises") + " ("
                + template.getExercises().size() + " " + languageManager.getString("template.exercises.count") + "):");
        exercisesLabel.getStyleClass().add("label-subtitle");
        ListView<Exercise> exercisesList = new ListView<>();
        exercisesList.setItems(FXCollections.observableArrayList(template.getExercises()));
        exercisesList.setPrefHeight(300);
        exercisesList.setPrefWidth(400);
        exercisesList.setCellFactory(lv -> new ListCell<>() {
            @Override
            protected void updateItem(Exercise item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null
                        : util.ExerciseDisplay.name(item) + " - " + item.getMuscleGroup().getDescription()
                        + " (" + item.getExerciseType().getDescription() + ")");
            }
        });
        content.getChildren().addAll(descriptionLabel, exercisesLabel, exercisesList);
        dialog.getDialogPane().setContent(content);
        dialog.getDialogPane().getButtonTypes().add(DialogButtons.close());
        dialog.getDialogPane().setPrefWidth(450);
        dialog.showAndWait();
    }
}
