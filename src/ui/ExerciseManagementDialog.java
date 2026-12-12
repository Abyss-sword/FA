package ui;

import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import util.LanguageManager;

import java.util.List;
import java.util.function.Supplier;

/**
 * 动作管理对话框（从 MainView 抽出）。
 *
 * <p>提供动作列表/详情、新增/编辑/删除。新增动作的输入对话框仍由宿主提供
 * （{@code onAddCustomExercise} 回调），本组件负责查重与写入计划。
 */
public final class ExerciseManagementDialog {

    private final LanguageManager languageManager = LanguageManager.getInstance();
    private final Scene ownerScene;
    private final TrainingPlan plan;
    private final AlertSink alertSink;
    private final Supplier<Exercise> onAddCustomExercise;
    private ListView<Exercise> exerciseList;
    private VBox gridBox;
    private javafx.scene.control.ScrollPane gridScroll;
    private javafx.scene.control.ToggleGroup groupToggle;
    private final java.util.Map<MuscleGroup, javafx.scene.control.ToggleButton> groupButtons =
            new java.util.LinkedHashMap<>();
    private MuscleGroup currentGroup = MuscleGroup.CHEST;
    private String currentRegionKey;
    private HBox groupBar;
    private HBox inlineRegionBar;
    private MuscleGroup inlineRegionGroup;
    private final java.util.Map<String, javafx.scene.control.ToggleButton> regionButtons =
            new java.util.LinkedHashMap<>();
    private Exercise selectedExercise;
    private Label detailTitle;
    private Label detailInfo;
    private static javafx.scene.image.Image cachedIcon;

    private ExerciseManagementDialog(Scene ownerScene, TrainingPlan plan, AlertSink alertSink,
                                     Supplier<Exercise> onAddCustomExercise) {
        this.ownerScene = ownerScene;
        this.plan = plan;
        this.alertSink = alertSink;
        this.onAddCustomExercise = onAddCustomExercise;
    }

    /** 打开动作管理对话框。 */
    public static void show(Scene ownerScene, TrainingPlan plan, AlertSink alertSink,
                            Supplier<Exercise> onAddCustomExercise) {
        service.ExerciseCatalog.ensureSeeded(plan);
        new ExerciseManagementDialog(ownerScene, plan, alertSink, onAddCustomExercise).showDialog();
    }

