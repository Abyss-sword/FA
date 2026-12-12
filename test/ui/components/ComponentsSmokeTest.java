package ui.components;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import javafx.application.Platform;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import util.StoragePaths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 基础组件冒烟测试（M1-02）：在真实 JavaFX 工具包中构造 PageHeader / MetricCard /
 * SectionHeader / EmptyState / InlineError / ConfirmDialog，并断言文本、按钮、
 * 结果转换器与主题 token 解析。无显示环境自动跳过（参考 test/ui/MainViewSmokeTest）。
 *
 * <p>工具包生命周期说明：JavaFX 一个 JVM 只能启动/退出一次。MainViewSmokeTest 在
 * &#64;AfterAll 里会调用 Platform.exit；若本类在其之后执行，当前 JVM 无法重启工具包，
 * 此时用同一 classpath 启动 {@link ComponentsSmokeMain} 独立 JVM 执行同一套断言，
 * 避免本测试因执行顺序不同而永远被跳过。
 */
class ComponentsSmokeTest {

    private static boolean fxReady;
    private static boolean toolkitExited;

    @BeforeAll
    static void prepareToolkit() {
        configureIsolatedDataDir();
        CountDownLatch started = new CountDownLatch(1);
        try {
            Platform.startup(started::countDown);
            Platform.setImplicitExit(false);
        } catch (IllegalStateException alreadyStartedOrExited) {
            String message = String.valueOf(alreadyStartedOrExited.getMessage());
            if (message.contains("Platform.exit")) {
                // 同 JVM 中先执行的测试关闭了工具包，不能重启；改用独立 JVM 兜底。
                toolkitExited = true;
                return;
            }
            // 工具包已在运行（例如本类先执行、其它测试随后复用）。
            started.countDown();
        } catch (Throwable noDisplay) {
            return;
        }
        try {
            fxReady = started.await(15, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void componentsBuildAndBehave() throws Exception {
        if (fxReady) {
            AtomicReference<Throwable> error = new AtomicReference<>();
            CountDownLatch done = new CountDownLatch(1);
            Platform.runLater(() -> {
                try {
                    ComponentSmokeChecks.runAll();
                } catch (Throwable t) {
                    error.set(t);
                } finally {
                    done.countDown();
                }
            });
            if (!done.await(5, TimeUnit.SECONDS)) {
                // 工具包正在退出（其它测试的 Platform.exit 已排队）：此时 runLater 会被静默丢弃，
                // 无法在当前 JVM 重试；改用独立 JVM 兜底。
                fxReady = false;
                runInForkedJvm();
                return;
            }
            assertNull(error.get(), () -> "组件冒烟断言失败: " + error.get());
            return;
        }
        assumeTrue(toolkitExited, "当前环境无 JavaFX 显示，跳过组件冒烟测试");
        runInForkedJvm();
    }

    /** 工具包已退出时，用同一 classpath 启动短命 JVM 执行 {@link ComponentsSmokeMain}。 */
    private void runInForkedJvm() throws Exception {
        String javaHome = System.getProperty("java.home");
        String executable = isWindows() ? "java.exe" : "java";
        File javaBin = new File(new File(javaHome, "bin"), executable);
        assumeTrue(javaBin.isFile(), "找不到用于兜底执行的 java 可执行文件: " + javaBin);

        File logFile = File.createTempFile("components-smoke-", ".log");
        logFile.deleteOnExit();
        String tmpDir = System.getProperty("java.io.tmpdir", "target");
        String dataDir = new File(tmpDir, "ui-components-data-fork").getAbsolutePath();

        // surefire 在 Windows 上可能用 manifest-only booter JAR 启动测试 JVM（java.class.path 只剩该 JAR），
        // 此时优先用 surefire 提供的完整测试 classpath 系统属性，回退到常规 java.class.path。
        String classpath = System.getProperty("surefire.test.class.path");
        if (classpath == null || classpath.isBlank()) {
            classpath = System.getProperty("java.class.path");
        }

        ProcessBuilder builder = new ProcessBuilder(
                javaBin.getAbsolutePath(),
                "-Djava.io.tmpdir=" + tmpDir,
                "-Dfile.encoding=UTF-8",
                "-Dstdout.encoding=UTF-8",
                "-Dstderr.encoding=UTF-8",
                "-D" + StoragePaths.DATA_DIR_PROPERTY + "=" + dataDir,
                "-cp", classpath,
                ComponentsSmokeMain.class.getName());
        builder.redirectErrorStream(true);
        builder.redirectOutput(logFile);

        Process process = builder.start();
        boolean finished = process.waitFor(180, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
        }
        String output = Files.readString(logFile.toPath(), StandardCharsets.UTF_8);
        assertTrue(finished, "组件冒烟兜底 JVM 超时未结束");
        assertEquals(0, process.exitValue(), "组件冒烟兜底 JVM 失败，输出:\n" + output);
        assertTrue(output.contains("COMPONENTS_SMOKE_OK"),"兜底 JVM 未输出成功标记，输出:\n" + output);
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win");
    }

    /** 测试用隔离数据目录，避免 UIStyleManager/StoragePaths 触碰真实 %APPDATA%。 */
    private static void configureIsolatedDataDir() {
        String tmp = System.getProperty("java.io.tmpdir", "target");
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY,
                new File(tmp, "ui-components-data").getAbsolutePath());
        StoragePaths.resetForTesting();
    }
}