package ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.util.List;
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
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;
import javafx.stage.Window;
import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSet;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import storage.Database;
import util.StoragePaths;

/** M4.5 硬化：训练记录表单预填并点击确认。 */
class TrainingFormInteractionTest {

    private static boolean fxReady;

    @BeforeAll
    static void startToolkit() throws Exception {
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY,
                new File("target/training-form-data").getAbsolutePath());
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
    @DisplayName("训练记录表单：预填动作组后点击确认返回结果")
    void confirmsPrefilledTrainingForm() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过");
        AtomicReference<Throwable> error = new AtomicReference<>();
        AtomicReference<Optional<TrainingSessionDialog.Result>> resultRef = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                Stage stage = new Stage();
                Scene scene = new Scene(new StackPane(), 400, 300);
                stage.setScene(scene); stage.show();
                TrainingPlan plan = new TrainingPlan("表单计划");
                Exercise bench = new Exercise("卧推", MuscleGroup.CHEST, ExerciseType.WEIGHTED);
                plan.addExercise(bench);
                List<TrainingRecord> prefill = List.of(TrainingRecord.forPlanning(bench,
                        List.of(new TrainingSet(60, 8), new TrainingSet(62.5, 6))));
                Platform.runLater(() -> {
                    try {
                        Window dialog = findDialog();
                        assertNotNull(dialog, "训练记录对话框应打开");
                        DialogPane pane = (DialogPane) dialog.getScene().getRoot();
                        ((Button) pane.lookupButton(ButtonType.OK)).fire();
                    } catch (Throwable t) { error.set(t); }
                });
                resultRef.set(TrainingSessionDialog.showWithPrefill(scene, plan, prefill,
                        (Alert.AlertType type, String title, String message, Object... args) -> { }));
                stage.close();
            } catch (Throwable t) { error.set(t); } finally { latch.countDown(); }
        });
        latch.await(30, TimeUnit.SECONDS);
        if (error.get() != null) throw new AssertionError(error.get());
        assertNotNull(resultRef.get());
        TrainingSessionDialog.Result result = resultRef.get().orElseThrow();
        assertEquals(1, result.records().size());
        assertEquals(2, result.records().get(0).getSets().size());
    }

    private static Window findDialog() {
        for (Window window : Window.getWindows()) {
            if (window.isShowing() && window.getScene() != null
                    && window.getScene().getRoot() instanceof DialogPane) return window;
        }
        return null;
    }
}
