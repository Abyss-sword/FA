package e2e.support;

import application.cloud.oidc.BrowserLauncher;
import application.cloud.oidc.CloudAuthErrorCode;
import application.cloud.oidc.OidcAuthorizationException;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import util.SimpleJson;

/**
 * 3.4-C 真实系统浏览器驱动：启动外部 Chrome/Edge 进程（Node + playwright-core + CDP），
 * 完成真实 Keycloak 登录表单与 loopback 回调。
 *
 * <p>这不是内嵌 WebView，也不是 HTTP 脚本浏览器：Java 侧在运行期间观察 node 的子进程，
 * 记录真实浏览器可执行文件 PID / 命令行；密码只经进程环境变量传递，不写文件、不进命令行、
 * 不打印；授权 URL 只传给子进程，不落盘。证据仅包含浏览器类型/版本、PID、阶段布尔与截图路径。</p>
 */
public final class RealBrowserLauncher implements BrowserLauncher {

    private static final System.Logger LOG = System.getLogger("e2e.browser");
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
            .withZone(ZoneId.systemDefault());

    private final String username;
    private final String password;
    private final String label;
    private final Path repoRoot;
    private final Path evidenceRoot;

    private Run run;

    public RealBrowserLauncher(String username, String password, String label) {
        this.username = username;
        this.password = password;
        this.label = sanitizeLabel(label);
        this.repoRoot = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        this.evidenceRoot = repoRoot.resolve("test").resolve("e2e").resolve("evidence").resolve("browser");
    }

    public Run run() {
        return run;
    }

