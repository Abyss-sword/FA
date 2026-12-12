package ui;

import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import service.ReportArchiveStore;
import util.DateFormats;
import util.LanguageManager;

import java.util.List;
import java.util.Optional;

/**
 * 报告存档库：查看、删除已保存的训练分析报告。
 */
public final class ReportArchiveDialog {

    private ReportArchiveDialog() {
    }

    public static void show(Scene ownerScene, String planName, AlertSink alertSink) {
        LanguageManager lang = LanguageManager.getInstance();
        Dialog<Void> dialog = new Dialog<>();
        dialog.setTitle(lang.getString("report.archive.title"));
        dialog.setHeaderText(lang.getString("report.archive.header"));
        StyleSupport.applyDialogStyles(dialog, ownerScene);

        TableView<ReportArchiveStore.ArchivedReport> table = new TableView<>();
        table.setPrefHeight(360);
        table.setPlaceholder(new Label(lang.getString("report.archive.empty")));

        TableColumn<ReportArchiveStore.ArchivedReport, String> timeCol =
                new TableColumn<>(lang.getString("report.archive.column.time"));
        timeCol.setCellValueFactory(cell -> new javafx.beans.property.SimpleStringProperty(
                cell.getValue().savedAt().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))));
        timeCol.setPrefWidth(190);
        TableColumn<ReportArchiveStore.ArchivedReport, String> titleCol =
                new TableColumn<>(lang.getString("report.archive.column.title"));
        titleCol.setCellValueFactory(cell -> new javafx.beans.property.SimpleStringProperty(
                cell.getValue().title()));
        titleCol.setPrefWidth(360);
        table.getColumns().addAll(timeCol, titleCol);

        Button viewButton = new Button(lang.getString("report.archive.view"));
        viewButton.getStyleClass().addAll("modern-button", "button-primary");
        Button deleteButton = new Button(lang.getString("report.archive.delete"));
        deleteButton.getStyleClass().addAll("modern-button", "button-danger");
        HBox buttons = new HBox(10, viewButton, deleteButton);

        Runnable reload = () -> {
            try {
                List<ReportArchiveStore.ArchivedReport> reports = ReportArchiveStore.list(planName);
                table.setItems(FXCollections.observableArrayList(reports));
            } catch (RuntimeException ex) {
                alertSink.show(Alert.AlertType.ERROR, "alert.title.error",
                        "report.archive.error", ex.getMessage());
            }
        };

        viewButton.setOnAction(e -> {
            ReportArchiveStore.ArchivedReport selected = table.getSelectionModel().getSelectedItem();
            if (selected == null) {
                alertSink.show(Alert.AlertType.WARNING, "alert.title.warning", "report.archive.select");
                return;
            }
            try {
                String text = ReportArchiveStore.load(selected.path());
                Dialog<Void> viewer = new Dialog<>();
                viewer.setTitle(selected.title());
                viewer.setHeaderText(DateFormats.display(selected.savedAt().toLocalDate()));
                StyleSupport.applyDialogStyles(viewer, ownerScene);
                javafx.scene.Node rendered = ui.content.ContentRenderer.render(
                        ui.content.MarkdownContentParser.parse(text, null));
                ScrollPane scroll = new ScrollPane(rendered);
                scroll.setFitToWidth(true);
                scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
                scroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
                scroll.getStyleClass().add("report-page-scroll");
                viewer.getDialogPane().setContent(scroll);
                viewer.getDialogPane().getButtonTypes().add(DialogButtons.close());
                viewer.getDialogPane().setPrefWidth(840);
                viewer.getDialogPane().setPrefHeight(660);
                viewer.showAndWait();
            } catch (Exception ex) {
                alertSink.show(Alert.AlertType.ERROR, "alert.title.error",
                        "report.archive.error", ex.getMessage());
            }
        });

        deleteButton.setOnAction(e -> {
            ReportArchiveStore.ArchivedReport selected = table.getSelectionModel().getSelectedItem();
            if (selected == null) {
                alertSink.show(Alert.AlertType.WARNING, "alert.title.warning", "report.archive.select");
                return;
            }
            Alert confirm = new Alert(Alert.AlertType.CONFIRMATION);
            StyleSupport.applyAlertStyles(confirm, ownerScene);
            confirm.setTitle(lang.getString("report.archive.delete"));
            confirm.setHeaderText(null);
            confirm.setContentText(lang.getString("report.archive.delete.confirm"));
            Optional<ButtonType> result = confirm.showAndWait();
            if (result.isPresent() && result.get() == ButtonType.OK) {
                ReportArchiveStore.delete(selected.path());
                reload.run();
            }
        });

        VBox box = new VBox(10, table, buttons);
        box.setPadding(new Insets(16));
        dialog.getDialogPane().setContent(box);
        dialog.getDialogPane().getButtonTypes().add(DialogButtons.close());
        dialog.getDialogPane().setPrefWidth(720);
        dialog.getDialogPane().setPrefHeight(520);
        reload.run();
        dialog.showAndWait();
    }
}
