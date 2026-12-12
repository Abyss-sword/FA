package ui;

import javafx.collections.FXCollections;
import javafx.geometry.Bounds;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.scene.text.Text;
import javafx.stage.Popup;
import javafx.stage.Window;
import model.Exercise;
import util.ExerciseDisplay;
import util.LanguageManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * 动作选择框：外观与下拉框一致，展开后第一行是搜索栏，下面是动作列表。
 */
public final class ExerciseSearchBox extends HBox {

    private final TextField display = new TextField();
    private final Label arrow = new Label("▾");
    private final Popup popup = new Popup();
    private final TextField search = new TextField();
    private final ListView<Exercise> list = new ListView<>();
    private final VBox popupContent;
    private final LanguageManager lang = LanguageManager.getInstance();

    private List<Exercise> all = new ArrayList<>();
    private Exercise value;
    private Consumer<Exercise> onAction;

    public ExerciseSearchBox(List<Exercise> exercises) {
        super(0);
        getStyleClass().add("exercise-search-combo");
        setAlignment(Pos.CENTER_LEFT);
        display.setEditable(false);
        display.setFocusTraversable(false);
        display.getStyleClass().add("exercise-search-display");
        HBox.setHgrow(display, Priority.ALWAYS);
        arrow.getStyleClass().add("exercise-search-arrow");
        arrow.setMinSize(12, 12);
        arrow.setPrefSize(12, 12);
        arrow.setMaxSize(12, 12);
        arrow.setCursor(javafx.scene.Cursor.HAND);
        getChildren().addAll(display, arrow);

        display.setOnMouseClicked(e -> showPopup());
        arrow.setOnMouseClicked(e -> showPopup());

        search.getStyleClass().add("dialog-text-field");
        search.setPromptText(lang.getString("exercise.search.prompt"));
        list.getStyleClass().add("table-view");
        list.setPrefWidth(300);
        list.setPrefHeight(300);
        list.setCellFactory(view -> new ListCell<>() {
            @Override
            protected void updateItem(Exercise item, boolean empty) {
                super.updateItem(item, empty);
                setText(empty || item == null ? null : ExerciseDisplay.name(item));
            }
        });
        list.setOnMouseClicked(e -> {
            if (e.getClickCount() >= 1 && list.getSelectionModel().getSelectedItem() != null) {
                choose(list.getSelectionModel().getSelectedItem());
            }
        });
        search.textProperty().addListener((obs, oldText, text) -> filter(text));

        popupContent = new VBox(6, search, list);
        popupContent.setPadding(new Insets(8));
        popupContent.getStyleClass().add("exercise-search-popup");
        popup.getContent().add(popupContent);
        popup.setAutoHide(true);
        popup.setHideOnEscape(true);

        setItems(exercises);
    }

    public void setItems(List<Exercise> exercises) {
        all = exercises == null ? new ArrayList<>() : new ArrayList<>(exercises);
        filter(search.getText());
    }

    public Exercise getValue() {
        return value;
    }

    public void setValue(Exercise exercise) {
        this.value = exercise;
        display.setText(exercise == null ? "" : ExerciseDisplay.name(exercise));
    }

    public void setOnAction(Consumer<Exercise> action) {
        this.onAction = action;
    }

    private void filter(String queryText) {
        String query = queryText == null ? "" : queryText.trim().toLowerCase(Locale.ROOT);
        List<Exercise> filtered = new ArrayList<>();
        for (Exercise exercise : all) {
            String name = ExerciseDisplay.name(exercise).toLowerCase(Locale.ROOT);
            String equipment = service.ExerciseCatalog.equipmentOf(exercise).toLowerCase(Locale.ROOT);
            if (query.isEmpty() || name.contains(query) || equipment.contains(query)) {
                filtered.add(exercise);
            }
        }
        list.setItems(FXCollections.observableArrayList(filtered));
        if (value != null && filtered.contains(value)) {
            list.getSelectionModel().select(value);
        } else if (!filtered.isEmpty()) {
            list.getSelectionModel().selectFirst();
        }
    }

    private void choose(Exercise exercise) {
        setValue(exercise);
        popup.hide();
        if (onAction != null) {
            onAction.accept(exercise);
        }
    }

    private void showPopup() {
        if (popup.isShowing()) {
            popup.hide();
            return;
        }
        Window window = getScene() == null ? null : getScene().getWindow();
        if (window == null) {
            return;
        }
        filter(search.getText());
        double width = Math.max(200, getWidth());
        popupContent.setPrefWidth(width);
        popupContent.setMinWidth(width);
        popupContent.setMaxWidth(width);
        search.setPrefWidth(width - 16);
        list.setPrefWidth(width - 16);
        Bounds bounds = localToScreen(getBoundsInLocal());
        if (bounds == null) {
            return;
        }
        popup.show(window, bounds.getMinX(), bounds.getMaxY() + 2);
        search.requestFocus();
    }
}
