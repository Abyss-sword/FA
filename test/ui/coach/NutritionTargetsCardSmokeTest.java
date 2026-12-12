package ui.coach;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import intelligence.nutrition.NutritionAssessment;
import intelligence.nutrition.NutritionDecision;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;
import model.BodyMeasurement;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.BodyDataStorage;
import storage.Database;
import util.LanguageManager;
import util.StoragePaths;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * M3 收口 UI 冒烟：营养目标卡片在真实 JavaFX 工具包内构造/刷新。
 *
 * <p>覆盖诚实化路径：没有体重记录时结论为 INSUFFICIENT、不显示虚构目标、不假设默认体重；
 * 记录体重后「重新计算」给出冷启动初始估计（明确标注非趋势校准、非医学处方）。</p>
 */
class NutritionTargetsCardSmokeTest {

    @TempDir
    static Path tempDir;

    private static boolean fxReady;

    @BeforeAll
    static void setUp() {
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, tempDir.resolve("data").toString());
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
    @DisplayName("无体重→INSUFFICIENT；记录体重并重新计算→初始估计（非处方）")
    void missingWeightThenRecalculate() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过营养目标卡冒烟测试");
        runOnFxThread(() -> {
            NutritionTargetsCard card = new NutritionTargetsCard();
            VBox root = card.getView();
            Scene scene = new Scene(root, 1100, 700);
            root.applyCss();
            root.layout();

            NutritionAssessment missing = card.getLastAssessment();
            assertNotNull(missing, "构造后应有评估结果");
            assertEquals(NutritionDecision.INSUFFICIENT, missing.decision(),
                    "无体重时必须返回 INSUFFICIENT");
            assertNull(missing.targets(), "数据不足时不得生成目标数值");
            String missingTexts = allText(root);
            assertTrue(missingTexts.contains(text("coach.nutrition.insufficient.title")),
                    "应显示缺少体重的明确说明：" + missingTexts);
            assertTrue(missingTexts.contains(text("coach.nutrition.insufficient.description")),
                    "应说明不假设默认体重");
            assertTrue(missingTexts.contains(text("coach.nutrition.no.weight")),
                    "应显示暂无体重记录");
            assertTrue(root.lookupAll(".fa-metric-card").isEmpty(),
                    "数据不足时不应显示任何目标指标卡（避免把缺失显示为 0）");

            BodyMeasurement measurement = new BodyMeasurement(LocalDate.now());
            measurement.setWeight(82.5);
            assertTrue(new BodyDataStorage().saveBodyData(measurement) > 0,
                    "测试前置：体重应写入成功");

            Button recalculate = findButton(root, text("coach.nutrition.recalculate"));
            assertNotNull(recalculate, "应提供重新计算按钮");
            recalculate.fire();
            root.applyCss();
            root.layout();

            NutritionAssessment estimate = card.getLastAssessment();
            assertNotNull(estimate, "重新计算后应有评估结果");
            assertEquals(NutritionDecision.INITIAL_ESTIMATE, estimate.decision(),
                    "有体重的冷启动应给出初始估计");
            assertNotNull(estimate.targets(), "初始估计应包含目标数值");
            assertTrue(estimate.targets().caloriesKcal() > 0, "目标热量应为正数");
            assertTrue(estimate.targets().initialEstimate(), "必须标记为初始估计");
            String texts = allText(root);
            assertTrue(texts.contains(text("coach.nutrition.decision.INITIAL_ESTIMATE")),
                    "应显示初始估计结论：" + texts);
            assertTrue(texts.contains(text("coach.nutrition.initial.note")),
                    "应说明初始估计未结合趋势校准且不是处方");
            assertTrue(root.lookupAll(".fa-metric-card").size() >= 4, "应显示热量/蛋白/脂肪/碳水指标卡");
            assertTrue(texts.contains(estimate.algorithmVersion()), "应显示算法版本");
            assertTrue(texts.contains(text("coach.common.completeness." + estimate.dataCompleteness().name())),
                    "应显示数据充分度");
            assertNotNull(scene.getRoot());
        });
    }

    private static void runOnFxThread(Runnable body) throws Exception {
        AtomicReference<Throwable> error = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                body.run();
            } catch (Throwable t) {
                error.set(t);
            } finally {
                done.countDown();
            }
        });
        assertTrue(done.await(30, TimeUnit.SECONDS), "JavaFX 线程任务超时");
        if (error.get() != null) {
            throw new AssertionError("营养目标卡冒烟失败", error.get());
        }
    }

    private static String allText(Parent root) {
        StringBuilder builder = new StringBuilder();
        for (Node node : root.lookupAll(".label")) {
            if (node instanceof Label label && label.getText() != null) {
                builder.append(label.getText()).append('\n');
            }
        }
        return builder.toString();
    }

    private static Button findButton(Parent root, String labelText) {
        for (Node node : root.lookupAll(".button")) {
            if (node instanceof Button button && labelText.equals(button.getText())) {
                return button;
            }
        }
        return null;
    }

    private static String text(String key) {
        return LanguageManager.getInstance().getString(key);
    }
}