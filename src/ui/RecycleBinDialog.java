package ui;

import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import model.TrainingPlan;
import service.RecycleBinService;
import storage.RecycleBinStorage;
import util.LanguageManager;

/**
 * 回收站对话框：查看最近删除的数据并恢复 / 永久删除 / 清空。
 */
public final class RecycleBinDialog {

    private final Scene ownerScene;
    private final TrainingPlan plan;
    private final Runnable onRestored;
    private final AlertSink alertSink;
    private final LanguageManager languageManager = LanguageManager.getInstance();
    private final RecycleBinService service = new RecycleBinService();
    private final TableView<RecycleBinStorage.RecycleItem> table = new TableView<>();

    private RecycleBinDialog(Scene ownerScene, TrainingPlan plan, Runnable onRestored, AlertSink alertSink) {
        this.ownerScene = ownerScene;
        this.plan = plan;
        this.onRestored = onRestored;
        this.alertSink = alertSink;
    }

    /** 打开回收站。 */
    public static void show(Scene ownerScene, TrainingPlan plan, Runnable onRestored, AlertSink alertSink) {
        new RecycleBinDialog(ownerScene, plan, onRestored, alertSink).showDialog();
    }

    private void showDialog() {
        Dialog<Void> dialog = new Dialog<>();
        dialog.setTitle(languageManager.getString("dialog.recycle.title"));
        dialog.setHeaderText(languageManager.getString("dialog.recycle.header"));
        StyleSupport.applyDialogStyles(dialog, ownerScene);

        VBox box = new VBox(12);
        box.setPadding(new Insets(20));
        box.setPrefWidth(720);

        table.setPrefHeight(380);
        table.setPlaceholder(new Label(languageManager.getString("message.recycle.empty")));
        TableColumn<RecycleBinStorage.RecycleItem, String> typeCol =
                new TableColumn<>(languageManager.getString("recycle.column.type"));
        typeCol.setCellValueFactory(cell -> new javafx.beans.property.SimpleStringProperty(
                languageManager.getString("recycle.type." + typeKey(cell.getValue().type()))));
        typeCol.setPrefWidth(120);
        TableColumn<RecycleBinStorage.RecycleItem, String> labelCol =
                new TableColumn<>(languageManager.getString("recycle.column.label"));
        labelCol.setCellValueFactory(cell -> new javafx.beans.property.SimpleStringProperty(
                cell.getValue().label()));
        labelCol.setPrefWidth(360);
        TableColumn<RecycleBinStorage.RecycleItem, String> timeCol =
                new TableColumn<>(languageManager.getString("recycle.column.time"));
        timeCol.setCellValueFactory(cell -> new javafx.beans.property.SimpleStringProperty(
                cell.getValue().deletedAt()));
        timeCol.setPrefWidth(180);
        table.getColumns().addAll(typeCol, labelCol, timeCol);

        Button restoreButton = new Button(languageManager.getString("button.recycle.restore"));
        restoreButton.getStyleClass().addAll("modern-button", "button-success");
        restoreButton.setOnAction(e -> {
            RecycleBinStorage.RecycleItem selected = table.getSelectionModel().getSelectedItem();
            if (selected == null) {
                alertSink.show(Alert.AlertType.WARNING, "alert.title.warning", "message.recycle.select");
                return;
            }
            boolean ok = service.restore(selected.id(), plan);
            if (ok) {
                if (onRestored != null) {
                    onRestored.run();
                }
                alertSink.show(Alert.AlertType.INFORMATION, "alert.title.success", "message.recycle.restored");
            } else {
                alertSink.show(Alert.AlertType.ERROR, "alert.title.error", "message.recycle.restore.failed");
            }
            reload();
        });

        Button deleteButton = new Button(languageManager.getString("button.recycle.delete"));
        deleteButton.getStyleClass().addAll("modern-button", "button-danger");
        deleteButton.setOnAction(e -> {
            RecycleBinStorage.RecycleItem selected = table.getSelectionModel().getSelectedItem();
            if (selected == null) {
                alertSink.show(Alert.AlertType.WARNING, "alert.title.warning", "message.recycle.select");
                return;
            }
            service.purge(selected.id());
            reload();
        });

        Button clearButton = new Button(languageManager.getString("button.recycle.clear"));
        clearButton.getStyleClass().addAll("modern-button", "button-default");
        clearButton.setOnAction(e -> {
            Alert confirm = new Alert(Alert.AlertType.CONFIRMATION);
            StyleSupport.applyAlertStyles(confirm, ownerScene);
            confirm.setTitle(languageManager.getString("label.confirm.delete"));
            confirm.setHeaderText(null);
            confirm.setContentText(languageManager.getString("message.recycle.confirm.clear"));
            confirm.showAndWait().ifPresent(response -> {
                if (response == ButtonType.OK) {
                    service.clear();
                    reload();
                }
            });
        });

        HBox buttons = new HBox(10, restoreButton, deleteButton, clearButton);
        buttons.setAlignment(Pos.CENTER_RIGHT);

        box.getChildren().addAll(table, buttons);
        dialog.getDialogPane().setContent(box);
        dialog.getDialogPane().getButtonTypes().add(DialogButtons.close());
        dialog.getDialogPane().setPrefWidth(780);
        dialog.getDialogPane().setPrefHeight(560);
        reload();
        dialog.showAndWait();
    }

    private void reload() {
        try {
            table.setItems(FXCollections.observableArrayList(service.list()));
        } catch (RuntimeException ex) {
            alertSink.show(Alert.AlertType.ERROR, "alert.title.error", "message.recycle.restore.failed");
        }
    }

    private String typeKey(String type) {
        return switch (type) {
            case RecycleBinStorage.TYPE_TRAINING -> "training";
            case RecycleBinStorage.TYPE_BODY -> "body";
            case RecycleBinStorage.TYPE_DIET -> "diet";
            default -> "training";
        };
    }
}
