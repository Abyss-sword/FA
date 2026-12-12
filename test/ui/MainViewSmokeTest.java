package ui;

import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.stage.Stage;
import model.TrainingPlan;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import service.FatigueEstimator;
import service.InjuryRiskAnalyzer;
import service.IntensityCalculator;
import service.PlanScoringService;
import service.ProgressAnalyzer;
import service.TrainingSuggestionEngine;
import service.VolumeCalculator;
import storage.Database;
import storage.MemoryTrainingPlanStorage;
import util.StoragePaths;

import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * JavaFX 界面冒烟测试：在真实 JavaFX 工具包中构造主界面，验证核心按钮与场景图可正常构建。
 *
 * <p>无显示环境（CI headless）下自动跳过，不会阻塞构建。
 */
class MainViewSmokeTest {

    private static boolean fxReady;

    @BeforeAll
    static void startToolkit() throws Exception {
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY,
                System.getProperty("java.io.tmpdir", "target") + "/ui-smoke-data");
        StoragePaths.resetForTesting();
        // 同一 surefire fork 里其他 UI 测试可能已初始化过数据库；切换数据目录后必须重置并初始化，
        // 否则本测试会读到旧目录的 schema（缺 v8+ 表）而失败。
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
        fxReady = latch.await(15, TimeUnit.SECONDS);
    }

    @AfterAll
    static void tearDown() {
        // 不调用 Platform.exit：同一 surefire fork 里后续 JavaFX 冒烟测试还要复用工具包；
        // surefire booter 结束时会自行退出 JVM。
    }

    @Test
    void mainViewBuildsWithCoreButtons() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过 UI 冒烟测试");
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
                Stage stage = new Stage();
                stage.setScene(new Scene(view, 1000, 700));
                stage.show();

                Set<javafx.scene.Node> buttons = view.lookupAll(".modern-button");
                assertTrue(buttons.size() >= 10, "主界面应包含至少 10 个功能按钮，实际=" + buttons.size());
                boolean hasStartLive = buttons.stream()
                        .filter(node -> node instanceof Button)
                        .map(node -> ((Button) node).getText())
                        .anyMatch(text -> text != null && !text.isBlank());
                assertTrue(hasStartLive, "功能按钮应有文本");
                stage.close();
            } catch (Throwable t) {
                error.set(t);
            } finally {
                latch.countDown();
            }
        });
        assertTrue(latch.await(30, TimeUnit.SECONDS), "主界面构造超时");
        assertNull(error.get(), error.get() == null ? "" : error.get().toString());
    }
}
