package ui.components;

import java.io.File;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import javafx.application.Platform;
import util.StoragePaths;

/**
 * 组件冒烟的独立 JVM 入口（仅测试使用）。
 *
 * <p>当同一测试 JVM 的工具包已被其它测试（如 MainViewSmokeTest 的 @AfterAll）关闭时，
 * JavaFX 不能再重启；{@link ComponentsSmokeTest} 用同一 classpath 启动本入口执行同一套检查。
 * 成功时输出 {@code COMPONENTS_SMOKE_OK} 并以 0 退出，失败打印堆栈并以非 0 退出。
 */
public final class ComponentsSmokeMain {

    private ComponentsSmokeMain() {
    }

    public static void main(String[] args) throws Exception {
        configureIsolatedDataDir();

        CountDownLatch started = new CountDownLatch(1);
        try {
            Platform.startup(started::countDown);
        } catch (IllegalStateException alreadyStarted) {
            started.countDown();
        } catch (Throwable noDisplay) {
            System.err.println("JavaFX 工具包不可用: " + noDisplay);
            System.exit(2);
        }
        if (!started.await(15, TimeUnit.SECONDS)) {
            System.err.println("JavaFX 启动超时");
            System.exit(2);
        }

        Throwable[] failure = new Throwable[1];
        CountDownLatch done = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                ComponentSmokeChecks.runAll();
            } catch (Throwable t) {
                failure[0] = t;
            } finally {
                done.countDown();
            }
        });
        if (!done.await(30, TimeUnit.SECONDS)) {
            System.err.println("组件检查超时");
            System.exit(3);
        }
        if (failure[0] != null) {
            failure[0].printStackTrace();
            System.exit(1);
        }
        System.out.println("COMPONENTS_SMOKE_OK");
        Platform.exit();
        System.exit(0);
    }

    /** 测试用隔离数据目录，避免 UIStyleManager/StoragePaths 触碰真实 %APPDATA%。 */
    private static void configureIsolatedDataDir() {
        String tmp = System.getProperty("java.io.tmpdir", "target");
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY,
                new File(tmp, "ui-components-data").getAbsolutePath());
        StoragePaths.resetForTesting();
    }
}