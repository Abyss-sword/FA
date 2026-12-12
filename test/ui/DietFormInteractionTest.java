package ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.TextField;
import javafx.stage.Stage;
import javafx.stage.Window;
import model.DietEntry;
import model.TrainingPlan;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import service.FatigueEstimator;
import service.InjuryRiskAnalyzer;
import service.IntensityCalculator;
import service.PlanScoringService;
import service.ProgressAnalyzer;
import service.TrainingSuggestionEngine;
import service.VolumeCalculator;
import storage.Database;
import storage.DietStorage;
import storage.MemoryTrainingPlanStorage;
import util.StoragePaths;

/** M4.5 硬化：通过真实 JavaFX 表单控件完成「记录饮食」并校验持久化。 */
class DietFormInteractionTest {

    private static boolean fxReady;

    @TempDir
    Path tempDir;

    @BeforeEach
    void prepareData() throws Exception {
        Path data = tempDir.resolve("data");
        Files.createDirectories(data);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, data.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
    }

    @BeforeAll
    static void startToolkit() throws Exception {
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

    @AfterAll
    static void tearDown() {
    }

    @Test
    @DisplayName("记录饮食表单：填写名称/热量并点击添加后写入数据库")
    void addsDietThroughForm() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过");
        AtomicReference<Throwable> error = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                TrainingPlan plan = new MemoryTrainingPlanStorage().getDemoPlan();
                VolumeCalculator volume = new VolumeCalculator();
                IntensityCalculator intensity = new IntensityCalculator();
                FatigueEstimator fatigue = new FatigueEstimator();
                InjuryRiskAnalyzer risk = new InjuryRiskAnalyzer(volume, intensity, fatigue);
                ProgressAnalyzer progress = new ProgressAnalyzer(intensity, fatigue);
                PlanScoringService scoring = new PlanScoringService(volume, intensity, fatigue, risk);
                TrainingSuggestionEngine suggestion = new TrainingSuggestionEngine(
                        volume, intensity, fatigue, progress);
                MainView view = new MainView(plan, scoring, progress, fatigue, suggestion, risk);
                Scene scene = new Scene(view, 1440, 900);
                Stage stage = new Stage();
                stage.setScene(scene);
                stage.show();
                Button logDiet = findButton(scene.getRoot(), "记录饮食");
                assertNotNull(logDiet, "今日页应有记录饮食按钮");
                Platform.runLater(() -> {
                    try {
                        Window dialog = findDietDialog();
                        assertNotNull(dialog, "记录饮食对话框应打开");
                        TextField name = (TextField) dialog.getScene().getRoot().lookup("#diet-name");
                        TextField calories = (TextField) dialog.getScene().getRoot().lookup("#diet-calories");
                        assertNotNull(name); assertNotNull(calories);
                        name.setText("合成燕麦");
                        calories.setText("321");
                        ((Button) dialog.getScene().getRoot().lookup("#diet-add")).fire();
                        dialog.hide();
                    } catch (Throwable t) {
                        error.set(t);
                    }
                });
                logDiet.fire();
                stage.close();
        } catch (Throwable t) {
                error.set(t);
            } finally {
                latch.countDown();
            }
        });
        latch.await(30, TimeUnit.SECONDS);
        if (error.get() != null) {
            throw new AssertionError(error.get());
        }
        List<DietEntry> entries = new DietStorage().entriesOn(LocalDate.now());
        assertEquals(1, entries.size(), "表单添加应写入 1 条饮食记录");
        assertEquals("合成燕麦", entries.get(0).name());
        assertEquals(321.0, entries.get(0).calories(), 1e-9);
    }

    private static Button findButton(Node root, String text) {
        for (Node node : root.lookupAll(".button")) {
            if (node instanceof Button button && text.equals(button.getText())) {
                return button;
            }
        }
        return null;
    }

    private static Window findDietDialog() {
        for (Window window : Window.getWindows()) {
            if (window.isShowing() && window.getScene() != null
                    && window.getScene().getRoot().lookup("#diet-name") != null) {
                return window;
            }
        }
        return null;
    }
}
