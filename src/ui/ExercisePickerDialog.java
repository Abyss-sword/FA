package ui;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import model.Exercise;
import model.MuscleGroup;
import model.TrainingPlan;
import service.ExerciseCatalog;
import util.ExerciseDisplay;
import util.LanguageManager;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 可复用的动作库选择器：肌群/细分部位/器械分组卡片。
 * <p>训练计划、训练记录等需要选择动作的地方统一使用这个界面。</p>
 */
public final class ExercisePickerDialog {

    private final Scene ownerScene;
    private final TrainingPlan plan;
    private final AlertSink alertSink;
    private final boolean multiSelect;
    private final LanguageManager lang = LanguageManager.getInstance();

    private final Map<MuscleGroup, ToggleButton> groupButtons = new LinkedHashMap<>();
    private final Map<String, ToggleButton> regionButtons = new LinkedHashMap<>();
    private final List<Exercise> selected = new ArrayList<>();
    private VBox gridBox;
    private MuscleGroup currentGroup = MuscleGroup.CHEST;
    private String currentRegionKey;
    private HBox groupBar;
    private HBox inlineRegionBar;
    private MuscleGroup inlineRegionGroup;
    private static javafx.scene.image.Image cachedIcon;
    private List<Exercise> allExercises;

    private ExercisePickerDialog(Scene ownerScene, TrainingPlan plan, AlertSink alertSink, boolean multiSelect) {
        this.ownerScene = ownerScene;
        this.plan = plan;
        this.alertSink = alertSink;
        this.multiSelect = multiSelect;
    }

    public static Optional<Exercise> showSingle(Scene ownerScene, TrainingPlan plan, AlertSink alertSink) {
        ExerciseCatalog.ensureSeeded(plan);
        List<Exercise> result = new ExercisePickerDialog(ownerScene, plan, alertSink, false).show();
        return result == null || result.isEmpty() ? Optional.empty() : Optional.of(result.get(0));
    }

    public static List<Exercise> showMulti(Scene ownerScene, TrainingPlan plan, AlertSink alertSink) {
        ExerciseCatalog.ensureSeeded(plan);
        List<Exercise> result = new ExercisePickerDialog(ownerScene, plan, alertSink, true).show();
        return result == null ? List.of() : result;
    }

