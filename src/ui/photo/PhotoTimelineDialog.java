package ui.photo;

import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DatePicker;
import javafx.scene.control.Dialog;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.Slider;
import javafx.scene.control.TextField;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import model.ProgressPhoto;
import model.TrainingPlan;
import service.PhotoTimelineService;
import ui.AlertSink;
import ui.StyleSupport;
import util.LanguageManager;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * M3/PH-01 照片时间轴对话框：本地加密照片的添加、时间轴、对比滑块、删除。
 *
 * <p>照片只经加密库读写；UI 不接触明文文件路径，删除会同时清理密文/缩略图/索引并提示备份保留。
 * 不提供任何外发入口，不推断体脂/体型评分。
 */
public final class PhotoTimelineDialog {

    private static final LanguageManager LANGUAGE = LanguageManager.getInstance();

    private PhotoTimelineDialog() {
    }

    /** 照片视角的本地化文本（数据库/模型只存枚举名）。 */
    private static String viewText(ProgressPhoto.View view) {
        return view == null ? "" : LANGUAGE.getString("photo.view." + view.name());
    }

    private static String text(String key) {
        return LANGUAGE.getString(key);
    }

    private static String format(String key, Object... args) {
        return java.text.MessageFormat.format(LANGUAGE.getString(key), args);
    }

    /** 对比窗口的照片摘要：日期 + 视角 + 拍摄条件（未记录时明确写未记录，不伪造条件）。 */
    private static String photoSummary(ProgressPhoto photo) {
        if (photo == null) {
            return "";
        }
        StringBuilder summary = new StringBuilder(
                format("photo.compare.summary", photo.date(), viewText(photo.view())));
        ProgressPhoto.Condition condition = photo.condition();
        if (condition == null || condition.isEmpty()) {
            summary.append(" · ").append(text("photo.condition.none"));
            return summary.toString();
        }
        List<String> parts = new ArrayList<>();
        if (condition.lighting() != null) {
            parts.add(format("photo.condition.lighting", condition.lighting()));
        }
        if (condition.angle() != null) {
            parts.add(format("photo.condition.angle", condition.angle()));
        }
        if (condition.distance() != null) {
            parts.add(format("photo.condition.distance", condition.distance()));
        }
        if (condition.note() != null) {
            parts.add(format("photo.condition.note", condition.note()));
        }
        if (parts.isEmpty()) {
            summary.append(" · ").append(text("photo.condition.none"));
        } else {
            summary.append(" · ").append(String.join(text("photo.condition.separator"), parts));
        }
        return summary.toString();
    }