    private void showDialog() {
        Dialog<Void> dialog = new Dialog<>();
        dialog.setTitle(languageManager.getString("dialog.manage.exercises.title"));
        dialog.setHeaderText(languageManager.getString("dialog.manage.exercises.header"));
        StyleSupport.applyDialogStyles(dialog, ownerScene);

        VBox mainBox = new VBox(12);
        mainBox.setPadding(new Insets(16));

        groupToggle = new javafx.scene.control.ToggleGroup();
        HBox groupBar = new HBox(6);
        this.groupBar = groupBar;
        groupBar.setPadding(new Insets(2));
        groupButtons.clear();
        for (MuscleGroup group : MuscleGroup.values()) {
            javafx.scene.control.ToggleButton button = new javafx.scene.control.ToggleButton(group.getDescription());
            button.getStyleClass().add("exercise-group-tab");
            button.setToggleGroup(groupToggle);
            button.setUserData(group);
            button.setOnAction(e -> {
                currentGroup = group;
                hideInlineRegions();
                selectedExercise = null;
                refreshGrid();
            });
            groupButtons.put(group, button);
            List<String> regions = service.ExerciseCatalog.regionKeys(group);
            if (regions.isEmpty()) {
                groupBar.getChildren().add(button);
            } else {
                Label expand = regionToggleLabel();
                HBox row = new HBox(2, button, expand);
                expand.setOnMouseClicked(e -> {
                    currentGroup = group;
                    button.setSelected(true);
                    toggleInlineRegions(group, regions, row);
                });
                row.setAlignment(Pos.CENTER_LEFT);
                row.getStyleClass().add("exercise-chest-group");
                groupBar.getChildren().add(row);
            }
        }
        if (groupButtons.containsKey(MuscleGroup.CHEST)) {
            groupButtons.get(MuscleGroup.CHEST).setSelected(true);
        }

        ActionTabScroller groupScroll = new ActionTabScroller(groupBar);

        gridBox = new VBox(14);
        gridBox.setPadding(new Insets(10));
        gridScroll = new javafx.scene.control.ScrollPane(gridBox);
        gridScroll.setFitToWidth(true);
        gridScroll.setHbarPolicy(javafx.scene.control.ScrollPane.ScrollBarPolicy.NEVER);
        gridScroll.setVbarPolicy(javafx.scene.control.ScrollPane.ScrollBarPolicy.AS_NEEDED);
        gridScroll.setPrefHeight(500);
        gridScroll.getStyleClass().add("exercise-grid-scroll");

        detailTitle = new Label();
        detailTitle.getStyleClass().add("label-title");
        detailTitle.setWrapText(true);
        detailInfo = new Label();
        detailInfo.getStyleClass().add("label-12");
        detailInfo.setWrapText(true);
        VBox detailBox = new VBox(8, detailTitle, detailInfo);
        detailBox.setPrefWidth(220);

        HBox content = new HBox(16, gridScroll, detailBox);
        HBox.setHgrow(gridScroll, javafx.scene.layout.Priority.ALWAYS);

        Button btnAdd = new Button(languageManager.getString("button.add"));
        btnAdd.getStyleClass().addAll("modern-button", "button-success");
        btnAdd.setOnAction(e -> {
            Exercise newExercise = onAddCustomExercise.get();
            if (newExercise == null) {
                return;
            }
            if (plan.getExerciseByName(newExercise.getName()) != null) {
                alertSink.show(Alert.AlertType.INFORMATION, "alert.title.info",
                        "message.exercise.exists", newExercise.getName());
            } else {
                plan.addExercise(newExercise);
                currentGroup = newExercise.getMuscleGroup();
                refreshList(newExercise);
            }
        });
        Button btnGuide = new Button(languageManager.getString("button.exercise.guide"));
        btnGuide.getStyleClass().addAll("modern-button", "button-purple");
        btnGuide.setOnAction(e -> {
            Exercise selected = selected();
            if (selected != null) {
                ExerciseGuideDialog.show(ownerScene, selected);
            }
        });
        Button btnEdit = new Button(languageManager.getString("button.edit"));
        btnEdit.getStyleClass().addAll("modern-button", "button-primary");
        btnEdit.setOnAction(e -> {
            Exercise selected = selected();
            if (selected != null) {
                editExercise(selected);
            }
        });
        Button btnDelete = new Button(languageManager.getString("button.delete"));
        btnDelete.getStyleClass().addAll("modern-button", "button-danger");
        btnDelete.setOnAction(e -> {
            Exercise selected = selected();
            if (selected != null) {
                deleteExercise(selected);
            }
        });
        HBox buttons = new HBox(10, btnAdd, btnGuide, btnEdit, btnDelete);
        buttons.setAlignment(Pos.CENTER_LEFT);

        mainBox.getChildren().addAll(groupScroll, content, buttons);
        dialog.getDialogPane().setContent(mainBox);
        dialog.getDialogPane().getButtonTypes().add(DialogButtons.close());
        dialog.getDialogPane().setPrefWidth(1000);
        dialog.getDialogPane().setPrefHeight(760);
        refreshGrid();
        dialog.showAndWait();
    }

    private Label regionToggleLabel() {
        Label expand = new Label("▸");
        expand.getStyleClass().add("exercise-region-toggle");
        expand.setMinSize(12, 12);
        expand.setPrefSize(12, 12);
        expand.setMaxSize(12, 12);
        expand.setAlignment(Pos.CENTER);
        expand.setCursor(javafx.scene.Cursor.HAND);
        return expand;
    }