    @Override
    public void open(URI authorizationUri) {
        Path runDir = evidenceRoot.resolve(STAMP.format(Instant.now()) + "-" + label);
        Path resultFile = runDir.resolve("browser-result.json");
        try {
            Files.createDirectories(runDir);
        } catch (IOException e) {
            throw new OidcAuthorizationException(CloudAuthErrorCode.BROWSER_UNAVAILABLE,
                    "无法创建浏览器证据目录");
        }

        String node = envOr("FA_NODE_EXECUTABLE", "node");
        String modules = envOr("FA_PLAYWRIGHT_MODULES",
                repoRoot.resolve(".runtime-tmp").resolve("e2e-browser").resolve("node_modules").toString());
        Path driver = repoRoot.resolve("scripts").resolve("e2e").resolve("RealBrowserDriver.cjs");
        if (!Files.isRegularFile(driver)) {
            throw new OidcAuthorizationException(CloudAuthErrorCode.BROWSER_UNAVAILABLE,
                    "真实浏览器驱动脚本不存在");
        }
        if (!Files.isDirectory(Path.of(modules))) {
            throw new OidcAuthorizationException(CloudAuthErrorCode.BROWSER_UNAVAILABLE,
                    "未找到 playwright-core（请先安装 .runtime-tmp/e2e-browser）");
        }

        long timeoutMs = Long.parseLong(envOr("FA_BROWSER_TIMEOUT_MS", "150000"));
        ProcessBuilder builder = new ProcessBuilder(node, driver.toString());
        builder.directory(repoRoot.toFile());
        builder.redirectErrorStream(true);
        Map<String, String> environment = builder.environment();
        environment.put("FA_BROWSER_AUTH_URL", authorizationUri.toString());
        environment.put("FA_BROWSER_USERNAME", username);
        environment.put("FA_BROWSER_PASSWORD", password);
        environment.put("FA_BROWSER_HEADLESS", envOr("FA_E2E_HEADFUL", "0").equals("1") ? "0" : "1");
        environment.put("FA_BROWSER_EXECUTABLE", envOr("FA_BROWSER_EXECUTABLE", ""));
        environment.put("FA_BROWSER_SCREENSHOT_DIR", runDir.toString());
        environment.put("FA_BROWSER_RESULT_FILE", resultFile.toString());
        environment.put("FA_BROWSER_TIMEOUT_MS", Long.toString(Math.min(timeoutMs, 180000L)));
        environment.put("FA_PLAYWRIGHT_MODULES", modules);

        Process process;
        try {
            process = builder.start();
        } catch (IOException e) {
            throw new OidcAuthorizationException(CloudAuthErrorCode.BROWSER_UNAVAILABLE,
                    "无法启动真实浏览器驱动（node）");
        }
        try {
            process.getOutputStream().close();
        } catch (IOException ignored) {
            // stdin 未被使用
        }
        CompletableFuture<String> output = CompletableFuture.supplyAsync(() -> readQuietly(process.getInputStream()));

        boolean externalObserved = false;
        long observedPid = -1L;
        String observedCommand = "";
        Path startedFile = runDir.resolve("browser-started.json");
        java.util.List<String> descendantSamples = new java.util.ArrayList<>();
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (true) {
            if (!externalObserved) {
                ObservedBrowser observed = observeStartedBrowser(startedFile);
                if (observed == null) {
                    observed = findExternalBrowser(process);
                }
                if (observed != null) {
                    externalObserved = true;
                    observedPid = observed.pid();
                    observedCommand = observed.command();
                } else if (descendantSamples.size() < 8) {
                    collectDescendants(process, descendantSamples);
                }
            }
            if (!process.isAlive()) {
                break;
            }
            if (System.nanoTime() > deadline) {
                process.destroyForcibly();
                try {
                    process.waitFor(5, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                throw new OidcAuthorizationException(CloudAuthErrorCode.BROWSER_UNAVAILABLE,
                        "真实浏览器登录超时");
            }
            try {
                Thread.sleep(150L);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new OidcAuthorizationException(CloudAuthErrorCode.BROWSER_UNAVAILABLE,
                        "真实浏览器登录被中断");
            }
        }

        int exitCode;
        try {
            exitCode = process.exitValue();
        } catch (IllegalThreadStateException stillRunning) {
            exitCode = -1;
        }
        String stdout;
        try {
            stdout = output.get(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            stdout = "";
        }
        String json = null;
        if (Files.isRegularFile(resultFile)) {
            try {
                json = Files.readString(resultFile, StandardCharsets.UTF_8);
            } catch (IOException ignored) {
                json = null;
            }
        }
        if (json == null) {
            json = extractMarker(stdout);
        }
        run = parseRun(json, runDir, externalObserved, observedPid, observedCommand, exitCode);
        E2EContext.evidence("real-browser", run.summary());
        if (!externalObserved) {
            E2EContext.evidence("real-browser-diagnostics",
                    "descendantSamples=" + descendantSamples.size() + " " + descendantSamples);
        }
        if (exitCode != 0 || !run.ok()) {
            throw new OidcAuthorizationException(CloudAuthErrorCode.BROWSER_UNAVAILABLE,
                    "真实浏览器授权未完成：" + (run.error() == null || run.error().isBlank()
                            ? "driver-exit-" + exitCode : run.error()));
        }
    }

    /** 读取 Node 在 CDP 连接成功后写入的浏览器 PID，并用 ProcessHandle 验证该 OS 进程确实存活。 */
    private static ObservedBrowser observeStartedBrowser(Path startedFile) {
        if (!Files.isRegularFile(startedFile)) {
            return null;
        }
        try {
            Map<String, Object> root = SimpleJson.asObject(
                    SimpleJson.parse(Files.readString(startedFile, StandardCharsets.UTF_8)));
            long pid = (long) SimpleJson.number(root, "pid", -1);
            if (pid <= 0L) {
                return null;
            }
            java.util.Optional<ProcessHandle> handle = ProcessHandle.of(pid);
            if (handle.isEmpty() || !handle.get().isAlive()) {
                return null;
            }
            ProcessHandle.Info info = handle.get().info();
            String command = info.command().orElse(SimpleJson.string(root, "executablePath"));
            String commandLine = info.commandLine().orElse(command);
            String lower = (command + " " + commandLine).toLowerCase(Locale.ROOT);
            if (!lower.contains("chrome.exe") && !lower.contains("msedge.exe")) {
                return null;
            }
            return new ObservedBrowser(pid, commandLine);
        } catch (RuntimeException | IOException e) {
            return null;
        }
    }

    private static void collectDescendants(Process process, java.util.List<String> samples) {
        try {
            process.descendants().limit(20).forEach(handle -> {
                ProcessHandle.Info info = handle.info();
                String command = info.command().orElse("");
                String line = info.commandLine().orElse("");
                String sample = command + " " + line;
                if (!sample.isBlank() && samples.size() < 8 && !samples.contains(sample)) {
                    samples.add(sample);
                }
            });
        } catch (RuntimeException ignored) {
            // 进程树不可用时仅依赖 browser-started.json 的 ProcessHandle 观察。
        }
    }

    private static ObservedBrowser findExternalBrowser(Process process) {
        try {
            return process.descendants()
                    .map(handle -> {
                        ProcessHandle.Info info = handle.info();
                        String command = info.command().orElse("");
                        String line = info.commandLine().orElse("");
                        return new ObservedBrowser(handle.pid(), command, line);
                    })
                    .filter(candidate -> {
                        String lower = (candidate.command() + " " + candidate.commandLine()).toLowerCase(Locale.ROOT);
                        boolean browser = lower.contains("chrome.exe") || lower.contains("msedge.exe");
                        boolean ours = lower.contains("fa-e2e-chrome-")
                                || lower.contains("remote-debugging-port=0");
                        return browser && ours;
                    })
                    .findFirst()
                    .orElse(null);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private Run parseRun(String json, Path runDir, boolean externalObserved, long observedPid,
                         String observedCommand, int exitCode) {
        if (json == null || json.isBlank()) {
            return new Run(false, false, "", "", -1L, true, false, false, false, false, null,
                    null, null, 0L, externalObserved, observedPid, observedCommand, "", "driver-no-result-" + exitCode);
        }
        try {
            Map<String, Object> root = SimpleJson.asObject(SimpleJson.parse(json));
            Map<String, Object> browser = SimpleJson.asObject(root.get("browser"));
            Map<String, Object> stages = SimpleJson.asObject(root.get("stages"));
            Map<String, Object> screenshots = SimpleJson.asObject(root.get("screenshots"));
            boolean ok = Boolean.TRUE.equals(root.get("ok"));
            String product = SimpleJson.string(browser, "product");
            String executablePath = SimpleJson.string(browser, "executablePath");
            long pid = (long) SimpleJson.number(browser, "pid", -1);
            boolean headless = !"false".equals(String.valueOf(browser.get("headless")));
            boolean devtoolsReady = Boolean.TRUE.equals(stages.get("devtoolsReady"));
            boolean loginPageLoaded = Boolean.TRUE.equals(stages.get("loginPageLoaded"));
            boolean loginSubmitted = Boolean.TRUE.equals(stages.get("loginSubmitted"));
            boolean callbackReached = Boolean.TRUE.equals(stages.get("callbackReached"));
            String finalUrl = SimpleJson.string(root, "finalUrl");
            Path loginScreenshot = existing(screenshots, "loginPage", runDir);
            Path callbackScreenshot = existing(screenshots, "callback", runDir);
            long durationMs = (long) SimpleJson.number(root, "durationMs", 0);
            String nodeVersion = SimpleJson.string(root, "nodeVersion");
            String error = SimpleJson.string(root, "error");
            boolean browserLaunched = devtoolsReady && !executablePath.isBlank();
            return new Run(ok, browserLaunched, product, executablePath, pid, headless, devtoolsReady,
                    loginPageLoaded, loginSubmitted, callbackReached, finalUrl, loginScreenshot,
                    callbackScreenshot, durationMs, externalObserved, observedPid, observedCommand,
                    nodeVersion, error);
        } catch (RuntimeException e) {
            return new Run(false, false, "", "", -1L, true, false, false, false, false, null,
                    null, null, 0L, externalObserved, observedPid, observedCommand, "", "driver-result-unparsable");
        }
    }

    private static Path existing(Map<String, Object> screenshots, String key, Path runDir) {
        String raw = SimpleJson.string(screenshots, key);
        if (raw.isBlank()) {
            return null;
        }
        Path path = Path.of(raw);
        return Files.isRegularFile(path) ? path : null;
    }

    private static String extractMarker(String stdout) {
        for (String line : stdout.split("\\R")) {
            int index = line.indexOf("FA_BROWSER_RESULT=");
            if (index >= 0) {
                return line.substring(index + "FA_BROWSER_RESULT=".length()).trim();
            }
        }
        return null;
    }

    private static String readQuietly(InputStream stream) {
        try (stream) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    private static String envOr(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private static String sanitizeLabel(String value) {
        if (value == null || value.isBlank()) {
            return "login";
        }
        return value.replaceAll("[^A-Za-z0-9._-]", "-");
    }

    private record ObservedBrowser(long pid, String command, String commandLine) {
        ObservedBrowser(long pid, String command) {
            this(pid, command, command);
        }
    }

    /**
     * 一次真实浏览器登录的可验证证据（不含账号、密码、令牌、授权 URL）。
     */
    public record Run(boolean ok,
                      boolean browserLaunched,
                      String product,
                      String executablePath,
                      long browserPid,
                      boolean headless,
                      boolean devtoolsReady,
                      boolean loginPageLoaded,
                      boolean loginSubmitted,
                      boolean callbackReached,
                      String finalUrl,
                      Path loginScreenshot,
                      Path callbackScreenshot,
                      long durationMs,
                      boolean externalProcessObserved,
                      long observedPid,
                      String observedCommand,
                      String nodeVersion,
                      String error) {

        /** 可写入证据日志的单行摘要（脱敏）。 */
        public String summary() {
            return "ok=" + ok
                    + " browserLaunched=" + browserLaunched
                    + " product=" + product
                    + " exe=" + executablePath
                    + " pid=" + browserPid
                    + " headless=" + headless
                    + " devtoolsReady=" + devtoolsReady
                    + " loginPageLoaded=" + loginPageLoaded
                    + " loginSubmitted=" + loginSubmitted
                    + " callbackReached=" + callbackReached
                    + " externalProcessObserved=" + externalProcessObserved
                    + " observedPid=" + observedPid
                    + " finalUrl=" + finalUrl
                    + " screenshot=" + (loginScreenshot == null ? "none" : loginScreenshot)
                    + " durationMs=" + durationMs
                    + (error == null || error.isBlank() ? "" : " error=" + error);
        }
    }
}