    public static void show(Scene ownerScene, TrainingPlan plan, AlertSink alertSink) {
        Dialog<Void> dialog = new Dialog<>();
        dialog.setTitle(text("photo.timeline.title"));
        StyleSupport.applyDialogStyles(dialog, ownerScene);

        ComboBox<ProgressPhoto.View> viewBox = new ComboBox<>();
        viewBox.getItems().addAll(ProgressPhoto.View.values());
        viewBox.setValue(ProgressPhoto.View.FRONT);
        DatePicker datePicker = new DatePicker(LocalDate.now());
        TextField noteField = new TextField();
        noteField.setPromptText(text("photo.note.prompt"));
        Button add = new Button(text("photo.add"));
        add.getStyleClass().addAll("modern-button", "button-primary");
        Label viewLabel = new Label(text("photo.view.label"));
        Label dateLabel = new Label(text("photo.date.label"));
        // 标签、下拉框和按钮不允许被压窄；多出来的宽度让给备注输入框
        for (javafx.scene.layout.Region fixed : new javafx.scene.layout.Region[] {viewLabel, dateLabel, viewBox, add}) {
            fixed.setMinWidth(javafx.scene.layout.Region.USE_PREF_SIZE);
        }
        noteField.setMinWidth(60);
        datePicker.setPrefWidth(150);
        HBox.setHgrow(noteField, javafx.scene.layout.Priority.ALWAYS);
        HBox addRow = new HBox(8, viewLabel, viewBox, dateLabel, datePicker, noteField, add);
        addRow.setAlignment(Pos.CENTER_LEFT);

        ListView<ProgressPhoto> list = new ListView<>();
        list.setPrefHeight(260);
        list.setCellFactory(view -> new ListCell<>() {
            @Override
            protected void updateItem(ProgressPhoto item, boolean empty) {
                super.updateItem(item, empty);
                if (empty || item == null) {
                    setText(null);
                    setGraphic(null);
                    return;
                }
                setText(item.date() + "  ·  " + viewText(item.view())
                        + (item.note() == null || item.note().isBlank() ? "" : "  ·  " + item.note()));
                try {
                    byte[] bytes = PhotoTimelineService.loadThumbnailBytes(item.uuid());
                    ImageView thumb = new ImageView(new Image(new ByteArrayInputStream(bytes), 96, 96, true, true));
                    setGraphic(thumb);
                } catch (RuntimeException ex) {
                    setGraphic(new Label(text("photo.thumbnail.unavailable")));
                }
            }
        });

        Label hint = new Label(text("photo.hint"));
        hint.getStyleClass().add("label-info");
        hint.setWrapText(true);
        hint.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
        Button compare = new Button(text("photo.compare"));
        compare.getStyleClass().addAll("modern-button", "button-default");
        Button delete = new Button(text("photo.delete"));
        delete.getStyleClass().addAll("modern-button", "button-danger");
        Button refresh = new Button(text("photo.refresh"));
        refresh.getStyleClass().addAll("modern-button", "button-quiet");
        HBox actions = new HBox(8, compare, delete, refresh);

        Runnable reload = () -> {
            try {
                List<ProgressPhoto> photos = PhotoTimelineService.listAll();
                list.getItems().setAll(photos);
            } catch (RuntimeException ex) {
                alertSink.show(Alert.AlertType.ERROR, "alert.title.error",
                        "photo.load.failed", ex.getMessage());
            }
        };
        reload.run();

        add.setOnAction(event -> {
            FileChooser chooser = new FileChooser();
            chooser.setTitle(text("photo.chooser.title"));
            chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter(
                    text("photo.chooser.filter"), "*.jpg", "*.jpeg", "*.png", "*.bmp", "*.gif"));
            File file = chooser.showOpenDialog(ownerScene == null ? null : ownerScene.getWindow());
            if (file == null) {
                return;
            }
            try {
                PhotoTimelineService.addPhoto(datePicker.getValue(), viewBox.getValue(),
                        new ProgressPhoto.Condition(null, null, null, noteField.getText()),
                        file.toPath(), noteField.getText());
                noteField.clear();
                reload.run();
            } catch (RuntimeException ex) {
                alertSink.show(Alert.AlertType.ERROR, "alert.title.error",
                        "photo.save.failed", ex.getMessage());
            }
        });
        compare.setOnAction(event -> {
            List<ProgressPhoto> selected = list.getSelectionModel().getSelectedItems();
            if (selected.size() != 2) {
                alertSink.show(Alert.AlertType.WARNING, "alert.title.warning",
                        "photo.compare.select.two");
                return;
            }
            try {
                showCompare(selected.get(0), selected.get(1));
            } catch (RuntimeException ex) {
                alertSink.show(Alert.AlertType.ERROR, "alert.title.error",
                        "photo.decrypt.failed", ex.getMessage());
            }
        });
        delete.setOnAction(event -> {
            ProgressPhoto selected = list.getSelectionModel().getSelectedItem();
            if (selected == null) {
                return;
            }
            Alert confirm = new Alert(Alert.AlertType.CONFIRMATION,
                    format("photo.delete.confirm", selected.date()), ButtonType.OK, ButtonType.CANCEL);
            confirm.setHeaderText(text("photo.delete.title"));
            confirm.showAndWait().filter(ButtonType.OK::equals).ifPresent(ok -> {
                try {
                    PhotoTimelineService.delete(selected.uuid());
                    reload.run();
                    alertSink.show(Alert.AlertType.INFORMATION, "alert.title.info",
                            "photo.delete.done");
                } catch (RuntimeException ex) {
                    alertSink.show(Alert.AlertType.ERROR, "alert.title.error",
                            "photo.delete.failed", ex.getMessage());
                }
            });
        });
        refresh.setOnAction(event -> reload.run());

        VBox content = new VBox(10, addRow, hint, list, actions);
        content.setPadding(new Insets(12));
        content.setPrefWidth(760);
        DialogPane pane = dialog.getDialogPane();
        pane.setContent(content);
        pane.getButtonTypes().add(ButtonType.CLOSE);
        dialog.showAndWait();
    }

    private static void showCompare(ProgressPhoto first, ProgressPhoto second) {
        PhotoTimelineService.PhotoComparison comparison = PhotoTimelineService.compare(
                first.uuid(), second.uuid());
        ImageView before = new ImageView(new Image(new ByteArrayInputStream(comparison.firstImage()),
                420, 560, true, true));
        ImageView after = new ImageView(new Image(new ByteArrayInputStream(comparison.secondImage()),
                420, 560, true, true));
        StackPane stack = new StackPane(before, after);
        stack.setPrefSize(420, 560);
        javafx.scene.shape.Rectangle clip = new javafx.scene.shape.Rectangle(420 * 0.5, 560);
        after.setClip(clip);
        Slider slider = new Slider(0, 1, 0.5);
        slider.valueProperty().addListener((obs, oldValue, newValue) ->
                clip.setWidth(420 * newValue.doubleValue()));
        Label summary = new Label(format("photo.compare.detail", photoSummary(first), photoSummary(second)));
        summary.setWrapText(true);
        Dialog<Void> dialog = new Dialog<>();
        dialog.setTitle(text("photo.compare.title"));
        DialogPane pane = dialog.getDialogPane();
        pane.setContent(new VBox(8, summary, stack, new HBox(8, new Label(text("photo.compare.before")),
                slider, new Label(text("photo.compare.after")))));
        pane.getButtonTypes().add(ButtonType.CLOSE);
        dialog.showAndWait();
    }
}