    private void toggleInlineRegions(MuscleGroup group, List<String> regionKeys, HBox row) {
        if (inlineRegionBar != null && inlineRegionGroup == group) {
            hideInlineRegions();
            refreshGrid();
            return;
        }
        hideInlineRegions();
        currentGroup = group;
        currentRegionKey = null;
        inlineRegionBar = new HBox(4);
        inlineRegionBar.getStyleClass().add("exercise-region-inline");
        javafx.scene.control.ToggleGroup inlineToggle = new javafx.scene.control.ToggleGroup();
        for (String regionKey : regionKeys) {
            javafx.scene.control.ToggleButton regionButton = new javafx.scene.control.ToggleButton(languageManager.getString(service.ExerciseCatalog.regionLabelKey(regionKey)));
            regionButton.getStyleClass().add("exercise-group-tab");
            regionButton.setToggleGroup(inlineToggle);
            regionButton.setOnAction(e -> {
                currentGroup = group;
                currentRegionKey = regionKey;
                regionButton.setSelected(true);
                refreshGrid();
            });
            inlineRegionBar.getChildren().add(regionButton);
        }
        inlineRegionGroup = group;
        int index = groupBar.getChildren().indexOf(row);
        if (index >= 0) {
            groupBar.getChildren().add(index + 1, inlineRegionBar);
        }
        refreshGrid();
    }

    private void hideInlineRegions() {
        if (inlineRegionBar != null) {
            groupBar.getChildren().remove(inlineRegionBar);
        }
        inlineRegionBar = null;
        inlineRegionGroup = null;
        currentRegionKey = null;
    }

    private void refreshGrid() {
        if (gridBox == null) {
            return;
        }
        gridBox.getChildren().clear();
        if (groupButtons.containsKey(currentGroup)) {
            groupButtons.get(currentGroup).setSelected(true);
        }
        List<Exercise> exercises = new java.util.ArrayList<>();
        for (Exercise exercise : plan.getExercises()) {
            if (exercise.getMuscleGroup() != currentGroup) {
                continue;
            }
            if (!service.ExerciseCatalog.matchesRegion(exercise, currentGroup, currentRegionKey)) {
                continue;
            }
            exercises.add(exercise);
        }
        exercises.sort((a, b) -> {
            int byEquipment = service.ExerciseCatalog.groupOrder(
                    service.ExerciseCatalog.equipmentOf(a)).compareTo(
                    service.ExerciseCatalog.groupOrder(service.ExerciseCatalog.equipmentOf(b)));
            return byEquipment != 0 ? byEquipment : a.getName().compareTo(b.getName());
        });
        if (exercises.isEmpty()) {
            Label empty = new Label(languageManager.getString("exercise.grid.empty"));
            empty.getStyleClass().add("label-info");
            gridBox.getChildren().add(empty);
            updateDetail(null);
            return;
        }
        java.util.Map<String, List<Exercise>> grouped = service.ExerciseCatalog.groupByEquipment(exercises);
        for (var entry : grouped.entrySet()) {
            Label section = new Label(entry.getKey());
            section.getStyleClass().add("exercise-equipment-title");
            javafx.scene.layout.FlowPane cards = new javafx.scene.layout.FlowPane(10, 10);
            for (Exercise exercise : entry.getValue()) {
                cards.getChildren().add(exerciseCard(exercise));
            }
            gridBox.getChildren().addAll(section, cards);
        }
        updateDetail(selectedExercise);
    }

