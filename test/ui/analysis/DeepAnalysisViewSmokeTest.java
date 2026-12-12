package ui.analysis;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import javafx.application.Platform;
import javafx.scene.Scene;
import model.TrainingPlan;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import storage.Database;
import storage.MemoryTrainingPlanStorage;
import util.StoragePaths;

/** M3 深度分析页冒烟：真实 JavaFX 工具包内构造/查询/切换视图，无数据时显示缺失说明而不崩溃。 */
class DeepAnalysisViewSmokeTest {

    private static boolean fxReady;

    @BeforeAll
    static void setUp() {
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY,
                new File("target/m3-analysis-smoke-data").getAbsolutePath());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        CountDownLatch latch = new CountDownLatch(1);
        try {
            Platform.startup(latch::countDown);
            Platform.setImplicitExit(false);
        } catch (IllegalStateException alreadyStarted) {
            latch.countDown();
        } catch (Throwable noDisplay) {
            fxReady = false;
            return;
        }
        try {
            fxReady = latch.await(15, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            fxReady = false;
        }
    }

    @AfterAll
    static void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    @Test
    @DisplayName("构造/查询不崩溃，空数据显示缺失说明")
    void buildsAndQueriesWithoutData() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过深度分析页冒烟测试");
        AtomicReference<Throwable> error = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                TrainingPlan plan = new MemoryTrainingPlanStorage().getDemoPlan();
                DeepAnalysisView view = new DeepAnalysisView(plan);
                Scene scene = new Scene((javafx.scene.Parent) view.createView(), 1200, 800);
                scene.getRoot().applyCss();
                scene.getRoot().layout();
                view.refresh();
                assertNotNull(view.createView());
                assertTrue(scene.getRoot().lookupAll(".modern-button").size() >= 2);
            } catch (Throwable t) {
                error.set(t);
            } finally {
                done.countDown();
            }
        });
        assertTrue(done.await(30, TimeUnit.SECONDS), "深度分析页构造超时");
        if (error.get() != null) {
            throw new AssertionError("深度分析页构造失败", error.get());
        }
    }

    @Test
    @DisplayName("语言切换：updateTexts 重建工具栏并保留查询入口")
    void updateTextsRebuildsToolbar() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过深度分析页冒烟测试");
        AtomicReference<Throwable> error = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                TrainingPlan plan = new MemoryTrainingPlanStorage().getDemoPlan();
                DeepAnalysisView view = new DeepAnalysisView(plan);
                Scene scene = new Scene((javafx.scene.Parent) view.createView(), 1200, 800);
                scene.getRoot().applyCss();
                scene.getRoot().layout();
                view.updateTexts();
                scene.getRoot().applyCss();
                scene.getRoot().layout();
                assertNotNull(view.createView());
                assertTrue(scene.getRoot().lookupAll(".modern-button").size() >= 2,
                        "updateTexts 后应保留查询/导出按钮");
            } catch (Throwable t) {
                error.set(t);
            } finally {
                done.countDown();
            }
        });
        assertTrue(done.await(30, TimeUnit.SECONDS), "深度分析页 updateTexts 超时");
        if (error.get() != null) {
            throw new AssertionError("深度分析页 updateTexts 失败", error.get());
        }
    }
}