package ui;

import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.layout.HBox;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import util.StoragePaths;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** 提示条内容：成功/出错有各自的色条；带操作时有一个按钮，点一次执行一次。 */
class ToastTest {

    private static boolean fxReady;

    @BeforeAll
    static void startToolkit() throws Exception {
        // 提示条本身不读数据，但前一个测试类可能已把数据目录属性清掉；显式指到测试目录，不碰真实数据
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY,
                new java.io.File("target/toast-test-data").getAbsolutePath());
        StoragePaths.resetForTesting();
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
    @DisplayName("带撤销的提示条：有操作按钮，点击后执行回调")
    void actionToastRunsCallbackOnce() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过");
        AtomicInteger undone = new AtomicInteger();
        AtomicReference<Throwable> error = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                HBox box = Toast.buildContent(Toast.Kind.SUCCESS, "已删除「鸡胸肉」", "撤销",
                        undone::incrementAndGet, null);
                assertTrue(box.getStyleClass().contains("app-toast"));
                assertNotNull(box.lookup(".app-toast-bar-success"), "成功提示应有成功色条");
                Button action = null;
                for (Node child : box.getChildren()) {
                    if (child instanceof Button button) {
                        action = button;
                    }
                }
                assertNotNull(action, "带操作的提示条应有按钮");
                assertEquals("撤销", action.getText());
                action.fire();
                assertEquals(1, undone.get(), "点击撤销应执行一次回调");
            } catch (Throwable t) {
                error.set(t);
            } finally {
                latch.countDown();
            }
        });
        assertTrue(latch.await(20, TimeUnit.SECONDS));
        if (error.get() != null) {
            throw new AssertionError(error.get());
        }
    }

    @Test
    @DisplayName("出错提示用危险色条；普通提示没有色条也没有按钮")
    void errorAndInfoVariants() throws Exception {
        assumeTrue(fxReady, "当前环境无 JavaFX 显示，跳过");
        AtomicReference<Throwable> error = new AtomicReference<>();
        CountDownLatch latch = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                HBox failed = Toast.buildContent(Toast.Kind.ERROR, "保存失败", null, null, null);
                assertNotNull(failed.lookup(".app-toast-bar-error"), "出错提示应有危险色条");
                HBox info = Toast.buildContent(Toast.Kind.INFO, "已恢复上次未完成的训练", null, null, null);
                assertNull(info.lookup(".app-toast-bar"), "普通提示不带色条");
                assertEquals(1, info.getChildren().size(), "普通提示只有文案");
            } catch (Throwable t) {
                error.set(t);
            } finally {
                latch.countDown();
            }
        });
        assertTrue(latch.await(20, TimeUnit.SECONDS));
        if (error.get() != null) {
            throw new AssertionError(error.get());
        }
    }
}
