package ui.motion;

import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import util.AppPreferences;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** 3.2.2 动效硬化：真实高度折叠、减少动态效果终止并恢复终态。 */
class MotionLifecycleTest {

    private static boolean fxReady;

    @BeforeAll
    static void startToolkit() throws Exception {
        try {
            CountDownLatch latch = new CountDownLatch(1);
            Platform.startup(latch::countDown);
            fxReady = latch.await(10, TimeUnit.SECONDS);
            Platform.setImplicitExit(false);
        } catch (IllegalStateException alreadyStarted) {
            fxReady = true;
        }
    }

    private static void runOnFx(FxBody body) throws Exception {
        assertTrue(fxReady, "当前环境无 JavaFX 显示");
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Platform.runLater(() -> {
            try {
                body.run();
            } catch (Throwable t) {
                failure.set(t);
            } finally {
                done.countDown();
            }
        });
        assertTrue(done.await(15, TimeUnit.SECONDS), "FX 操作超时");
        if (failure.get() != null) {
            throw new AssertionError(failure.get());
        }
    }

    @Test
    @DisplayName("折叠按真实高度与裁剪收展，结束后约束复原")
    void collapseChangesHeightAndClip() throws Exception {
        VBox section = new VBox(new Label("蛋白"), new Label("碳水"), new Label("脂肪"));
        section.setPrefHeight(126);
        runOnFx(() -> {
            VBox root = new VBox(8, new Label("饮食"), section);
            Stage stage = new Stage();
            stage.setScene(new Scene(root, 640, 480));
            stage.show();
            root.applyCss();
            root.layout();
            Motion.collapse(section, false);
        });
        Thread.sleep(400);
        runOnFx(() -> {
            assertFalse(section.isVisible(), "折叠完成后应真正隐藏");
            assertFalse(section.isManaged(), "隐藏后不占布局");
            assertTrue(section.getOpacity() == 1.0, "隐藏完成后透明度应复位");
            assertNull(section.getClip(), "动画结束后清理裁剪");
        });
        runOnFx(() -> Motion.collapse(section, true));
        Thread.sleep(400);
        runOnFx(() -> {
            assertTrue(section.isVisible(), "展开后可见");
            assertTrue(section.isManaged(), "展开后参与布局");
            assertTrue(section.getHeight() > 20, "展开后应有真实高度，而不是只改透明度");
            assertEquals(1.0, section.getOpacity(), 1e-6);
        });
    }

    @Test
    @DisplayName("减少动态效果：终止运行中的动画并立即回到终态")
    void reducedMotionFinishesRunningAnimations() throws Exception {
        VBox card = new VBox(new Label("测试"));
        runOnFx(() -> {
            VBox root = new VBox(card);
            Stage stage = new Stage();
            stage.setScene(new Scene(root, 640, 480));
            stage.show();
            root.applyCss();
            root.layout();
            Motion.pageIn(card);
            assertTrue(card.getOpacity() < 1.0, "动画应先进入中间态");
            Motion.setReducedMotion(true);
            assertEquals(1.0, card.getOpacity(), 1e-6, "开启减少动效应立即到终态");
            assertEquals(0.0, card.getTranslateY(), 1e-6);
            Motion.collapse(card, false);
            assertFalse(card.isVisible(), "折叠隐藏的终态也应是隐藏");
            Motion.setReducedMotion(false);
            AppPreferences.remove(Motion.REDUCED_MOTION_KEY);
        });
    }

    @Test
    @DisplayName("连续触发不同动效后 finishAll 到稳定终态，不残留半动画")
    void rapidTriggersEndInStableState() throws Exception {
        VBox card = new VBox(new Label("连续操作"));
        runOnFx(() -> {
            VBox root = new VBox(card);
            Stage stage = new Stage();
            stage.setScene(new Scene(root, 640, 480));
            stage.show();
            root.applyCss();
            root.layout();
            Motion.pageIn(card);
            Motion.detailIn(card);
            Motion.pulse(card);
            Motion.collapse(card, false);
            Motion.finishAll();
            assertFalse(card.isVisible(), "最后一次折叠的终态应隐藏");
            assertEquals(1.0, card.getOpacity(), 1e-6);
            assertEquals(0.0, card.getTranslateX(), 1e-6);
            assertEquals(0.0, card.getTranslateY(), 1e-6);
            assertEquals(1.0, card.getScaleX(), 1e-6);
        });
    }

    @FunctionalInterface
    private interface FxBody {
        void run() throws Exception;
    }
}
