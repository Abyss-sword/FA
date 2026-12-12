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
import javafx.scene.control.ListView;
import javafx.scene.chart.CategoryAxis;
import javafx.scene.chart.LineChart;
import javafx.scene.chart.NumberAxis;
import javafx.scene.chart.XYChart;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import model.TrainingPlan;
import service.ProgressPhotoStore;
import service.TrendAnalyzer;
import util.LanguageManager;

import java.io.File;
import java.io.IOException;
import java.time.LocalDate;
import java.util.List;

/**
 * 趋势与进度照片：e1RM / 体成分长期趋势 + 本地进度照片管理。
 */
public final class TrendViewDialog {

    private final Scene ownerScene;
    private final TrainingPlan plan;
    private final AlertSink alertSink;
    private final LanguageManager languageManager = LanguageManager.getInstance();
    private final ListView<String> photoList = new ListView<>();
    private List<ProgressPhotoStore.PhotoEntry> photos = List.of();

    private TrendViewDialog(Scene ownerScene, TrainingPlan plan, AlertSink alertSink) {
        this.ownerScene = ownerScene;
        this.plan = plan;
        this.alertSink = alertSink;
    }

    /** 打开趋势与照片对话框。 */
    public static void show(Scene ownerScene, TrainingPlan plan, AlertSink alertSink) {
        new TrendViewDialog(ownerScene, plan, alertSink).showDialog();
    }

    private void showDialog() {
        Dialog<Void> dialog = new Dialog<>();
        dialog.setTitle(languageManager.getString("trend.dialog.title"));
        dialog.setHeaderText(languageManager.getString("trend.dialog.header"));
        StyleSupport.applyDialogStyles(dialog, ownerScene);

        VBox box = new VBox(12);
        box.setPadding(new Insets(20));
        box.setPrefWidth(760);

        RichTextPane trendPane = new RichTextPane();
        trendPane.setPrefHeight(300);
        trendPane.setText(TrendAnalyzer.toMarkdown(plan));

        Label loadTitle = new Label(languageManager.getString("load.section.title"));
        loadTitle.getStyleClass().add("label-bold-13");
        LineChart<String, Number> loadChart = new LineChart<>(new CategoryAxis(), new NumberAxis());
        loadChart.setAnimated(false);
        loadChart.setCreateSymbols(false);
        loadChart.setLegendVisible(true);
        loadChart.setPrefHeight(230);
        loadChart.setMinHeight(200);
        XYChart.Series<String, Number> acuteSeries = new XYChart.Series<>();
        acuteSeries.setName(languageManager.getString("load.series.acute"));
        XYChart.Series<String, Number> chronicSeries = new XYChart.Series<>();
        chronicSeries.setName(languageManager.getString("load.series.chronic"));
        List<service.TrainingLoadAnalyzer.LoadPoint> loadPoints =
                service.TrainingLoadAnalyzer.series(plan, LocalDate.now(), 60);
        for (service.TrainingLoadAnalyzer.LoadPoint point : loadPoints) {
            String label = point.date().format(java.time.format.DateTimeFormatter.ofPattern("MM-dd"));
            acuteSeries.getData().add(new XYChart.Data<>(label, point.acute()));
            chronicSeries.getData().add(new XYChart.Data<>(label, point.chronic()));
        }
        loadChart.getData().addAll(acuteSeries, chronicSeries);

        Label recoveryTitle = new Label(languageManager.getString("recovery.section.title"));
        recoveryTitle.getStyleClass().add("label-bold-13");
        GridPane recoveryGrid = new GridPane();
        recoveryGrid.setHgap(8);
        recoveryGrid.setVgap(8);
        List<service.MuscleRecoveryEstimator.MuscleStatus> recoveries =
                service.MuscleRecoveryEstimator.status(plan, java.time.LocalDateTime.now());
        int column = 0;
        for (service.MuscleRecoveryEstimator.MuscleStatus status : recoveries) {
            VBox card = new VBox(3);
            card.setPadding(new javafx.geometry.Insets(8, 10, 8, 10));
            card.setMinWidth(120);
            card.setStyle("-fx-background-radius: 8; -fx-background-color: " + recoveryColor(status) + ";");
            Label groupLabel = new Label(status.group().getDescription());
            groupLabel.getStyleClass().add("label-bold-13");
            Label statusLabel = new Label(languageManager.getString(status.levelKey()));
            Label detailLabel = new Label(status.lastTrained() == null
                    ? languageManager.getString("recovery.never")
                    : java.text.MessageFormat.format(languageManager.getString("recovery.detail"),
                            util.DateFormats.display(status.lastTrained()),
                            String.format("%.0f", status.hoursSince()),
                            String.format("%.0f", status.recoveryHours())));
            detailLabel.getStyleClass().add("label-info");
            detailLabel.setWrapText(true);
            detailLabel.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
            card.getChildren().addAll(groupLabel, statusLabel, detailLabel);
            recoveryGrid.add(card, column % 4, column / 4);
            column++;
        }

        Label photosTitle = new Label(languageManager.getString("trend.section.photos"));
        photosTitle.getStyleClass().add("label-bold-13");
        photoList.setPrefHeight(160);
        photoList.setPlaceholder(new Label(languageManager.getString("trend.photos.empty")));

        Button addButton = new Button(languageManager.getString("button.trend.add.photo"));
        addButton.getStyleClass().addAll("modern-button", "button-success");
        Button viewButton = new Button(languageManager.getString("button.trend.view.photo"));
        viewButton.getStyleClass().addAll("modern-button", "button-primary");
        Button deleteButton = new Button(languageManager.getString("button.trend.delete.photo"));
        deleteButton.getStyleClass().addAll("modern-button", "button-danger");
        HBox buttons = new HBox(10, addButton, viewButton, deleteButton);
        buttons.setAlignment(Pos.CENTER_LEFT);

        addButton.setOnAction(e -> {
            FileChooser chooser = new FileChooser();
            chooser.setTitle(languageManager.getString("trend.dialog.title"));
            chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter(
                    languageManager.getString("file.filter.images"), "*.png", "*.jpg", "*.jpeg"));
            File file = chooser.showOpenDialog(ownerScene == null ? null : ownerScene.getWindow());
            if (file == null) {
                return;
            }
            try {
                ProgressPhotoStore.save(plan.getName(), LocalDate.now(), file);
                reloadPhotos();
                alertSink.show(Alert.AlertType.INFORMATION, "alert.title.success",
                        "message.trend.photo.saved");
            } catch (IOException ex) {
                alertSink.show(Alert.AlertType.ERROR, "alert.title.error",
                        "message.trend.photo.failed", ex.getMessage());
            }
        });

