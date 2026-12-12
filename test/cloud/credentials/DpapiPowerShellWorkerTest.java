package application.cloud.credentials;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import application.cloud.CloudTokens;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 常驻 DPAPI worker 生命周期/并发/故障恢复测试（3.4-C C5）。
 *
 * <p>放在 {@code test/cloud/credentials/} 但声明 {@code application.cloud.credentials} 包：
 * 本任务只允许改 {@code test/cloud/credentials/**}，同时需要访问 worker 的包内测试钩子
 * （不把它们暴露成公开 API）。</p>
 */
class DpapiPowerShellWorkerTest {

    private static final String ACCOUNT_A =
            "https://127.0.0.1:8180/realms/fitnessanalyzer|worker-subject-a";

    @TempDir
    Path tempDir;

    private Path tokenRoot;
    private WindowsDpapiCloudTokenStore store;

    @BeforeEach
    void setUp() {
        Assumptions.assumeTrue(isWindows(), "Windows DPAPI worker 测试仅在 Windows 运行");
        tokenRoot = tempDir.resolve("secure-tokens");
        System.setProperty(WindowsDpapiCloudTokenStore.TOKEN_DIR_PROPERTY, tokenRoot.toString());
        System.clearProperty(WindowsDpapiCloudTokenStore.POWERSHELL_PROPERTY);
        store = new WindowsDpapiCloudTokenStore();
    }

    @AfterEach
    void tearDown() {
        if (store != null) {
            store.close();
        }
        System.clearProperty(WindowsDpapiCloudTokenStore.TOKEN_DIR_PROPERTY);
        System.clearProperty(WindowsDpapiCloudTokenStore.POWERSHELL_PROPERTY);
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
    }

    private static CloudTokens tokens(String prefix) {
        String unique = UUID.randomUUID().toString().replace("-", "");
        return new CloudTokens(
                prefix + ".access." + unique + "." + "a".repeat(32),
                prefix + ".refresh." + unique + "." + "b".repeat(32),
                prefix + ".id." + unique + "." + "c".repeat(32),
                "Bearer",
                Instant.now().plusSeconds(3600).getEpochSecond(),
                "openid profile email offline_access");
    }

    private static byte[] ascii(String value) {
        return value.getBytes(StandardCharsets.US_ASCII);
    }

    private static byte[] protect(DpapiPowerShell dpapi, String value) {
        long started = System.nanoTime();
        byte[] blob = dpapi.protect(ascii(value));
        long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
        System.out.printf("[DPAPI-WORKER] protect(%s) ms=%d%n", value, elapsedMs);
        return blob;
    }

    private static void waitUntil(String description, BooleanSupplier condition, long timeoutMillis)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(50L);
        }
        assertTrue(condition.getAsBoolean(), description);
    }

    private static List<Path> regularFiles(Path root) throws IOException {
        if (root == null || !Files.isDirectory(root)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.walk(root)) {
            return stream.filter(Files::isRegularFile).sorted().toList();
        }
    }

    private static void assertNoPlaintext(Path root, List<String> secrets) throws IOException {
        for (Path file : regularFiles(root)) {
            String text = new String(Files.readAllBytes(file), StandardCharsets.ISO_8859_1);
            for (String secret : secrets) {
                assertFalse(text.contains(secret), "明文令牌不得出现在 " + file);
            }
        }
    }

    @Test
    @DisplayName("常驻复用：多次 protect/unprotect 只启动一个 worker，热路径 ≤500ms")
    void reusesOneWorkerAcrossWarmCalls() {
        assertTrue(store.available(), "Windows 自带 PowerShell + DPAPI 应可用");
        DpapiPowerShell dpapi = store.dpapiForTesting();
        byte[] coldBlob = protect(dpapi, "warm-path-cold");
        assertTrue(dpapi.isWorkerRunningForTesting(), "首次调用后 worker 应常驻");
        long firstPid = dpapi.workerPidForTesting();

        long warmStarted = System.nanoTime();
        byte[] secondBlob = dpapi.protect(ascii("warm-path-second"));
        long warmElapsedMs = (System.nanoTime() - warmStarted) / 1_000_000L;
        byte[] back = dpapi.unprotect(coldBlob);
        byte[] backSecond = dpapi.unprotect(secondBlob);

        assertEquals("warm-path-cold", new String(back, StandardCharsets.US_ASCII));
        assertEquals("warm-path-second", new String(backSecond, StandardCharsets.US_ASCII));
        assertEquals(firstPid, dpapi.workerPidForTesting(),
                "热路径必须复用同一个 PowerShell 子进程");
        assertEquals(1L, dpapi.workerStartCountForTesting(), "多次调用不得重复冷启动");
        assertTrue(warmElapsedMs <= 500L,
                "热路径 protect 必须 ≤500ms，实际 " + warmElapsedMs + "ms");
        System.out.printf("[DPAPI-WORKER] workerPid=%d starts=%d warmProtectMs=%d%n",
                firstPid, dpapi.workerStartCountForTesting(), warmElapsedMs);
    }

    @Test
    @DisplayName("空闲超时：worker 自动退出，下一次调用自动重建且令牌仍可解密")
    void idleTimeoutStopsAndRestartsWorker() throws Exception {
        String executable = DpapiPowerShell.resolveExecutable();
        Assumptions.assumeTrue(executable != null, "需要本机可用的 PowerShell");
        DpapiPowerShell dpapi = new DpapiPowerShell(executable, 300L);
        try {
            byte[] blob = protect(dpapi, "idle-timeout-payload");
            assertTrue(dpapi.isWorkerRunningForTesting());
            long firstPid = dpapi.workerPidForTesting();

            waitUntil("空闲超过阈值后 worker 应自动退出",
                    () -> !dpapi.isWorkerRunningForTesting(), 10_000L);
            assertEquals(1L, dpapi.workerStartCountForTesting(), "空闲退出不应被视为启动新 worker");

            byte[] back = dpapi.unprotect(blob);
            assertEquals("idle-timeout-payload", new String(back, StandardCharsets.US_ASCII));
            assertTrue(dpapi.isWorkerRunningForTesting(), "下一次调用必须自动重建 worker");
            assertEquals(2L, dpapi.workerStartCountForTesting());
            assertNotEquals(firstPid, dpapi.workerPidForTesting(), "重建后应是新的子进程");
            System.out.printf("[DPAPI-WORKER] idleRestart oldPid=%d newPid=%d starts=%d%n",
                    firstPid, dpapi.workerPidForTesting(), dpapi.workerStartCountForTesting());
        } finally {
            dpapi.close();
        }
    }

    @Test
    @DisplayName("崩溃恢复：强杀子进程后下一次调用自动重建，密文仍可解密")
    void recoversAfterSubprocessCrash() {
        DpapiPowerShell dpapi = store.dpapiForTesting();
        byte[] blob = protect(dpapi, "crash-recovery-payload");
        long firstPid = dpapi.workerPidForTesting();
        assertTrue(firstPid > 0L);

        dpapi.killWorkerForTesting();
        assertFalse(dpapi.isWorkerRunningForTesting(), "强杀后不应再报告 worker 运行");

        byte[] back = dpapi.unprotect(blob);
        assertEquals("crash-recovery-payload", new String(back, StandardCharsets.US_ASCII),
                "子进程崩溃不得损坏 DPAPI 密文或阻止恢复");
        assertTrue(dpapi.isWorkerRunningForTesting());
        assertEquals(2L, dpapi.workerStartCountForTesting(), "崩溃后应重建一次 worker");
        assertNotEquals(firstPid, dpapi.workerPidForTesting());
        System.out.printf("[DPAPI-WORKER] crashRecovery oldPid=%d newPid=%d starts=%d%n",
                firstPid, dpapi.workerPidForTesting(), dpapi.workerStartCountForTesting());
    }

    @Test
    @DisplayName("并发 protect/unprotect：单 worker 串行、全部往返正确、无线程串包")
    void concurrentRoundTripsAreSerialized() throws Exception {
        DpapiPowerShell dpapi = store.dpapiForTesting();
        int threads = 8;
        int iterations = 12;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int thread = 0; thread < threads; thread++) {
                final int threadIndex = thread;
                futures.add(pool.submit(() -> {
                    start.await();
                    for (int iteration = 0; iteration < iterations; iteration++) {
                        String value = "concurrent-" + threadIndex + "-" + iteration
                                + "-" + UUID.randomUUID();
                        byte[] blob = dpapi.protect(ascii(value));
                        String decoded = new String(dpapi.unprotect(blob), StandardCharsets.US_ASCII);
                        assertEquals(value, decoded, "并发调用不得串包/串明文");
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get(120L, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1L, dpapi.workerStartCountForTesting(),
                "并发调用必须复用同一个 worker，而不是每次冷启动");
        System.out.printf("[DPAPI-WORKER] concurrent threads=%d iterations=%d starts=%d%n",
                threads, iterations, dpapi.workerStartCountForTesting());
    }

    @Test
    @DisplayName("存储层崩溃恢复：强杀 worker 后 load 成功，临时目录/令牌目录无明文")
    void storeLoadsAfterCrashAndLeaksNoPlaintext() throws Exception {
        CloudTokens saved = tokens("crash-store");
        store.save(ACCOUNT_A, saved);
        DpapiPowerShell dpapi = store.dpapiForTesting();
        long firstPid = dpapi.workerPidForTesting();
        assertTrue(firstPid > 0L);

        List<String> secrets = List.of(saved.accessToken(), saved.refreshToken(), saved.idToken());
        ProcessHandle.of(firstPid).ifPresent(handle -> {
            String commandLine = handle.info().commandLine().orElse("");
            for (String secret : secrets) {
                assertFalse(commandLine.contains(secret),
                        "令牌明文不得进入 PowerShell 命令行/argv");
            }
        });

        dpapi.killWorkerForTesting();
        assertEquals(saved, store.load(ACCOUNT_A).orElseThrow(),
                "worker 崩溃后 load 必须自动重建并成功返回令牌");
        assertEquals(2L, dpapi.workerStartCountForTesting());
        assertNotEquals(firstPid, dpapi.workerPidForTesting());

        assertNoPlaintext(tempDir, secrets);
        assertNoPlaintext(tokenRoot, secrets);
        System.out.printf("[DPAPI-WORKER] crashStoreLoad oldPid=%d newPid=%d secretsScanFiles=%d%n",
                firstPid, dpapi.workerPidForTesting(), regularFiles(tempDir).size());
    }

    @Test
    @DisplayName("shutdown hook：JVM 正常退出后 PowerShell worker 不残留")
    void shutdownHookStopsWorkerOnJvmExit() throws Exception {
        Assumptions.assumeTrue(DpapiPowerShell.resolveExecutable() != null, "需要本机可用的 PowerShell");
        String javaHome = System.getProperty("java.home");
        Path javaBinary = Paths.get(javaHome, "bin", "java.exe");
        Assumptions.assumeTrue(Files.isRegularFile(javaBinary), "缺少 java.exe");
        String classpath = System.getProperty("java.class.path");
        Assumptions.assumeTrue(classpath != null && !classpath.isBlank(), "缺少测试 classpath");
        Path childTokenDir = tempDir.resolve("shutdown-hook-tokens");

        Process child = new ProcessBuilder(javaBinary.toString(), "-cp", classpath,
                "application.cloud.credentials.WorkerShutdownProbe", childTokenDir.toString())
                .redirectErrorStream(true)
                .start();
        boolean exited = child.waitFor(120L, TimeUnit.SECONDS);
        String output = new String(child.getInputStream().readAllBytes(), StandardCharsets.US_ASCII);
        child.getInputStream().close();
        if (!exited) {
            child.destroyForcibly();
        }
        assertTrue(exited, "子 JVM 应在 120s 内退出；输出：" + output);
        assertEquals(0, child.exitValue(), "子 JVM 应正常退出；输出：" + output);

        String marker = "WORKER_PID=";
        int markerIndex = output.indexOf(marker);
        assertTrue(markerIndex >= 0, "子 JVM 未报告 worker PID；输出：" + output);
        int lineEnd = output.indexOf('\n', markerIndex);
        String pidText = (lineEnd < 0 ? output.substring(markerIndex + marker.length())
                : output.substring(markerIndex + marker.length(), lineEnd)).trim();
        long workerPid = Long.parseLong(pidText);
        assertTrue(workerPid > 0L);

        waitUntil("shutdown hook 应在 JVM 退出后关闭 PowerShell worker",
                () -> ProcessHandle.of(workerPid).map(handle -> !handle.isAlive()).orElse(true),
                15_000L);
        System.out.printf("[DPAPI-WORKER] shutdownHook childPid=%d workerPid=%d stopped=true%n",
                child.pid(), workerPid);
    }
}
