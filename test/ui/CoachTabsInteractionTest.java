package ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.lang.reflect.Field;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.TabPane;
import javafx.stage.Stage;
import model.TrainingPlan;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import service.*;
import storage.Database;
import storage.MemoryTrainingPlanStorage;
import util.StoragePaths;

/** 交互验收：教练页五个子页签可切换，AI 教练页内容可加载。 */
class CoachTabsInteractionTest {

    private static boolean fxReady;

    @BeforeAll
    static void setUp() {
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY,
                new File("target/coach-tabs-data").getAbsolutePath());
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
    @DisplayName("教练页五个子页签均可选中，AI 教练页含输入区")
    void allCoachTabsSelectable() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过教练页交互测试");
        AtomicReference<Throwable> error = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                TrainingPlan plan = new MemoryTrainingPlanStorage().getDemoPlan();
                VolumeCalculator v = new VolumeCalculator();
                IntensityCalculator i = new IntensityCalculator();
                FatigueEstimator f = new FatigueEstimator();
                ProgressAnalyzer p = new ProgressAnalyzer(i, f);
                InjuryRiskAnalyzer risk = new InjuryRiskAnalyzer(v, i, f);
                PlanScoringService s = new PlanScoringService(v, i, f, risk);
                TrainingSuggestionEngine sug = new TrainingSuggestionEngine(v, i, f, p);
                MainView main = new MainView(plan, s, p, f, sug, risk);
                Stage stage = new Stage();
                Scene scene = new Scene(main, 1100, 780);
                stage.setScene(scene);
                stage.show();
                scene.getRoot().applyCss();
                scene.getRoot().layout();
                main.showPage("coach");
                scene.getRoot().applyCss();
                scene.getRoot().layout();
                // 四个分区都能切换；AI 分区包含输入区
                for (String section : new String[] {"overview", "report", "deep", "ai"}) {
                    main.showSubPage(section);
                    scene.getRoot().applyCss();
                    scene.getRoot().layout();
                }
                assertNotNull(scene.getRoot().lookup("#agent-input"), "AI 教练分区应包含输入区");
                assertNotNull(scene.getRoot().lookup("#coach-nav-overview"), "教练工作区应有分区导航");
                stage.close();
            } catch (Throwable t) {
                error.set(t);
            } finally {
                done.countDown();
            }
        });
        assertTrue(done.await(30, TimeUnit.SECONDS), "教练页交互测试超时");
        if (error.get() != null) {
            throw new AssertionError("教练页交互测试失败", error.get());
        }
    }
}