        viewButton.setOnAction(e -> {
            ProgressPhotoStore.PhotoEntry entry = selectedPhoto();
            if (entry == null) {
                alertSink.show(Alert.AlertType.WARNING, "alert.title.warning",
                        "message.trend.no.photo.selected");
                return;
            }
            Dialog<Void> viewer = new Dialog<>();
            viewer.setTitle(util.DateFormats.display(entry.date()));
            StyleSupport.applyDialogStyles(viewer, ownerScene);
            ImageView imageView = new ImageView(new Image(entry.path().toUri().toString()));
            imageView.setPreserveRatio(true);
            imageView.setFitWidth(720);
            VBox content = new VBox(imageView);
            content.setPadding(new Insets(10));
            viewer.getDialogPane().setContent(content);
            viewer.getDialogPane().getButtonTypes().add(DialogButtons.close());
            viewer.showAndWait();
        });

        deleteButton.setOnAction(e -> {
            ProgressPhotoStore.PhotoEntry entry = selectedPhoto();
            if (entry == null) {
                alertSink.show(Alert.AlertType.WARNING, "alert.title.warning",
                        "message.trend.no.photo.selected");
                return;
            }
            Alert confirm = new Alert(Alert.AlertType.CONFIRMATION);
            StyleSupport.applyAlertStyles(confirm, ownerScene);
            confirm.setTitle(languageManager.getString("label.confirm.delete"));
            confirm.setHeaderText(null);
            confirm.setContentText(languageManager.getString("message.trend.delete.photo.confirm"));
            confirm.showAndWait().ifPresent(response -> {
                if (response == ButtonType.OK) {
                    ProgressPhotoStore.delete(plan.getName(), entry.path());
                    reloadPhotos();
                }
            });
        });

        box.getChildren().addAll(trendPane.getView(), loadTitle, loadChart, recoveryTitle, recoveryGrid,
                photosTitle, photoList, buttons);
        javafx.scene.control.ScrollPane scroll = new javafx.scene.control.ScrollPane(box);
        scroll.setFitToWidth(true);
        dialog.getDialogPane().setContent(scroll);
        dialog.getDialogPane().getButtonTypes().add(DialogButtons.close());
        dialog.getDialogPane().setPrefWidth(860);
        dialog.getDialogPane().setPrefHeight(780);
        reloadPhotos();
        dialog.showAndWait();
    }

    private void reloadPhotos() {
        photos = ProgressPhotoStore.list(plan.getName());
        List<String> lines = photos.stream()
                .map(entry -> util.DateFormats.display(entry.date()) + "  ·  " + entry.fileName())
                .toList();
        photoList.setItems(FXCollections.observableArrayList(lines));
    }

    private String recoveryColor(service.MuscleRecoveryEstimator.MuscleStatus status) {
        return switch (status.levelKey()) {
            case "recovery.recovered" -> "rgba(46,160,67,0.20)";
            case "recovery.recovering" -> "rgba(255,193,7,0.22)";
            case "recovery.recent" -> "rgba(220,53,69,0.20)";
            default -> "rgba(128,128,128,0.12)";
        };
    }

    private ProgressPhotoStore.PhotoEntry selectedPhoto() {
        int index = photoList.getSelectionModel().getSelectedIndex();
        return index >= 0 && index < photos.size() ? photos.get(index) : null;
    }
}
