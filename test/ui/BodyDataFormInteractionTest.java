package ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.DialogPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;
import javafx.stage.Window;
import model.BodyMeasurement;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import storage.BodyDataStorage;
import storage.Database;
import util.StoragePaths;

/** M4.5 硬化：身体数据表单填写→确认→保存。 */
class BodyDataFormInteractionTest {

    private static boolean fxReady;

    @BeforeAll
    static void startToolkit() throws Exception {
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY,
                new File("target/body-form-data").getAbsolutePath());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        CountDownLatch latch = new CountDownLatch(1);
        try {
            Platform.startup(latch::countDown);
            Platform.setImplicitExit(false);
        } catch (IllegalStateException already) {
            latch.countDown();
        } catch (Throwable noDisplay) {
            fxReady = false;
            return;
        }
        fxReady = latch.await(15, TimeUnit.SECONDS);
    }

    @Test
    @DisplayName("身体数据表单：填写体重并点击确定后返回并保存")
    void savesBodyWeightThroughForm() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过");
        AtomicReference<Throwable> error = new AtomicReference<>();
        AtomicReference<Optional<BodyMeasurement>> resultRef = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                Stage stage = new Stage();
                Scene scene = new Scene(new StackPane(), 400, 300);
                stage.setScene(scene);
                stage.show();
                Platform.runLater(() -> {
                    try {
                        Window dialog = findDialog();
                        assertNotNull(dialog, "身体数据对话框应打开");
                        TextField weight = (TextField) dialog.getScene().getRoot().lookup("#body-weight");
                        assertNotNull(weight);
                        weight.setText("70.5");
                        DialogPane pane = (DialogPane) dialog.getScene().getRoot();
                        ((Button) pane.lookupButton(ButtonType.OK)).fire();
                    } catch (Throwable t) { error.set(t); }
                });
                resultRef.set(BodyDataEntryDialog.show(scene, false,
                        (Alert.AlertType type, String title, String message, Object... args) -> { }));
                stage.close();
            } catch (Throwable t) { error.set(t); } finally { latch.countDown(); }
        });
        latch.await(30, TimeUnit.SECONDS);
        if (error.get() != null) throw new AssertionError(error.get());
        assertNotNull(resultRef.get());
        BodyMeasurement measurement = resultRef.get().orElseThrow();
        new BodyDataStorage().saveBodyData(measurement);
        assertEquals(70.5, new BodyDataStorage().getLatestBodyData().getWeight(), 1e-9);
    }

    private static Window findDialog() {
        for (Window window : Window.getWindows()) {
            if (window.isShowing() && window.getScene() != null
                    && window.getScene().getRoot().lookup("#body-weight") != null) return window;
        }
        return null;
    }
}