    private VBox exerciseCard(Exercise exercise) {
        VBox card = new VBox(5);
        card.getStyleClass().add("exercise-card");
        card.setPrefWidth(165);
        javafx.scene.image.ImageView image = exerciseImage();
        Label name = new Label(util.ExerciseDisplay.name(exercise));
        name.setWrapText(true);
        name.getStyleClass().add("exercise-card-name");
        Label badge = new Label(service.ExerciseCatalog.equipmentOf(exercise));
        badge.getStyleClass().add("exercise-equipment-badge");
        card.getChildren().addAll(image, name, badge);
        card.setOnMouseClicked(event -> {
            selectedExercise = exercise;
            for (javafx.scene.Node node : gridBox.lookupAll(".exercise-card")) {
                node.getStyleClass().remove("exercise-card-selected");
            }
            card.getStyleClass().add("exercise-card-selected");
            updateDetail(exercise);
            if (event.getClickCount() == 2) {
                ExerciseGuideDialog.show(ownerScene, exercise);
            }
        });
        return card;
    }

    private javafx.scene.image.ImageView exerciseImage() {
        javafx.scene.image.ImageView image = new javafx.scene.image.ImageView();
        image.setImage(iconImage());
        image.setFitWidth(76);
        image.setFitHeight(62);
        image.setPreserveRatio(true);
        image.getStyleClass().add("exercise-card-image");
        return image;
    }

    private static javafx.scene.image.Image iconImage() {
        if (cachedIcon == null) {
            try (java.io.InputStream stream = ExerciseManagementDialog.class.getResourceAsStream("/resources/icons/app.png")) {
                if (stream != null) cachedIcon = new javafx.scene.image.Image(stream);
            } catch (Exception ignored) {
                // 使用默认占位
            }
        }
        return cachedIcon;
    }

    private void updateDetail(Exercise exercise) {
        if (detailTitle == null) {
            return;
        }
        if (exercise == null) {
            detailTitle.setText(languageManager.getString("label.exercise.select.detail"));
            detailInfo.setText("");
            return;
        }
        detailTitle.setText(util.ExerciseDisplay.name(exercise));
        detailInfo.setText(String.format(
                languageManager.getString("exercise.detail.name") + "\n"
                        + languageManager.getString("exercise.detail.muscle") + "\n"
                        + languageManager.getString("exercise.detail.type") + "\n"
                        + languageManager.getString("exercise.detail.usage"),
                util.ExerciseDisplay.name(exercise),
                exercise.getMuscleGroup().getDescription(),
                exercise.getExerciseType().getDescription(),
                plan.getExerciseUsageCount(exercise)));
    }

    private Exercise selected() {
        if (selectedExercise == null) {
            alertSink.show(Alert.AlertType.WARNING, "alert.title.warning", "message.select.record.first");
        }
        return selectedExercise;
    }

    private void refreshList(Exercise select) {
        if (select != null) {
            currentGroup = select.getMuscleGroup();
            selectedExercise = select;
        }
        refreshGrid();
    }

