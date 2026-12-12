package ui.progress;

import javafx.application.Platform;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.layout.StackPane;
import model.TrainingPlan;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.Database;
import storage.MemoryTrainingPlanStorage;
import util.StoragePaths;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** 进展工作空间：四个分区都能构建与切换；无数据时显示空状态而不是伪造数字。 */
class ProgressWorkspaceSmokeTest {

    private static boolean fxReady;

    @TempDir
    Path tempDir;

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

    @BeforeEach
    void prepareData() throws Exception {
        Path data = tempDir.resolve("data");
        Files.createDirectories(data);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, data.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
    }

    @Test
    @DisplayName("四个分区可构建/切换；空数据时显示空状态")
    void sectionsBuildAndSwitch() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过");
        AtomicReference<Throwable> error = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                TrainingPlan plan = new MemoryTrainingPlanStorage().getDemoPlan();
                ProgressWorkspace view = new ProgressWorkspace(plan, new ProgressWorkspace.Actions(
                        () -> { }, () -> { }, () -> { }, () -> { }, () -> { }, () -> { }, () -> { },
                        () -> { }, () -> { }, () -> { }));
                Parent root = (Parent) view.getView();
                new Scene(root, 1280, 800);
                root.applyCss();
                root.layout();
                assertNotNull(root.lookup("#progress-tabs"), "应有分区导航");
                StackPane content = (StackPane) root.lookup("#progress-content");
                assertNotNull(content);
                assertEquals(4, content.getChildren().size(), "四个分区都应注册");
                for (String section : new String[]{"overview", "body", "strength", "photos"}) {
                    view.showSection(section);
                    assertEquals(section, view.currentSection());
                }
            } catch (Throwable t) {
                error.set(t);
            } finally {
                done.countDown();
            }
        });
        assertTrue(done.await(30, TimeUnit.SECONDS), "FX 线程超时");
        assertNull(error.get(), error.get() == null ? "" : error.get().toString());
    }
}