    private List<Exercise> show() {
        Dialog<List<Exercise>> dialog = new Dialog<>();
        dialog.setTitle(lang.getString(multiSelect
                ? "dialog.choose.exercise.multi.title" : "dialog.choose.exercise.title"));
        dialog.setHeaderText(lang.getString("dialog.choose.exercise.header"));
        StyleSupport.applyDialogStyles(dialog, ownerScene);

        ToggleGroup groupToggle = new ToggleGroup();
        HBox groupBar = new HBox(6);
        this.groupBar = groupBar;
        groupBar.setPadding(new Insets(2));
        for (MuscleGroup group : MuscleGroup.values()) {
            ToggleButton button = new ToggleButton(group.getDescription());
            button.getStyleClass().add("exercise-group-tab");
            button.setToggleGroup(groupToggle);
            button.setOnAction(e -> {
                currentGroup = group;
                hideInlineRegions();
                refreshGrid();
            });
            groupButtons.put(group, button);
            List<String> regions = ExerciseCatalog.regionKeys(group);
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
        groupButtons.get(MuscleGroup.CHEST).setSelected(true);

        ActionTabScroller groupScroll = new ActionTabScroller(groupBar);

        gridBox = new VBox(14);
        gridBox.setPadding(new Insets(10));
        ScrollPane gridScroll = new ScrollPane(gridBox);
        gridScroll.setFitToWidth(true);
        gridScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
        gridScroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
        gridScroll.setPrefHeight(430);
        gridScroll.getStyleClass().add("exercise-grid-scroll");

        Button custom = new Button(lang.getString("button.custom.exercise"));
        custom.getStyleClass().addAll("modern-button", "button-default");
        custom.setOnAction(e -> {
            Optional<Exercise> created = CustomExerciseDialog.show(ownerScene, alertSink);
            created.ifPresent(exercise -> {
                if (plan.getExerciseByName(exercise.getName()) == null) {
                    plan.addExercise(exercise);
                }
                currentGroup = exercise.getMuscleGroup();
                refreshGrid();
                selectCard(exercise);
            });
        });
        HBox footer = new HBox(10, custom);
        footer.setAlignment(Pos.CENTER_LEFT);

        VBox content = new VBox(8, groupScroll, gridScroll, footer);
        content.setPadding(new Insets(12));
        content.setPrefWidth(860);
        content.setPrefHeight(600);
        dialog.getDialogPane().setContent(content);
        ButtonType ok = new ButtonType(lang.getString("button.ok"), ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().addAll(ok, ButtonType.CANCEL);
        dialog.setResultConverter(button -> button == ok ? new ArrayList<>(selected) : null);

        allExercises = ExerciseCatalog.displayList(plan);
        refreshGrid();
        List<Exercise> result = dialog.showAndWait().orElse(null);
        if (result == null) {
            return null;
        }
        if (result.isEmpty()) {
            alertSink.show(Alert.AlertType.WARNING, "alert.title.warning", "message.select.exercise.first");
            return null;
        }
        return result;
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
            ToggleButton regionButton = new ToggleButton(lang.getString(ExerciseCatalog.regionLabelKey(regionKey)));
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
        gridBox.getChildren().clear();
        if (groupButtons.containsKey(currentGroup)) {
            groupButtons.get(currentGroup).setSelected(true);
        }
        List<Exercise> exercises = new ArrayList<>();
        for (Exercise exercise : (allExercises == null ? ExerciseCatalog.displayList(plan) : allExercises)) {
            if (exercise.getMuscleGroup() != currentGroup) {
                continue;
            }
            if (!ExerciseCatalog.matchesRegion(exercise, currentGroup, currentRegionKey)) {
                continue;
            }
            exercises.add(exercise);
        }
        if (exercises.isEmpty()) {
            Label empty = new Label(lang.getString("exercise.grid.empty"));
            empty.getStyleClass().add("label-info");
            gridBox.getChildren().add(empty);
            return;
        }
        for (var entry : ExerciseCatalog.groupByEquipment(exercises).entrySet()) {
            Label section = new Label(entry.getKey());
            section.getStyleClass().add("exercise-equipment-title");
            FlowPane cards = new FlowPane(10, 10);
            for (Exercise exercise : entry.getValue()) {
                cards.getChildren().add(exerciseCard(exercise));
            }
            gridBox.getChildren().addAll(section, cards);
        }
        for (Exercise exercise : selected) {
            markSelected(exercise, true);
        }
    }

    private VBox exerciseCard(Exercise exercise) {
        VBox card = new VBox(5);
        card.getStyleClass().add("exercise-card");
        card.setPrefWidth(165);
        card.setUserData(exercise);
        ImageView image = new ImageView(iconImage());
        image.setFitWidth(76);
        image.setFitHeight(62);
        image.setPreserveRatio(true);
        image.getStyleClass().add("exercise-card-image");
        Label name = new Label(ExerciseDisplay.name(exercise));
        name.setWrapText(true);
        name.getStyleClass().add("exercise-card-name");
        Label badge = new Label(ExerciseCatalog.equipmentOf(exercise));
        badge.getStyleClass().add("exercise-equipment-badge");
        card.getChildren().addAll(image, name, badge);
        card.setOnMouseClicked(event -> {
            if (multiSelect) {
                if (selected.removeIf(item -> item.getName().equals(exercise.getName()))) {
                    markSelected(exercise, false);
                } else {
                    selected.add(exercise);
                    markSelected(exercise, true);
                }
            } else {
                selected.clear();
                selected.add(exercise);
                for (javafx.scene.Node node : gridBox.lookupAll(".exercise-card")) {
                    node.getStyleClass().remove("exercise-card-selected");
                }
                markSelected(exercise, true);
            }
            if (event.getClickCount() == 2) {
                ExerciseGuideDialog.show(ownerScene, exercise);
            }
        });
        return card;
    }

    private void selectCard(Exercise exercise) {
        if (!multiSelect) {
            selected.clear();
        } else if (!selected.contains(exercise)) {
            selected.add(exercise);
        }
        markSelected(exercise, true);
    }

    private static Image iconImage() {
        if (cachedIcon == null) {
            try (InputStream stream = ExercisePickerDialog.class.getResourceAsStream("/resources/icons/app.png")) {
                if (stream != null) cachedIcon = new Image(stream);
            } catch (Exception ignored) {
                // 占位
            }
        }
        return cachedIcon;
    }

    private void markSelected(Exercise exercise, boolean selectedState) {
        if (gridBox == null) {
            return;
        }
        for (javafx.scene.Node node : gridBox.lookupAll(".exercise-card")) {
            if (exercise.equals(node.getUserData())) {
                node.getStyleClass().remove("exercise-card-selected");
                if (selectedState) {
                    node.getStyleClass().add("exercise-card-selected");
                }
                return;
            }
        }
    }
}