    /** 编辑动作（Exercise 不可变：删除旧动作并创建新动作）。 */
    private void editExercise(Exercise exercise) {
        Dialog<Exercise> dialog = new Dialog<>();
        dialog.setTitle(languageManager.getString("dialog.edit.exercise.title"));
        dialog.setHeaderText(languageManager.getString("dialog.edit.exercise.header"));
        StyleSupport.applyDialogStyles(dialog, ownerScene);

        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(10);
        grid.setPadding(new Insets(20));

        TextField nameField = new TextField(exercise.getName());
        nameField.setEditable(false);
        nameField.getStyleClass().add("text-field-readonly");
        ComboBox<MuscleGroup> muscleGroupCombo = new ComboBox<>();
        muscleGroupCombo.setItems(FXCollections.observableArrayList(MuscleGroup.values()));
        muscleGroupCombo.getSelectionModel().select(exercise.getMuscleGroup());
        ComboBox<ExerciseType> exerciseTypeCombo = new ComboBox<>();
        exerciseTypeCombo.setItems(FXCollections.observableArrayList(ExerciseType.values()));
        exerciseTypeCombo.getSelectionModel().select(exercise.getExerciseType());

        int usageCount = plan.getExerciseUsageCount(exercise);
        Label usageLabel = new Label();
        if (usageCount > 0) {
            usageLabel.setText(String.format(languageManager.getString("exercise.in.use.warning"), usageCount));
            usageLabel.getStyleClass().add("label-warning-small");
        } else {
            usageLabel.setText(languageManager.getString("exercise.not.in.use"));
            usageLabel.getStyleClass().add("label-success-small");
        }
        usageLabel.setWrapText(true);

        int row = 0;
        grid.add(new Label(languageManager.getString("label.exercise.name")), 0, row);
        grid.add(nameField, 1, row++);
        grid.add(new Label(languageManager.getString("label.exercise.muscle")), 0, row);
        grid.add(muscleGroupCombo, 1, row++);
        grid.add(new Label(languageManager.getString("label.exercise.type")), 0, row);
        grid.add(exerciseTypeCombo, 1, row++);
        grid.add(usageLabel, 0, row, 2, 1);

        dialog.getDialogPane().setContent(grid);
        dialog.getDialogPane().getButtonTypes().addAll(ButtonType.OK, ButtonType.CANCEL);

        dialog.setResultConverter(dialogButton -> {
            if (dialogButton != ButtonType.OK) {
                return null;
            }
            try {
                MuscleGroup muscleGroup = muscleGroupCombo.getValue();
                ExerciseType exerciseType = exerciseTypeCombo.getValue();
                if (muscleGroup == null || exerciseType == null) {
                    alertSink.show(Alert.AlertType.ERROR, "alert.title.error", "message.select.muscle.and.type");
                    return null;
                }
                if (muscleGroup == exercise.getMuscleGroup() && exerciseType == exercise.getExerciseType()) {
                    alertSink.show(Alert.AlertType.INFORMATION, "alert.title.info", "message.no.changes");
                    return null;
                }
                Exercise newExercise = new Exercise(exercise.getName(), muscleGroup, exerciseType);
                if (plan.updateExercise(exercise, newExercise)) {
                    alertSink.show(Alert.AlertType.INFORMATION, "alert.title.success",
                            "message.exercise.updated", exercise.getName());
                    refreshList(newExercise);
                    return newExercise;
                }
                alertSink.show(Alert.AlertType.ERROR, "alert.title.error", "message.exercise.update.failed");
                return null;
            } catch (IllegalArgumentException ex) {
                alertSink.show(Alert.AlertType.ERROR, "alert.title.error",
                        "message.body.data.invalid.value", ex.getMessage());
                return null;
            }
        });
        dialog.showAndWait();
    }

    /** 删除动作（被使用时给出提示但仍允许删除，历史记录保留名称）。 */
    private void deleteExercise(Exercise exercise) {
        int usageCount = plan.getExerciseUsageCount(exercise);
        Alert confirmAlert = new Alert(Alert.AlertType.CONFIRMATION);
        StyleSupport.applyAlertStyles(confirmAlert, ownerScene);
        if (usageCount > 0) {
            confirmAlert.setTitle(languageManager.getString("exercise.delete.confirm.title"));
            confirmAlert.setHeaderText(languageManager.getString("exercise.delete.confirm.header.in.use"));
            confirmAlert.setContentText(String.format(
                    languageManager.getString("exercise.delete.confirm.content.in.use"),
                    exercise.getName(), usageCount));
        } else {
            confirmAlert.setTitle(languageManager.getString("label.confirm.delete"));
            confirmAlert.setHeaderText(null);
            confirmAlert.setContentText(String.format(
                    languageManager.getString("message.confirm.delete.exercise"), exercise.getName()));
        }
        confirmAlert.showAndWait().ifPresent(response -> {
            if (response != ButtonType.OK) {
                return;
            }
            if (plan.removeExercise(exercise)) {
                refreshList(null);
                alertSink.show(Alert.AlertType.INFORMATION, "alert.title.success",
                        usageCount > 0 ? "exercise.delete.success.with.records" : "message.exercise.delete.success",
                        exercise.getName());
            }
        });
    }
}
